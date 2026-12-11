package app.blockwork.domain.plan

import app.blockwork.domain.training.ReadinessLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDate

/**
 * 8-week FTP build plan from Mon 16 Nov 2026 (Tue/Thu/Sat). Threshold sessions at levels 0–5:
 * Thu of weeks 1–3 (26 Nov = week 2), then the Tuesdays of weeks 5–7. Synthetic outcomes only.
 */
class PlanAdaptationTest {
    private val plan = PlanGenerator.generate(
        PlanRequest(PlanGoal.FtpBuild, 8, setOf(TUESDAY, THURSDAY, SATURDAY), 60, LocalDate.of(2026, 11, 16)),
        "p",
    )
    private val thresholds = plan.sessions.filter { it.type == SessionType.Threshold }
    private val week1 = "p-w1-thu"
    private val week2 = "p-w2-thu"
    private val friday = LocalDate.of(2026, 11, 27)

    private fun outcome(
        id: String,
        finished: Boolean = true,
        rpe: Int? = 7,
        readiness: ReadinessLevel? = ReadinessLevel.Green,
        raisedSec: Int = 0,
        loweredSec: Int = 0,
        date: LocalDate = plan.dateOf(plan.session(id)!!),
        lastStepIndex: Int? = null,
    ) = SessionOutcome(id, date, readiness, finished, hardSec = 1200, raisedSec = raisedSec, loweredSec = loweredSec, rpe = rpe, lastStepIndex = lastStepIndex)

    private fun ridesFor(outcomes: List<SessionOutcome>) =
        outcomes.mapIndexed { i, o -> LinkedRide(o.sessionId, i.toLong(), if (o.finished) 3600 else 1200, o.finished) }

    private fun adapt(vararg outcomes: SessionOutcome, today: LocalDate = friday) =
        PlanAdaptation.adapt(plan, today, ridesFor(outcomes.toList()), outcomes.toList())

    private fun TrainingPlan.thresholdLevels() = sessions.filter { it.type == SessionType.Threshold }.map { it.level }

    @Test fun planAsAssumed() {
        assertThat(thresholds.map { it.id }).isEqualTo(listOf("p-w1-thu", "p-w2-thu", "p-w3-thu", "p-w5-tue", "p-w6-tue", "p-w7-tue"))
        assertThat(plan.thresholdLevels()).isEqualTo(listOf(0, 1, 2, 3, 4, 5))
    }

    @Test fun asExpectedChangesNothing() {
        val a = adapt(outcome(week1), outcome(week2))
        assertThat(a.changes).isEmpty()
        assertThat(a.plan).isEqualTo(plan)
    }

