package app.blockwork.domain.plan

import app.blockwork.domain.Workout
import app.blockwork.domain.training.BuiltInWorkouts
import app.blockwork.domain.training.IntensityDistribution
import app.blockwork.domain.training.ReadinessCheck
import app.blockwork.domain.training.RideSample
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.time.DayOfWeek
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 8-week FTP build plan from Mon 16 Nov 2026 (Tue/Thu/Sat, 60 min). Week 1: ramp test, threshold L0, long
 * ride; weeks 2–3: sweet spot, threshold (L1, L2), long ride; week 4 recovery; VO2max first in week 6.
 * All rides are synthetic: power is exactly on target.
 */
class PlanUpdaterTest {
    private fun plan(vararg days: DayOfWeek) =
        PlanGenerator.generate(PlanRequest(PlanGoal.FtpBuild, 8, days.toSet(), 60, LocalDate.of(2026, 11, 16)), "p")

    private val plan = plan(TUESDAY, THURSDAY, SATURDAY)
    private fun nov(day: Int): LocalDate = LocalDate.of(2026, 11, day)
    private fun dec(day: Int): LocalDate = LocalDate.of(2026, 12, day)

    private var nextRide = 1L

    private fun ride(
        date: LocalDate,
        workout: Workout,
        sessionId: String? = null,
        minutes: Int = workout.durationSec / 60,
        intensity: Double = 1.0,
    ): RiddenWorkout {
        val ftp = 200
        val samples = workout.flatten().flatMap { step -> (0 until step.durationSec).map { step.targetFtpAt(it) } }
            .take(minutes * 60)
            .mapIndexed { i, f ->
                val watts = (f * intensity * ftp).roundToInt()
                RideSample(i + 1, 0, watts, 90.0, 30.0, null, watts, 0, intensity)
            }
        return RiddenWorkout(
            rideId = nextRide++,
            name = workout.name,
            date = date,
            durationSec = samples.size,
            completed = samples.size == workout.durationSec,
            isFtpTest = workout.isFtpTest,
            hard = ReadinessCheck.isHardRide(IntensityDistribution.powerZones(samples, ftp), workout.isFtpTest),
            intensitySeconds = IntensityDistribution.intensitySeconds(samples, ftp),
            plannedSessionId = sessionId,
        )
    }

    /** The sessions [ids] of [plan], ridden as planned. */
    private fun ridden(vararg ids: String, plan: TrainingPlan = this.plan) =
        ids.map { id -> plan.session(id)!!.let { ride(plan.dateOf(it), it.workout, id) } }

    private val week1 get() = ridden("p-w1-tue", "p-w1-thu", "p-w1-sat")
    private val sweetSpot = BuiltInWorkouts.byId("builtin-ss-3x10")!!
    private val vo2max = BuiltInWorkouts.byId("builtin-4x4")!!
    private val endurance60 = BuiltInWorkouts.byId("builtin-endurance-60")!!
    private val endurance90 = BuiltInWorkouts.byId("builtin-endurance-90")!!

    private fun update(today: LocalDate, rides: List<RiddenWorkout>, plan: TrainingPlan = this.plan, outcomes: List<SessionOutcome> = emptyList()) =
        PlanUpdater.update(plan, today, rides, outcomes)

    /** The rides after applying [update]: counted ones are linked. */
    private fun List<RiddenWorkout>.after(update: PlanUpdate): List<RiddenWorkout> {
        val links = update.counted.associate { it.ride.rideId to it.session.id }
        return map { it.copy(plannedSessionId = links[it.rideId] ?: it.plannedSessionId) }
    }

    private fun PlanUpdate.dateOf(id: String) = plan.dateOf(plan.session(id)!!)
    private fun TrainingPlan.levels(type: SessionType) = sessions.filter { it.type == type }.map { it.level }

    @Test fun riddenAsPlannedChangesNothing() {
        val u = update(nov(25), week1 + ridden("p-w2-tue"))
        assertThat(u.changes).isEmpty()
        assertThat(u.plan).isEqualTo(plan)
        assertThat(u.missed).isEmpty()
        assertThat(u.offPlan).isEmpty()
    }

    // --- 1. Count off-plan rides ---

    @Test fun offPlanRideCountsForTheMissedSession() {
        val rides = week1 + ride(nov(23), sweetSpot)
        val u = update(nov(25), rides)
        val counted = u.changes.single() as PlanChange.Counted
        assertThat(counted.session.id).isEqualTo("p-w2-tue")
        assertThat(counted.date).isEqualTo(nov(24))
        assertThat(u.missed.map { it.id }).isEqualTo(listOf("p-w2-tue"))
        assertThat(u.leftOut).isEmpty()
        assertThat(u.offPlan).hasSize(1)
        assertThat(u.plan).isEqualTo(plan)
    }

