package app.blockwork.domain.plan

import java.time.LocalDate

enum class SessionStatus { Done, Partial, Missed, Today, Upcoming }

/** A recorded ride linked to a planned session. */
data class LinkedRide(val plannedSessionId: String, val rideId: Long, val durationSec: Int, val completed: Boolean)

object PlanProgress {
    /** A ride counts as done if the workout ran to the end or at least 80 % of its duration. */
    const val DONE_FRACTION = 0.8

    /**
     * A ramp test ends when the rider can't go on, usually long before its last step, so it counts from
     * here on: the 5 min warmup and 5 ramp minutes, up to 74 % of the FTP setting. An honest test is only
     * shorter if the real FTP is below about 56 % of the setting (FTP = 75 % of the best minute).
     */
    const val MIN_RAMP_TEST_SEC = 10 * 60

    /** Whether a ride of this length counts as [session] done. */
    fun isDone(session: PlannedSession, durationSec: Int, completed: Boolean): Boolean =
        completed || durationSec >= session.workout.durationSec * DONE_FRACTION ||
            (durationSec >= MIN_RAMP_TEST_SEC && isRampTest(session))

    /** A test that gets harder until its last step; imported tests of a fixed length (e.g. 20 min) are not. */
    private fun isRampTest(session: PlannedSession): Boolean {
        if (session.type != SessionType.FtpTest) return false
        val steps = session.workout.flatten()
        return steps.isNotEmpty() && steps.last().toFtp > steps.first().fromFtp &&
            steps.all { maxOf(it.fromFtp, it.toFtp) <= steps.last().toFtp }
    }

    fun status(plan: TrainingPlan, session: PlannedSession, today: LocalDate, rides: List<LinkedRide>): SessionStatus {
        val linked = rides.filter { it.plannedSessionId == session.id }
        val date = plan.dateOf(session)
        return when {
            linked.any { isDone(session, it.durationSec, it.completed) } -> SessionStatus.Done
            linked.isNotEmpty() -> SessionStatus.Partial
            date.isBefore(today) -> SessionStatus.Missed
            date.isEqual(today) -> SessionStatus.Today
            else -> SessionStatus.Upcoming
        }
    }

    /** First session today or later that is not done yet. */
    fun nextSession(plan: TrainingPlan, today: LocalDate, rides: List<LinkedRide>): PlannedSession? =
        plan.sessions.firstOrNull {
            !plan.dateOf(it).isBefore(today) && status(plan, it, today, rides) != SessionStatus.Done
        }

    fun doneCount(plan: TrainingPlan, today: LocalDate, rides: List<LinkedRide>): Int =
        plan.sessions.count { status(plan, it, today, rides) == SessionStatus.Done }
}