    /** Stopped early once: the next threshold repeats level 1, later ones follow one level lower. */
    @Test fun struggledOnceRepeatsTheLevel() {
        val a = adapt(outcome(week1), outcome(week2, finished = false))
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 1, 1, 2, 3, 4))
        val change = a.changes.single()
        assertThat(change.type).isEqualTo(SessionType.Threshold)
        assertThat(change.reason).isEqualTo(AdaptReason.StruggledOnce)
        assertThat(change.delta).isEqualTo(-1)
        assertThat(change.sessionIds).isEqualTo(listOf("p-w3-thu", "p-w5-tue", "p-w6-tue", "p-w7-tue"))
        assertThat(change.before.name).isEqualTo("Threshold 4×8")
        assertThat(change.after.name).isEqualTo("Threshold 3×8")

        // Workouts are rebuilt from the template; ids, days, other sessions stay.
        val w3 = a.plan.session("p-w3-thu")!!
        assertThat(w3.workout).isEqualTo(WorkoutTemplates.create(SessionType.Threshold, 1, 60, w3.id, "Week 3 of 8 (build)."))
        assertThat(a.plan.sessions.map { it.id to a.plan.dateOf(it) }).isEqualTo(plan.sessions.map { it.id to plan.dateOf(it) })
        assertThat(a.plan.sessions.filter { it.type != SessionType.Threshold })
            .isEqualTo(plan.sessions.filter { it.type != SessionType.Threshold })

        // The planned level stays, so the plan can show what was adjusted.
        val adjusted = a.plan.sessions.filter { it.type == SessionType.Threshold }
        assertThat(adjusted.map { it.baseLevel }).isEqualTo(listOf(0, 1, 2, 3, 4, 5))
        assertThat(adjusted.map { it.adjustment }).isEqualTo(listOf(0, 0, -1, -1, -1, -1))
        assertThat(plan.sessions.all { it.adjustment == 0 }).isTrue()
    }

    @Test fun struggledTwiceStepsBack() {
        val a = adapt(outcome(week1, loweredSec = 300), outcome(week2, rpe = 9))
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.StruggledTwice)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 1, 0, 1, 2, 3))
    }

    @Test fun tooEasyTwiceSkipsALevel() {
        val a = adapt(outcome(week1, rpe = 5), outcome(week2, rpe = null, raisedSec = 600))
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.TooEasyTwice)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 1, 3, 4, 5, 6))
    }

    /** Week 1 struggled (later thresholds eased by one), then week 2 – eased itself – ridden with [rpe]. */
    private fun easedThenRode(rpe: Int): Adaptation {
        val struggled = outcome(week1, finished = false)
        val eased = PlanAdaptation.adapt(plan, LocalDate.of(2026, 11, 20), emptyList(), listOf(struggled)).plan
        assertThat(eased.thresholdLevels()).isEqualTo(listOf(0, 0, 1, 2, 3, 4))
        val outcomes = listOf(struggled, outcome(week2, rpe = rpe))
        return PlanAdaptation.adapt(eased, friday, ridesFor(outcomes), outcomes)
    }

    @Test fun easedSessionAsExpectedReturnsToPlan() {
        val a = easedThenRode(rpe = 7)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 2, 3, 4, 5))
        val change = a.changes.single()
        assertThat(change.reason).isEqualTo(AdaptReason.BackOnPlan)
        assertThat(change.delta).isEqualTo(1)
        assertThat(change.sessionIds).isEqualTo(listOf("p-w3-thu", "p-w5-tue", "p-w6-tue", "p-w7-tue"))
        assertThat(change.before.name).isEqualTo("Threshold 3×8")
        assertThat(change.after.name).isEqualTo("Threshold 4×8")
        // Exactly the planned sessions again; the ridden, eased week 2 stays as it was.
        for (id in change.sessionIds) assertThat(a.plan.session(id)).isEqualTo(plan.session(id))
        assertThat(a.plan.session(week2)!!.adjustment).isEqualTo(-1)
    }

    @Test fun easedSessionRatedEasyAlsoReturnsToPlan() {
        val a = easedThenRode(rpe = 4)
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.BackOnPlan)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 2, 3, 4, 5))
    }

    @Test fun backOnPlanIsStable() {
        val a = easedThenRode(rpe = 7)
        val outcomes = listOf(outcome(week1, finished = false), outcome(week2, rpe = 7))
        val again = PlanAdaptation.adapt(a.plan, friday, ridesFor(outcomes), outcomes)
        assertThat(again.changes).isEmpty()
        assertThat(again.plan).isEqualTo(a.plan)
    }

    /** The eased ride rated easy counts once: it brings the plan back, but is not the first of two easy rides. */
    @Test fun easyEasedRideCountsOnce() {
        val back = easedThenRode(rpe = 4).plan
        val afterW3 = listOf(outcome(week1, finished = false), outcome(week2, rpe = 4), outcome("p-w3-thu", rpe = 4))
        val once = PlanAdaptation.adapt(back, LocalDate.of(2026, 12, 4), ridesFor(afterW3), afterW3)
        assertThat(once.changes).isEmpty()

        // Easy again at the planned level: now two easy rides in a row raise as usual.
        val afterW5 = afterW3 + outcome("p-w5-tue", rpe = 4)
        val a = PlanAdaptation.adapt(back, LocalDate.of(2026, 12, 16), ridesFor(afterW5), afterW5)
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.TooEasyTwice)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 2, 3, 5, 6))
    }

    /** Struggled twice (eased by two), then one good eased ride: one easing step back, not all the way to the plan. */
    @Test fun backTowardPlanUndoesOneStep() {
        val w1 = outcome(week1, finished = false)
        val once = PlanAdaptation.adapt(plan, LocalDate.of(2026, 11, 20), emptyList(), listOf(w1)).plan
        val w2 = outcome(week2, finished = false)
        val twice = PlanAdaptation.adapt(once, friday, ridesFor(listOf(w1, w2)), listOf(w1, w2)).plan
        assertThat(twice.thresholdLevels()).isEqualTo(listOf(0, 0, 0, 1, 2, 3))

        val outcomes = listOf(w1, w2, outcome("p-w3-thu", rpe = 7))
        val a = PlanAdaptation.adapt(twice, LocalDate.of(2026, 12, 4), ridesFor(outcomes), outcomes)
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.BackOnPlan)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 0, 2, 3, 4))
        assertThat(PlanAdaptation.adapt(a.plan, LocalDate.of(2026, 12, 4), ridesFor(outcomes), outcomes).changes).isEmpty()

        // The next good ride, still eased by one, brings the rest back to the plan.
        val more = outcomes + outcome("p-w5-tue", rpe = 7)
        val b = PlanAdaptation.adapt(a.plan, LocalDate.of(2026, 12, 16), ridesFor(more), more)
        assertThat(b.changes.single().reason).isEqualTo(AdaptReason.BackOnPlan)
        assertThat(b.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 0, 2, 4, 5))
    }

    /** An easy eased ride with no eased session left to bring back still counts as the second of two easy rides. */
    @Test fun nothingToBringBackFallsThroughToTooEasyTwice() {
        // Week 2 eased to level 1 (planned 2); every upcoming threshold is as planned.
        val custom = plan.copy(weeks = plan.weeks.map { w ->
            w.copy(sessions = w.sessions.map { s ->
                when (s.id) {
                    week1 -> s.copy(level = 1, baseLevel = 1)
                    week2 -> s.copy(level = 1, baseLevel = 2)
                    else -> s
                }
            })
        })
        val outcomes = listOf(outcome(week1, rpe = 4), outcome(week2, rpe = 4))
        val a = PlanAdaptation.adapt(custom, friday, ridesFor(outcomes), outcomes)
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.TooEasyTwice)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(1, 1, 3, 4, 5, 6))
    }

    /** An undone change (its key dismissed in the plan) does not come back on later runs; new rides still adapt. */
    @Test fun dismissedChangeStaysUndone() {
        val outcomes = listOf(outcome(week1), outcome(week2, finished = false))
        val change = PlanAdaptation.adapt(plan, friday, ridesFor(outcomes), outcomes).changes.single()
        assertThat(change.key).isEqualTo("p-w2-thu@2026-11-26/StruggledOnce")
        val dismissed = plan.copy(dismissedAdaptations = setOf(change.key))

        val again = PlanAdaptation.adapt(dismissed, LocalDate.of(2026, 12, 1), ridesFor(outcomes), outcomes)
        assertThat(again.changes).isEmpty()
        assertThat(again.plan).isEqualTo(dismissed)

        val later = outcomes + outcome("p-w3-thu", finished = false)
        val a = PlanAdaptation.adapt(dismissed, LocalDate.of(2026, 12, 4), ridesFor(later), later)
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.StruggledTwice)
        assertThat(a.plan.dismissedAdaptations).isEqualTo(setOf(change.key))
    }

    @Test fun tooEasyOnceChangesNothing() {
        assertThat(adapt(outcome(week1), outcome(week2, rpe = 4)).changes).isEmpty()
    }

    /** Amber and red days say nothing about the plan; rides without check-in count. */
    @Test fun onlyGreenOrUncheckedRidesCount() {
        assertThat(adapt(outcome(week1), outcome(week2, finished = false, readiness = ReadinessLevel.Amber)).changes).isEmpty()
        assertThat(adapt(outcome(week1), outcome(week2, finished = false, readiness = ReadinessLevel.Red)).changes).isEmpty()
        assertThat(adapt(outcome(week1), outcome(week2, finished = false, readiness = null)).changes).hasSize(1)
        // The amber ride is skipped, so the two struggled green rides around it are "in a row".
        val w3 = LocalDate.of(2026, 12, 3)
        val a = adapt(
            outcome(week1, finished = false),
            outcome(week2, readiness = ReadinessLevel.Amber, rpe = 3),
            outcome("p-w3-thu", finished = false),
            today = w3.plusDays(1),
        )
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.StruggledTwice)
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 1, 2, 1, 2, 3))
    }

    /** A retry of the same session replaces the first attempt. */
    @Test fun latestRideOfASessionCounts() {
        val stopped = outcome(week2, finished = false)
        val retry = outcome(week2, date = friday)
        assertThat(adapt(outcome(week1), stopped, retry).changes).isEmpty()
        assertThat(adapt(outcome(week1), retry, stopped.copy(date = friday)).changes).hasSize(1)
    }

    @Test fun runningAgainChangesNothing() {
        val outcomes = listOf(outcome(week1, finished = false), outcome(week2, finished = false))
        val once = PlanAdaptation.adapt(plan, friday, ridesFor(outcomes), outcomes)
        val twice = PlanAdaptation.adapt(once.plan, friday, ridesFor(outcomes), outcomes)
        assertThat(twice.changes).isEmpty()
        assertThat(twice.plan).isEqualTo(once.plan)
    }

    /** Sessions before today stay, even if missed; the next one ahead is adjusted. */
    @Test fun pastSessionsStay() {
        val a = adapt(outcome(week1), outcome(week2, finished = false), today = LocalDate.of(2026, 12, 4))
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 1, 2, 1, 2, 3))
        assertThat(a.changes.single().sessionIds).isEqualTo(listOf("p-w5-tue", "p-w6-tue", "p-w7-tue"))
    }

    /** Levels stay within the table: no step below level 0. */
    @Test fun levelsStayInRange() {
        val a = adapt(outcome(week1, finished = false), today = LocalDate.of(2026, 11, 20))
        assertThat(a.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 1, 2, 3, 4))
        val b = PlanAdaptation.adapt(a.plan, LocalDate.of(2026, 11, 27), emptyList(), listOf(outcome(week1, finished = false), outcome(week2, finished = false)))
        assertThat(b.plan.thresholdLevels()).isEqualTo(listOf(0, 0, 0, 1, 2, 3))
    }

    @Test fun sessionsWithoutLevelStay() {
        val imported = plan.copy(weeks = plan.weeks.map { w -> w.copy(sessions = w.sessions.map { it.copy(level = null) }) })
        val outcomes = listOf(outcome(week1, finished = false), outcome(week2, finished = false))
        val a = PlanAdaptation.adapt(imported, friday, ridesFor(outcomes), outcomes)
        assertThat(a.changes).isEmpty()
        assertThat(a.plan).isEqualTo(imported)
    }

    @Test fun verdicts() {
        fun v(o: SessionOutcome) = PlanAdaptation.verdict(plan.session(week1)!!, o)
        assertThat(v(outcome(week1))).isEqualTo(OutcomeVerdict.AsExpected)
        assertThat(v(outcome(week1, rpe = null))).isEqualTo(OutcomeVerdict.AsExpected)
        assertThat(v(outcome(week1, finished = false))).isEqualTo(OutcomeVerdict.TooHard)
        assertThat(v(outcome(week1, loweredSec = 299))).isEqualTo(OutcomeVerdict.AsExpected)
        assertThat(v(outcome(week1, loweredSec = 300))).isEqualTo(OutcomeVerdict.TooHard)
        assertThat(v(outcome(week1, rpe = 9))).isEqualTo(OutcomeVerdict.TooHard)
        assertThat(v(outcome(week1, rpe = 5))).isEqualTo(OutcomeVerdict.TooEasy)
        assertThat(v(outcome(week1, raisedSec = 600))).isEqualTo(OutcomeVerdict.TooEasy)
        // Struggling wins over a raised intensity.
        assertThat(v(outcome(week1, raisedSec = 600, rpe = 10))).isEqualTo(OutcomeVerdict.TooHard)
        // Too little hard time: intensity changes do not count.
        assertThat(v(outcome(week1, raisedSec = 200).copy(hardSec = 200))).isEqualTo(OutcomeVerdict.AsExpected)
        // RPE is judged per type: 9 is fine for VO2max.
        val vo2 = plan.sessions.first { it.type == SessionType.Vo2Max }
        assertThat(PlanAdaptation.verdict(vo2, outcome(week1, rpe = 9))).isEqualTo(OutcomeVerdict.AsExpected)
    }

    /** Threshold 3×6 (week 1): warm-up ramp is step 0, the first interval step 1. */
    @Test fun stoppingCountsOnlyDuringTheIntervals() {
        fun v(o: SessionOutcome) = PlanAdaptation.verdict(plan.session(week1)!!, o)
        assertThat(PlanAdaptation.firstIntervalStep(plan.session(week1)!!.workout)).isEqualTo(1)
        // Stopped in the warm-up: says nothing about the intervals, whatever the RPE.
        assertThat(v(outcome(week1, finished = false, lastStepIndex = 0))).isEqualTo(OutcomeVerdict.Inconclusive)
        assertThat(v(outcome(week1, finished = false, lastStepIndex = 0, rpe = 9))).isEqualTo(OutcomeVerdict.Inconclusive)
        // Stopped during the intervals: struggled, unless rated easy (stopped for another reason).
        assertThat(v(outcome(week1, finished = false, lastStepIndex = 1, rpe = null))).isEqualTo(OutcomeVerdict.TooHard)
        assertThat(v(outcome(week1, finished = false, lastStepIndex = 3, rpe = 7))).isEqualTo(OutcomeVerdict.TooHard)
        assertThat(v(outcome(week1, finished = false, lastStepIndex = 3, rpe = 3))).isEqualTo(OutcomeVerdict.Inconclusive)
        // A finished ride reached everything.
        assertThat(v(outcome(week1, lastStepIndex = 6, rpe = 3))).isEqualTo(OutcomeVerdict.TooEasy)
    }

    @Test fun firstIntervalOfThirtyFifteen() {
        val w = WorkoutTemplates.create(SessionType.ShortIntervals, 2, 60, "s", "")
        val i = PlanAdaptation.firstIntervalStep(w)
        assertThat(w.flatten()[i].label).isEqualTo("On")
        assertThat(w.flatten().take(i).none { it.label == "On" }).isTrue()
    }

    /** A test ride ended after a minute and rated easy changes nothing. */
    @Test fun shortTestRideChangesNothing() {
        val a = adapt(outcome(week1), outcome(week2, finished = false, lastStepIndex = 0, rpe = 2))
        assertThat(a.changes).isEmpty()
        assertThat(adapt(outcome(week1), outcome(week2, finished = false, lastStepIndex = 0, rpe = null)).changes).isEmpty()
    }

    /** Rides that do not count are skipped, so the struggles around one are still "in a row". */
    @Test fun inconclusiveRidesAreSkipped() {
        val a = adapt(
            outcome(week1, finished = false),
            outcome(week2, finished = false, lastStepIndex = 0),
            outcome("p-w3-thu", finished = false),
            today = LocalDate.of(2026, 12, 4),
        )
        assertThat(a.changes.single().reason).isEqualTo(AdaptReason.StruggledTwice)
    }
}
