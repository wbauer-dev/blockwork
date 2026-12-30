package app.blockwork.domain.plan

import app.blockwork.domain.Workout
import app.blockwork.domain.training.IntensityDistribution
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** One finished ride as [PlanUpdater] sees it, on or off the plan. */
data class RiddenWorkout(
    val rideId: Long,
    val name: String,
    val date: LocalDate,
    val durationSec: Int,
    val completed: Boolean,
    val isFtpTest: Boolean,
    /** [app.blockwork.domain.training.ReadinessCheck.isHardRide]. */
    val hard: Boolean,
    /** [IntensityDistribution.intensitySeconds] at the FTP of the ride. */
    val intensitySeconds: Map<Int, Int>,
    /** The session the ride is linked to; null, or an id of an earlier plan, for an off-plan ride. */
    val plannedSessionId: String?,
)

/** One line of a [PlanUpdate]. */
sealed interface PlanChange {
    /** The off-plan [ride] did the work of [session] (planned on [date]) and counts for it from now on. */
    data class Counted(val ride: RiddenWorkout, val session: PlannedSession, val date: LocalDate) : PlanChange

    /** A missed hard session gets a free day later in the same week. */
    data class MadeUp(val session: PlannedSession, val from: LocalDate, val to: LocalDate) : PlanChange

    /**
     * A hard session right after an off-plan hard ride moves to [to]; [swappedWith] is the easy session
     * that takes its day, or null if [to] was free.
     */
    data class Spaced(
        val session: PlannedSession,
        val from: LocalDate,
        val to: LocalDate,
        val swappedWith: PlannedSession?,
    ) : PlanChange

    /** The progression followed plan rides whose result was not applied yet, see [PlanAdaptation]. */
    data class Adapted(val change: LevelChange, val firstDate: LocalDate) : PlanChange

    /**
     * Upcoming sessions of [type] continue at a lower level because [missed] of them were not ridden
     * (0 = a type that starts later, lowered along with the others). [before] and [after] are the
     * workouts of the first one, on [firstDate], which drops by [steps] levels.
     */
    data class Resumed(
        val type: SessionType,
        val missed: Int,
        val steps: Int,
        val sessionIds: List<String>,
        val firstDate: LocalDate,
        val before: Workout,
        val after: Workout,
        val afterBreak: Boolean,
    ) : PlanChange
}

/** Proposal to bring [before] in line with the rides; [plan] equals [before] when only rides are counted. */
data class PlanUpdate(
    val before: TrainingPlan,
    val plan: TrainingPlan,
    val changes: List<PlanChange>,
    /** Sessions before today without a ride, before the update. */
    val missed: List<PlannedSession>,
    /** The part of [missed] that the update neither counts as ridden nor moves. */
    val leftOut: List<PlannedSession>,
    /** Rides since the plan started that belong to no session of it, before the update. */
    val offPlan: List<RiddenWorkout>,
) {
    /** Rides to link to a session (the plan itself does not store links). */
    val counted: List<PlanChange.Counted> get() = changes.filterIsInstance<PlanChange.Counted>()
}

/**
 * Brings a plan in line with what was actually ridden, after missed sessions and off-plan rides:
 *
 * 1. **Count:** an off-plan ride counts for an open session of the same plan week (Monday–Sunday) if it
 *    did that session's work, see [covers]. Hard sessions also count when they are still ahead; easy ones
 *    only when missed or ridden on their day, so an extra easy ride does not cancel the next one.
 * 2. **Keep hard days apart:** a hard session on the day of, or the day after, a hard ride that was not
 *    planned for that day moves to a free day of the week, or swaps with an easy session.
 * 3. **Make up:** a hard session missed this week moves to a free day of the week, with no hard day before
 *    or after, unless other hard rides already took its place. Older or easy missed sessions are left out:
 *    missed work is not stacked.
 * 4. **Adapt:** [PlanAdaptation], in case the result of a plan ride was not applied yet.
 * 5. **Resume:** if sessions of a hard type were missed since the last one ridden, the next one takes the
 *    first missed level and later ones follow, but not below the level that two easy rides in a row earned
 *    ([PlanAdaptation]). After [BREAK_DAYS] days without any ride it starts one level lower.
 *    [PlannedSession.baseLevel] moves along: this is the new plan, not an eased one.
 *
 * Weeks, session types, recovery weeks and the end of the plan stay. Running it again after applying the
 * result does not change the plan; at most it counts an earlier ride of the week for a session that only
 * matches it now that it was lowered.
 */