    @Test fun hardSessionStillAheadIsCounted() {
        val u = update(nov(23), week1 + ride(nov(23), sweetSpot))
        assertThat((u.changes.single() as PlanChange.Counted).session.id).isEqualTo("p-w2-tue")
    }

    /** Ramp test on Tue 8 Dec instead of Thu 10 Dec: the plan does not ask for it again. */
    @Test fun rampTestAheadIsCounted() {
        val before = plan.sessions.filter { it.week < 3 }.map { it.id }
        val rides = ridden(*before.toTypedArray()) + ride(dec(8), BuiltInWorkouts.rampTest, minutes = 20)
        val u = update(dec(8), rides)
        assertThat(u.counted.single().session.id).isEqualTo("p-w4-thu")
        val links = rides.after(u).mapNotNull { r -> r.plannedSessionId?.let { LinkedRide(it, r.rideId, r.durationSec, r.completed) } }
        assertThat(PlanProgress.status(plan, plan.session("p-w4-thu")!!, dec(8), links)).isEqualTo(SessionStatus.Done)
        // Short because the FTP setting was too high: counts from 10 min on, an aborted one is ignored.
        assertThat(update(dec(8), ridden(*before.toTypedArray()) + ride(dec(8), BuiltInWorkouts.rampTest, minutes = 12)).counted).hasSize(1)
        assertThat(update(dec(8), ridden(*before.toTypedArray()) + ride(dec(8), BuiltInWorkouts.rampTest, minutes = 7)).offPlan).isEmpty()
    }

    @Test fun ridesCountOnlyInTheirOwnWeek() {
        val u = update(nov(30), week1 + ridden("p-w2-thu", "p-w2-sat") + ride(nov(22), sweetSpot))
        assertThat(u.counted).isEmpty()
        assertThat(u.leftOut.map { it.id }).isEqualTo(listOf("p-w2-tue"))
    }

    @Test fun rideOfAnEarlierPlanIsOffPlan() {
        val u = update(nov(25), week1 + ride(nov(23), sweetSpot, sessionId = "old-w9-mon"))
        assertThat(u.counted.single().ride.plannedSessionId).isEqualTo("old-w9-mon")
    }

    @Test fun eachRideCountsOnce() {
        // Both easy sessions missed, one 90-min ride: it counts for the longer one.
        val p = plan(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, SATURDAY)
        val rides = ridden("p-w1-mon", "p-w1-tue", "p-w1-wed", "p-w1-thu", "p-w1-sat", "p-w2-mon", "p-w2-thu", plan = p) +
            ride(nov(27), endurance90)
        val u = update(nov(29), rides, p)
        assertThat(u.counted.map { it.session.id }).isEqualTo(listOf("p-w2-sat"))
        assertThat(u.leftOut.map { it.id }).isEqualTo(listOf("p-w2-tue", "p-w2-wed"))
    }

    @Test fun extraEasyRideDoesNotCancelTheNextEasySession() {
        val u = update(nov(27), week1 + ridden("p-w2-tue", "p-w2-thu") + ride(nov(27), endurance90))
        assertThat(u.changes).isEmpty()
        assertThat(u.offPlan).hasSize(1)
    }

