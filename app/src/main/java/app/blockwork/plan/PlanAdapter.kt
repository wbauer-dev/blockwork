package app.blockwork.plan

import app.blockwork.data.plans.PlanRepository
import app.blockwork.data.rides.RideRepository
import app.blockwork.domain.plan.LevelChange
import app.blockwork.domain.plan.PlanAdaptation
import app.blockwork.domain.plan.PlanChange
import app.blockwork.domain.plan.PlanUpdate
import app.blockwork.domain.plan.PlanUpdater
import app.blockwork.domain.plan.TrainingPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** A saved [PlanAdaptation]; [before] is the plan to restore on undo. */
data class AppliedAdaptation(val before: TrainingPlan, val changes: List<LevelChange>)

/**
 * Runs [PlanAdaptation] on the active plan after a ride, and [PlanUpdater] when the rider asks for it, and
 * stores the results (PLAN.md §3.7, §3.8).
 */
@Singleton
class PlanAdapter @Inject constructor(
    private val plans: PlanRepository,
    private val rides: RideRepository,
) {
    /** Null when there is no active plan or nothing to change. */
    suspend fun adapt(today: LocalDate = LocalDate.now()): AppliedAdaptation? {
        val plan = plans.activePlan.first() ?: return null
        val outcomes = withContext(Dispatchers.IO) { rides.sessionOutcomes(plan) }
        val adaptation = PlanAdaptation.adapt(plan, today, rides.planRides.first(), outcomes)
        if (adaptation.changes.isEmpty() || !plans.update(adaptation.plan)) return null
        return AppliedAdaptation(plan, adaptation.changes)
    }

    /**
     * The rider undid [applied]: restores the plan and remembers the changes as dismissed, so later
     * runs do not apply them again. False if the plan was ended or replaced meanwhile.
     */
    suspend fun undo(applied: AppliedAdaptation): Boolean = plans.update(
        applied.before.copy(dismissedAdaptations = applied.before.dismissedAdaptations + applied.changes.map { it.key }),
    )

    /** Restores the plan without dismissing anything, to run [adapt] again on a changed answer. */
    suspend fun revert(applied: AppliedAdaptation): Boolean = plans.update(applied.before)

    /** Compares the active plan with all rides since it started; stores nothing. Null without a plan. */
    suspend fun proposeUpdate(today: LocalDate = LocalDate.now()): PlanUpdate? {
        val plan = plans.activePlan.first() ?: return null
        return withContext(Dispatchers.Default) {
            val ridden = rides.riddenWorkouts(plan.startDate.minusDays(PlanUpdater.BREAK_DAYS.toLong()))
            PlanUpdater.update(plan, today, ridden, rides.sessionOutcomes(plan))
        }
    }

    /** Stores [update]. False (and nothing changed) if the plan is no longer the one it was made for. */
    suspend fun applyUpdate(update: PlanUpdate): Boolean = withContext(NonCancellable) {
        if (plans.activePlan.first() != update.before || !plans.update(update.plan)) return@withContext false
        rides.linkToSessions(update.counted.associate { it.ride.rideId to it.session.id })
        true
    }

    /** Restores the plan and the ride links from before [update]; adaptations in it count as dismissed, as in [undo]. */
    suspend fun undoUpdate(update: PlanUpdate): Boolean = withContext(NonCancellable) {
        val dismissed = update.changes.filterIsInstance<PlanChange.Adapted>().map { it.change.key }
        val restored = update.before.copy(dismissedAdaptations = update.before.dismissedAdaptations + dismissed)
        if (!plans.update(restored)) return@withContext false
        rides.linkToSessions(update.counted.associate { it.ride.rideId to it.ride.plannedSessionId })
        true
    }
}