object PlanUpdater {
    /**
     * Without a ride for this long, training starts one level lower. An assumption for this app: fitness
     * losses are reported within the first four weeks without training (Mujika & Padilla 2000, Sports Med 30:79).
     */
    const val BREAK_DAYS = 14

    /** Shorter off-plan rides (a device check, an aborted start) are ignored; see [isTraining] for ramp tests. */
    const val MIN_RIDE_SEC = 15 * 60

    /** A ride did a hard session's work with this share of its interval time … */
    const val WORK_SHARE = 0.75

    /** … at no more than this many % of FTP below the session's mean interval target. */
    const val INTENSITY_TOLERANCE = 5

    /** From here on (in % of FTP) all intervals train VO2max: 4 min at 112 % and 30/15 at 120 % replace each other. */
    const val VO2MAX_FROM = 106

    /** [rides] are all finished rides from [BREAK_DAYS] days before the plan start on (older ones do no harm). */
    fun update(plan: TrainingPlan, today: LocalDate, rides: List<RiddenWorkout>, outcomes: List<SessionOutcome>): PlanUpdate {
        val ids = plan.sessions.map { it.id }.toSet()
        val known = rides.filter { !it.date.isAfter(today) }.sortedWith(compareBy({ it.date }, { it.rideId }))
        val offPlan = known.filter {
            it.plannedSessionId !in ids && isTraining(it) && !it.date.isBefore(plan.startDate)
        }
        val planned = known.filter { it.plannedSessionId in ids }
        val plannedLinks = planned.map { it.linkedTo(it.plannedSessionId!!) }
        // Off-plan rides compare with the sessions as the plan rides left them.
        val current = PlanAdaptation.adapt(plan, today, plannedLinks, outcomes).plan
        val counted = count(plan, current, today, offPlan, planned)
        val links = plannedLinks + counted.map { it.ride.linkedTo(it.session.id) }

        val week = Week(plan, today, known.filter { it.plannedSessionId in ids || isTraining(it) }, links)
        val spaced = week.keepHardDaysApart()
        val madeUp = week.makeUpMissed()

        val adaptation = PlanAdaptation.adapt(week.plan, today, links, outcomes)
        val adapted = adaptation.changes.map { c -> PlanChange.Adapted(c, week.plan.dateOf(week.plan.session(c.sessionIds.first())!!)) }
        // Never ridden, or not since long before the plan: also a break.
        val lastRide = known.lastOrNull(::isTraining)?.date
        val afterBreak = lastRide == null || ChronoUnit.DAYS.between(lastRide, today) >= BREAK_DAYS
        val (resumedPlan, resumed) = resume(adaptation.plan, today, links, outcomes, afterBreak)

        return PlanUpdate(
            before = plan,
            plan = resumedPlan,
            changes = counted + spaced + madeUp + adapted + resumed,
            missed = missed(plan, today, plannedLinks),
            leftOut = missed(resumedPlan, today, links),
            offPlan = offPlan,
        )
    }

    /** Long enough to count as training; a ramp test already is when it counts as done. */
    private fun isTraining(ride: RiddenWorkout) =
        ride.durationSec >= if (ride.isFtpTest) PlanProgress.MIN_RAMP_TEST_SEC else MIN_RIDE_SEC

    /** Whether [ride] did the work of [session]. */
    fun covers(ride: RiddenWorkout, session: PlannedSession): Boolean = when {
        session.type == SessionType.FtpTest -> ride.isFtpTest && PlanProgress.isDone(session, ride.durationSec, ride.completed)
        ride.isFtpTest -> false
        session.type.hard -> PlanProgress.isDone(session, ride.durationSec, ride.completed) && didIntervals(ride, session.workout)
        session.type == SessionType.Recovery && ride.hard -> false
        // Easy work is time in the saddle: running to the end of a shorter workout is not enough.
        else -> ride.durationSec >= session.workout.durationSec * PlanProgress.DONE_FRACTION
    }

    private fun didIntervals(ride: RiddenWorkout, workout: Workout): Boolean {
        val work = intervals(workout)
        val workSec = work.sumOf { it.durationSec }
        if (workSec == 0) return false
        val easyMax = (IntensityDistribution.POWER_Z1_MAX_FTP * 100).roundToInt()
        val from = (meanTarget(workout) - INTENSITY_TOLERANCE).coerceIn(easyMax + 1, VO2MAX_FROM)
        return ride.intensitySeconds.filterKeys { it >= from }.values.sum() >= workSec * WORK_SHARE
    }

