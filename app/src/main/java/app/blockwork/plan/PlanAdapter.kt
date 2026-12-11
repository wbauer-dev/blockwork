package app.blockwork.plan

import app.blockwork.data.plans.PlanRepository
import app.blockwork.data.rides.RideRepository
import app.blockwork.domain.plan.LevelChange
import app.blockwork.domain.plan.PlanAdaptation
import app.blockwork.domain.plan.TrainingPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** A saved [PlanAdaptation]; [before] is the plan to restore on undo. */
data class AppliedAdaptation(val before: TrainingPlan, val changes: List<LevelChange>)

/** Runs [PlanAdaptation] on the active plan after a ride and stores the result (PLAN.md §3.7). */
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
}