    @Test fun covers() {
        fun covers(workout: Workout, type: SessionType, level: Int, minutes: Int = workout.durationSec / 60, intensity: Double = 1.0): Boolean {
            val session = PlannedSession("s", 0, TUESDAY, type, WorkoutTemplates.create(type, level, 60, "s", ""), level)
            return PlanUpdater.covers(ride(nov(17), workout, minutes = minutes, intensity = intensity), session)
        }
        fun template(type: SessionType, level: Int) = WorkoutTemplates.create(type, level, 60, "t", "")

        assertThat(covers(sweetSpot, SessionType.SweetSpot, 1)).isTrue()
        // Too little intensity, too little work, turned down, stopped halfway.
        assertThat(covers(sweetSpot, SessionType.Threshold, 3)).isFalse()
        assertThat(covers(template(SessionType.Threshold, 0), SessionType.Threshold, 3)).isFalse()
        assertThat(covers(template(SessionType.Threshold, 3), SessionType.Threshold, 3, intensity = 0.9)).isFalse()
        assertThat(covers(sweetSpot, SessionType.SweetSpot, 1, minutes = 25)).isFalse()
        // Harder intervals cover easier ones if there is enough of them.
        assertThat(covers(template(SessionType.Threshold, 3), SessionType.Tempo, 0)).isTrue()
        assertThat(covers(vo2max, SessionType.SweetSpot, 3)).isFalse()
        // VO2max intervals and 30/15 replace each other; threshold work does not replace them.
        assertThat(covers(template(SessionType.Vo2Max, 4), SessionType.ShortIntervals, 3)).isTrue()
        assertThat(covers(template(SessionType.ShortIntervals, 5), SessionType.Vo2Max, 3)).isTrue()
        assertThat(covers(template(SessionType.LongIntervals, 4), SessionType.Vo2Max, 3)).isFalse()
        // Easy sessions go by time, even if a shorter workout ran to its end; no hard ride for a recovery day.
        assertThat(covers(endurance60, SessionType.Endurance, 0)).isTrue()
        assertThat(covers(BuiltInWorkouts.byId("builtin-recovery-30")!!, SessionType.Endurance, 0)).isFalse()
        assertThat(covers(sweetSpot, SessionType.Recovery, 0)).isFalse()
        assertThat(covers(BuiltInWorkouts.rampTest, SessionType.FtpTest, 0, minutes = 20)).isTrue()
        assertThat(covers(vo2max, SessionType.FtpTest, 0)).isFalse()
    }

    // --- 2. Keep hard days apart ---

    @Test fun hardSessionAfterAnOffPlanHardRideMovesToAFreeDay() {
        val rides = week1 + ridden("p-w2-tue") + ride(nov(25), vo2max)
        val u = update(nov(25), rides)
        val spaced = u.changes.single() as PlanChange.Spaced
        assertThat(spaced.session.id).isEqualTo("p-w2-thu")
        assertThat(spaced.from).isEqualTo(nov(26))
        assertThat(spaced.to).isEqualTo(nov(27))
        assertThat(spaced.swappedWith).isNull()
        assertThat(u.dateOf("p-w2-thu")).isEqualTo(nov(27))
    }

    /** The sweet spot session ridden a day late counts, and the threshold session makes room. */
    @Test fun countedRideOnAnotherDayAlsoNeedsSpace() {
        val u = update(nov(25), week1 + ride(nov(25), sweetSpot))
        assertThat(u.changes.map { it::class }).isEqualTo(listOf(PlanChange.Counted::class, PlanChange.Spaced::class))
        assertThat(u.dateOf("p-w2-thu")).isEqualTo(nov(27))
    }

    @Test fun withoutAFreeDayItSwapsWithAnEasySession() {
        // Threshold moved to Wednesday, an easy hour on Thursday, Friday and Sunday taken.
        val full = plan(*DayOfWeek.entries.filter { it != TUESDAY }.toTypedArray())
        val hardThisWeek = full.sessions.filter { it.week == 1 && it.type.hard }
        val target = hardThisWeek.last()
        val date = full.dateOf(target)
        val before = full.sessions.filter { full.dateOf(it).isBefore(date) }.map { it.id }
        val u = update(date, ridden(*before.toTypedArray(), plan = full) + ride(date.minusDays(1), vo2max), full)
        val spaced = u.changes.filterIsInstance<PlanChange.Spaced>().single()
        assertThat(spaced.session.id).isEqualTo(target.id)
        val easy = spaced.swappedWith!!
        assertThat(easy.type).isEqualTo(SessionType.Endurance)
        assertThat(u.dateOf(easy.id)).isEqualTo(date)
        assertThat(u.dateOf(target.id)).isEqualTo(full.dateOf(easy))
    }

    // --- 3. Make up missed hard sessions ---

    @Test fun missedHardSessionMovesToAFreeDayOfTheWeek() {
        val u = update(nov(25), week1)
        val madeUp = u.changes.single() as PlanChange.MadeUp
        assertThat(madeUp.session.id).isEqualTo("p-w2-tue")
        // Wed and Fri are next to Thursday's threshold, Sat has the long ride.
        assertThat(madeUp.to).isEqualTo(nov(29))
        assertThat(u.leftOut).isEmpty()
        assertThat(u.plan.levels(SessionType.SweetSpot)).isEqualTo(plan.levels(SessionType.SweetSpot))
    }

    @Test fun anotherHardRideTakesThePlaceOfTheMissedOne() {
        // Too few minutes for sweet spot 3×10, but a hard day all the same.
        val u = update(nov(27), week1 + ride(nov(24), vo2max) + ridden("p-w2-thu"))
        assertThat(u.changes.filterIsInstance<PlanChange.MadeUp>()).isEmpty()
        assertThat(u.leftOut.map { it.id }).isEqualTo(listOf("p-w2-tue"))
        // Nobody rode sweet spot level 1 yet, so week 3 starts there.
        assertThat((u.changes.single() as PlanChange.Resumed).type).isEqualTo(SessionType.SweetSpot)
    }