    /** Steady steps above the endurance range. */
    private fun intervals(workout: Workout) =
        workout.flatten().filter { !it.isRamp && !it.freeRide && it.fromFtp > IntensityDistribution.POWER_Z1_MAX_FTP }

    /** Mean interval target in % of FTP; 0 without intervals. */
    private fun meanTarget(workout: Workout): Int {
        val work = intervals(workout)
        val seconds = work.sumOf { it.durationSec }.takeIf { it > 0 } ?: return 0
        return (work.sumOf { it.fromFtp * it.durationSec } / seconds * 100).roundToInt()
    }

    /** Each ride counts for at most one session; the most demanding sessions pick first, then the nearest ride. */
    private fun count(
        plan: TrainingPlan,
        current: TrainingPlan,
        today: LocalDate,
        offPlan: List<RiddenWorkout>,
        planned: List<RiddenWorkout>,
    ): List<PlanChange.Counted> {
        val linked = planned.map { it.plannedSessionId }.toSet()
        val free = offPlan.toMutableList()
        val order = compareByDescending<PlannedSession> { it.type.hard }
            .thenByDescending { if (it.type.hard) meanTarget(it.workout) else it.workout.durationSec }
            .thenBy { plan.dateOf(it) }
        return plan.sessions.filter { it.id !in linked }.sortedWith(order).mapNotNull { session ->
            val date = plan.dateOf(session)
            free.filter { ride ->
                TrainingPlan.mondayOf(ride.date) == TrainingPlan.mondayOf(date) &&
                    (date.isBefore(today) || ride.date == date || session.type.hard) &&
                    covers(ride, current.session(session.id)!!)
            }
                .minByOrNull { abs(ChronoUnit.DAYS.between(it.date, date)) }
                ?.let { ride ->
                    free -= ride
                    PlanChange.Counted(ride, session, date)
                }
        }.sortedBy { it.ride.date }
    }

    private fun missed(plan: TrainingPlan, today: LocalDate, links: List<LinkedRide>) =
        plan.sessions.filter { PlanProgress.status(plan, it, today, links) == SessionStatus.Missed }

    private fun RiddenWorkout.linkedTo(sessionId: String) = LinkedRide(sessionId, rideId, durationSec, completed)

    /** Moves sessions within the week of [today], looking at the days as they were ridden and are still planned. */
    private class Week(
        var plan: TrainingPlan,
        private val today: LocalDate,
        private val rides: List<RiddenWorkout>,
        private val links: List<LinkedRide>,
    ) {
        private val monday = TrainingPlan.mondayOf(today)
        private val sunday = monday.plusDays(6)

        private fun open(session: PlannedSession) = links.none { it.plannedSessionId == session.id }

        private fun openHardOn(date: LocalDate) = plan.sessionsOn(date).filter { it.type.hard && open(it) }

        private fun isHard(date: LocalDate, moving: PlannedSession): Boolean =
            rides.any { it.hard && it.date == date } ||
                (!date.isBefore(today) && openHardOn(date).any { it.id != moving.id })

        private fun fits(date: LocalDate, moving: PlannedSession) =
            (-1L..1L).none { isHard(date.plusDays(it), moving) }

        private fun days(from: LocalDate) = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(sunday) }

        /** Hard rides on [date] that were not planned for that day. */
        private fun unplannedHardRide(date: LocalDate) = rides.any { ride ->
            val session = links.firstOrNull { it.rideId == ride.rideId }?.let { plan.session(it.plannedSessionId) }
            ride.hard && ride.date == date && session?.let(plan::dateOf) != date
        }

        fun keepHardDaysApart(): List<PlanChange> = listOf(today, today.plusDays(1)).mapNotNull { day ->
            val session = openHardOn(day).firstOrNull() ?: return@mapNotNull null
            val rideToday = unplannedHardRide(today)
            if (!rideToday && !(day == today && unplannedHardRide(today.minusDays(1)))) return@mapNotNull null
            val later = days(day.plusDays(1)).filter { fits(it, session) }.toList()
            later.firstOrNull { plan.sessionsOn(it).isEmpty() }?.let { to ->
                if (apply(PlanEditor.move(plan, session.id, to, today, links))) {
                    return@mapNotNull PlanChange.Spaced(session, day, to, null)
                }
            }
            // The long ride stays: it is on the day the rider has time for it.
            later.firstNotNullOfOrNull { to ->
                plan.sessionsOn(to).singleOrNull()
                    ?.takeIf { (it.type == SessionType.Endurance || it.type == SessionType.Recovery) && open(it) }
                    ?.takeIf { apply(PlanEditor.swap(plan, session.id, it.id, today, links)) }
                    ?.let { PlanChange.Spaced(session, day, to, it) }
            }
        }

