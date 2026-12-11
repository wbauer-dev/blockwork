package app.blockwork.domain.plan

import app.blockwork.domain.Workout
import app.blockwork.domain.training.Readiness
import app.blockwork.domain.training.ReadinessLevel
import java.time.LocalDate

/** What to ride today instead of, or as, today's planned [session]. */
sealed interface TodayAdvice {
    val readiness: Readiness
    val session: PlannedSession

    /** What to ride today. */
    val workout: Workout

    /** Today's ride is linked to [session]; otherwise it is an unplanned ride. */
    val countsForSession: Boolean

    data class AsPlanned(override val readiness: Readiness, override val session: PlannedSession) : TodayAdvice {
        override val workout: Workout get() = session.workout
        override val countsForSession: Boolean get() = true
    }

    /** Amber, hard session: the same session with one interval (or set) less, same intensity and duration. */
    data class Reduced(
        override val readiness: Readiness,
        override val session: PlannedSession,
        override val workout: Workout,
    ) : TodayAdvice {
        override val countsForSession: Boolean get() = true
    }

    /** Red, easy session: a short recovery spin in its place; the session shows as partly done. */
    data class RecoveryInstead(
        override val readiness: Readiness,
        override val session: PlannedSession,
        override val workout: Workout,
    ) : TodayAdvice {
        override val countsForSession: Boolean get() = true
    }

    /** The hard session (or test) moves to [to]; [plan] is the edited plan. Today: an unplanned recovery spin. */
    data class Moved(
        override val readiness: Readiness,
        override val session: PlannedSession,
        override val workout: Workout,
        val to: LocalDate,
        val plan: TrainingPlan,
    ) : TodayAdvice {
        override val countsForSession: Boolean get() = false
    }

    /**
     * No suitable day left this week: the session is left out and will show as missed – missed work is
     * not made up by stacking sessions. Today: an unplanned recovery spin.
     */
    data class LeftOut(
        override val readiness: Readiness,
        override val session: PlannedSession,
        override val workout: Workout,
    ) : TodayAdvice {
        override val countsForSession: Boolean get() = false
    }
}

/**
 * Adjusts today's planned session to [Readiness]:
 *
 * | Readiness | Hard session        | Easy session     | FTP test |
 * |-----------|---------------------|------------------|----------|
 * | Green     | as planned          | as planned       | as planned |
 * | Amber     | one interval less   | as planned       | moved    |
 * | Red       | moved               | recovery instead | moved    |
 *
 * "Moved" means the next free day of the same plan week (Monday–Sunday) with no hard session on
 * the day before or after; if there is none, the session is left out. A planned recovery spin
 * stays as it is. Sessions without a template level (imported) cannot be reduced and stay as planned.
 */
object TodayAdvisor {
    const val RECOVERY_MAX_MINUTES = 30
    const val RECOVERY_MIN_MINUTES = 20

    /** Null when nothing is planned for today or today's session already has a ride. */
    fun advise(plan: TrainingPlan, today: LocalDate, rides: List<LinkedRide>, readiness: Readiness): TodayAdvice? {
        val session = plan.sessionsOn(today).firstOrNull() ?: return null
        if (PlanProgress.status(plan, session, today, rides) != SessionStatus.Today) return null
        val level = readiness.level
        return when {
            level == ReadinessLevel.Green || session.type == SessionType.Recovery -> TodayAdvice.AsPlanned(readiness, session)
            session.type == SessionType.FtpTest -> move(plan, session, today, rides, readiness)
            level == ReadinessLevel.Amber && session.type.hard ->
                reduced(plan, session)?.let { TodayAdvice.Reduced(readiness, session, it) }
                    ?: TodayAdvice.AsPlanned(readiness, session)
            level == ReadinessLevel.Amber -> TodayAdvice.AsPlanned(readiness, session)
            session.type.hard -> move(plan, session, today, rides, readiness)
            else -> TodayAdvice.RecoveryInstead(readiness, session, recoverySpin(session, session.id))
        }
    }

    private fun reduced(plan: TrainingPlan, session: PlannedSession): Workout? {
        val level = session.level ?: return null
        val workout = WorkoutTemplates.create(
            session.type, level, session.workout.durationSec / 60, session.id,
            PlanGenerator.context(plan, session), reduced = true,
        )
        return workout.takeIf { it.segments != session.workout.segments }
    }

    private fun move(
        plan: TrainingPlan,
        session: PlannedSession,
        today: LocalDate,
        rides: List<LinkedRide>,
        readiness: Readiness,
    ): TodayAdvice {
        val spin = recoverySpin(session, "${session.id}-recovery")
        val sunday = TrainingPlan.mondayOf(today).plusDays(6)
        var day = today.plusDays(1)
        while (!day.isAfter(sunday)) {
            if (plan.sessionsOn(day).isEmpty() && !hardOn(plan, day.minusDays(1), session) && !hardOn(plan, day.plusDays(1), session)) {
                val edit = PlanEditor.move(plan, session.id, day, today, rides)
                if (edit is PlanEdit.Ok) return TodayAdvice.Moved(readiness, session, spin, day, edit.plan)
            }
            day = day.plusDays(1)
        }
        return TodayAdvice.LeftOut(readiness, session, spin)
    }

    /** A hard session other than [moving] (which leaves today) on [date]. */
    private fun hardOn(plan: TrainingPlan, date: LocalDate, moving: PlannedSession): Boolean =
        plan.sessionsOn(date).any { it.id != moving.id && it.type.hard }

    private fun recoverySpin(session: PlannedSession, id: String): Workout {
        val minutes = (session.workout.durationSec / 60 / 5 * 5).coerceIn(RECOVERY_MIN_MINUTES, RECOVERY_MAX_MINUTES)
        return WorkoutTemplates.create(SessionType.Recovery, 0, minutes, id, "Easy day instead of ${session.workout.name}.")
    }
}