    // --- 5. Resume ---

    @Test fun missedWeekResumesWhereTheRiderLeftOff() {
        val u = update(nov(30), week1)
        assertThat(u.leftOut.map { it.id }).isEqualTo(listOf("p-w2-tue", "p-w2-thu", "p-w2-sat"))
        assertThat(plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 1, 2, 3, 4, 5))
        assertThat(u.plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 1, 1, 2, 3, 4))
        assertThat(plan.levels(SessionType.SweetSpot)).isEqualTo(listOf(1, 2, 3, 5))
        assertThat(u.plan.levels(SessionType.SweetSpot)).isEqualTo(listOf(1, 1, 2, 4))
        // VO2max only starts in week 6; everything before it fell one step behind.
        assertThat(plan.levels(SessionType.Vo2Max)).isEqualTo(listOf(4))
        assertThat(u.plan.levels(SessionType.Vo2Max)).isEqualTo(listOf(3))

        val threshold = u.changes.filterIsInstance<PlanChange.Resumed>().single { it.type == SessionType.Threshold }
        assertThat(threshold.missed).isEqualTo(1)
        assertThat(threshold.afterBreak).isFalse()
        assertThat(threshold.firstDate).isEqualTo(dec(3))
        assertThat(threshold.before.name).isEqualTo("Threshold 4×8")
        assertThat(threshold.after.name).isEqualTo("Threshold 3×8")
        // The new levels are the plan now, not an eased version of it.
        assertThat(u.plan.sessions.all { it.adjustment == 0 }).isTrue()
        assertThat(u.plan.sessions.map { it.id to u.plan.dateOf(it) }).isEqualTo(plan.sessions.map { it.id to plan.dateOf(it) })
    }

    @Test fun laterTypesStayWhenOneTypeKeptUp() {
        val u = update(nov(30), week1 + ridden("p-w2-thu", "p-w2-sat"))
        assertThat(u.plan.levels(SessionType.SweetSpot)).isEqualTo(listOf(1, 1, 2, 4))
        assertThat(u.plan.levels(SessionType.Threshold)).isEqualTo(plan.levels(SessionType.Threshold))
        assertThat(u.plan.levels(SessionType.Vo2Max)).isEqualTo(plan.levels(SessionType.Vo2Max))
    }

    @Test fun breakStartsOneLevelLower() {
        // Last ride on Wed 25 Nov: 13 days before 8 Dec, 14 before 9 Dec (both in the recovery week).
        val rides = week1 + ride(nov(25), endurance60)
        val u = update(dec(8), rides)
        assertThat(u.plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 1, 2, 1, 2, 3))
        assertThat(u.changes.filterIsInstance<PlanChange.Resumed>().any { it.afterBreak }).isFalse()
        val afterBreak = update(dec(9), rides)
        assertThat(afterBreak.plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 1, 2, 0, 1, 2))
        assertThat(afterBreak.changes.filterIsInstance<PlanChange.Resumed>().all { it.afterBreak }).isTrue()
    }

    @Test fun easedSessionsStayEased() {
        val eased = plan.copy(weeks = plan.weeks.map { w ->
            w.copy(sessions = w.sessions.map { s ->
                if (s.type == SessionType.Threshold && s.week >= 1) PlanAdaptation.regenerate(plan, s, s.level!! - 1) else s
            })
        })
        val u = update(nov(30), week1 + ridden("p-w2-tue"), eased)
        assertThat(u.plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 0, 0, 1, 2, 3))
        assertThat(u.plan.sessions.filter { it.type == SessionType.Threshold && it.week >= 2 }.map { it.adjustment }.distinct()).isEqualTo(listOf(-1))
    }

    // --- 4. Adaptation ---

    private fun outcome(id: String, rpe: Int) =
        SessionOutcome(id, plan.dateOf(plan.session(id)!!), null, finished = true, hardSec = 1200, raisedSec = 0, loweredSec = 0, rpe = rpe)

    @Test fun appliesAnOpenAdaptation() {
        val rides = week1 + ridden("p-w2-tue", "p-w2-thu")
        val u = update(nov(27), rides, outcomes = listOf(outcome("p-w1-thu", 7), outcome("p-w2-thu", 10)))
        val adapted = u.changes.single() as PlanChange.Adapted
        assertThat(adapted.change.reason).isEqualTo(AdaptReason.StruggledOnce)
        assertThat(adapted.firstDate).isEqualTo(dec(3))
    }

    /** Two easy rides, then a break: the lowered restart is not raised again by the old rides. */
    @Test fun oldEasyRidesDoNotUndoTheRestartAfterABreak() {
        val outcomes = listOf(outcome("p-w1-thu", 4), outcome("p-w2-thu", 4))
        val rides = week1 + ridden("p-w2-tue", "p-w2-thu")
        val today = dec(14)
        val u = update(today, rides, outcomes = outcomes)
        assertThat(u.plan.levels(SessionType.Threshold)).isEqualTo(listOf(0, 1, 2, 1, 2, 3))
        val links = rides.map { LinkedRide(it.plannedSessionId!!, it.rideId, it.durationSec, it.completed) }
        assertThat(PlanAdaptation.adapt(u.plan, today, links, outcomes).changes).isEmpty()
    }

    // --- All together ---

    private fun PlanChange.summary(): String = when (this) {
        is PlanChange.Counted -> "${ride.name} on ${ride.date} for ${session.id}"
        is PlanChange.MadeUp -> "${session.id} made up on $to"
        is PlanChange.Spaced -> "${session.id} spaced to $to"
        is PlanChange.Adapted -> "${change.type} ${change.reason} ${change.delta} ${change.sessionIds}"
        is PlanChange.Resumed -> "$type resumed ($missed missed) $firstDate ${before.name} -> ${after.name}"
    }

    @Test fun randomHistoriesKeepThePlanConsistentAndSettle() {
        val workouts = BuiltInWorkouts.all
        fun minutes(workout: Workout) = if (workout.isFtpTest) 20 else workout.durationSec / 60
        repeat(400) { seed ->
            val random = Random(seed)
            val days = DayOfWeek.entries.shuffled(random).take(random.nextInt(2, 7)).toSet()
            val goal = PlanGoal.entries.random(random)
            val p = PlanGenerator.generate(PlanRequest(goal, 8, days, 60, nov(16)), "p")
            val today = nov(16).plusDays(random.nextLong(0, 56))
            val rides = p.sessions.filter { !p.dateOf(it).isAfter(today) && random.nextInt(100) < 60 }
                .map { ride(p.dateOf(it), it.workout, it.id, minutes = minutes(it.workout)) } +
                List(random.nextInt(0, 6)) {
                    val workout = workouts.random(random)
                    ride(today.minusDays(random.nextLong(0, 14)), workout, minutes = minutes(workout))
                }
            val outcomes = rides.mapNotNull { r ->
                val s = r.plannedSessionId?.let(p::session)?.takeIf { it.level != null } ?: return@mapNotNull null
                SessionOutcome(s.id, r.date, null, finished = true, hardSec = 1200, raisedSec = 0, loweredSec = 0, rpe = random.nextInt(4, 11))
            }

            val u = update(today, rides, p, outcomes)
            val after = rides.after(u)
            val name = "seed $seed, today $today, $goal, $days"
            assertWithMessage(name).that(u.plan.sessions.map { it.id }).containsExactlyElementsIn(p.sessions.map { it.id })
            assertWithMessage(name).that(u.plan.sessions.map { u.plan.dateOf(it) }).containsNoDuplicates()
            assertWithMessage(name).that(u.plan.weeks.map { it.kind }).isEqualTo(p.weeks.map { it.kind })
            assertWithMessage(name).that(u.counted.map { it.ride.rideId }).containsNoDuplicates()
            for (s in p.sessions) {
                val now = u.plan.session(s.id)!!
                assertWithMessage(name).that(now.week).isEqualTo(s.week)
                assertWithMessage(name).that(now.type).isEqualTo(s.type)
                val linked = after.any { it.plannedSessionId == s.id }
                if (linked) assertWithMessage(name).that(now).isEqualTo(s)
                if (now.day != s.day) assertWithMessage(name).that(u.plan.dateOf(now)).isAtLeast(today)
            }

            // A second run may only count a ride for a session the first one lowered; then it is settled.
            val again = update(today, after, u.plan, outcomes)
            val secondRun = "$name, second run after ${u.changes.map { it.summary() }}"
            assertWithMessage(secondRun).that(again.changes.filter { it !is PlanChange.Counted }.map { it.summary() }).isEmpty()
            assertWithMessage(secondRun).that(again.plan).isEqualTo(u.plan)
            assertWithMessage(secondRun).that(update(today, after.after(again), again.plan, outcomes).changes).isEmpty()
        }
    }
}