        fun makeUpMissed(): List<PlanChange> {
            val thisWeek = plan.sessions.filter { it.type.hard && plan.dateOf(it) in monday..sunday }
            var hardDays = rides.filter { it.hard && it.date in monday..sunday }.map { it.date }.distinct().size +
                thisWeek.count { open(it) && !plan.dateOf(it).isBefore(today) }
            return thisWeek.filter { open(it) && plan.dateOf(it).isBefore(today) }.mapNotNull { session ->
                if (hardDays >= thisWeek.size) return@mapNotNull null
                val from = plan.dateOf(session)
                val to = days(today).firstOrNull { day ->
                    plan.sessionsOn(day).isEmpty() && rides.none { it.date == day } && fits(day, session)
                } ?: return@mapNotNull null
                if (!apply(PlanEditor.move(plan, session.id, to, today, links))) return@mapNotNull null
                hardDays++
                PlanChange.MadeUp(session, from, to)
            }
        }

        private fun apply(edit: PlanEdit): Boolean {
            if (edit is PlanEdit.Ok) plan = edit.plan
            return edit is PlanEdit.Ok
        }
    }

    private fun resume(
        plan: TrainingPlan,
        today: LocalDate,
        links: List<LinkedRide>,
        outcomes: List<SessionOutcome>,
        afterBreak: Boolean,
    ): Pair<TrainingPlan, List<PlanChange.Resumed>> {
        /** [steps] is how far the upcoming sessions move down; null for a type with no session so far. */
        class Progress(val type: SessionType, val upcoming: List<PlannedSession>, val missed: Int, val steps: Int?)

        val linked = links.map { it.plannedSessionId }.toSet()
        val progress = SessionType.entries.mapNotNull { type ->
            val sessions = plan.sessions.filter { it.type == type && it.level != null }.sortedBy { plan.dateOf(it) }
            val upcoming = sessions.filter { it.id !in linked && !plan.dateOf(it).isBefore(today) }
            val next = upcoming.firstOrNull() ?: return@mapNotNull null
            val lastRidden = sessions.indexOfLast { it.id in linked }
            val missed = sessions.drop(lastRidden + 1).filter { plan.dateOf(it).isBefore(today) }
            val steps = when {
                missed.isNotEmpty() -> {
                    val target = (missed.minOf { it.level!! } - if (afterBreak) 1 else 0)
                        .coerceAtLeast(PlanAdaptation.earnedLevel(plan, type, today, outcomes) ?: 0)
                    (next.level!! - target).coerceAtLeast(0)
                }
                lastRidden >= 0 -> 0
                else -> null
            }
            Progress(type, upcoming, missed.size, steps)
        }
        // A type that starts later builds on the others: it drops only if all of them fell behind.
        val common = progress.mapNotNull { it.steps }.minOrNull() ?: 0

        val lowered = HashMap<String, PlannedSession>()
        val changes = progress.mapNotNull { p ->
            val steps = p.steps ?: common
            val changed = p.upcoming.filter { it.level!! > 0 }
            if (steps == 0 || changed.isEmpty()) return@mapNotNull null
            for (s in changed) {
                lowered[s.id] = PlanAdaptation.regenerate(
                    plan, s, (s.level!! - steps).coerceAtLeast(0), (s.baseLevel!! - steps).coerceAtLeast(0),
                )
            }
            val first = changed.first()
            PlanChange.Resumed(
                p.type, p.missed, first.level!! - lowered.getValue(first.id).level!!, changed.map { it.id }, plan.dateOf(first),
                first.workout, lowered.getValue(first.id).workout, afterBreak,
            )
        }
        val resumed = plan.copy(weeks = plan.weeks.map { w -> w.copy(sessions = w.sessions.map { lowered[it.id] ?: it }) })
        return resumed to changes.sortedBy { it.firstDate }
    }
}
