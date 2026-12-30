package app.blockwork.domain.plan

import app.blockwork.domain.Workout
import app.blockwork.domain.training.FtpCheck
import app.blockwork.domain.training.ReadinessLevel
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** How one ride of a planned session went; the app builds it from the ride, its check-in and the RPE answer. */
data class SessionOutcome(
    val sessionId: String,
    val date: LocalDate,
    /** Readiness at the check-in before the ride; null = no check-in. */
    val readiness: ReadinessLevel?,
    /** Done by the [PlanProgress] rule: ran to the end or at least 80 % of the planned duration. */
    val finished: Boolean,
    /** Seconds with a hard target, and how many of them the rider raised or lowered (see [FtpCheck.fingerprint]). */
    val hardSec: Int,
    val raisedSec: Int,
    val loweredSec: Int,
    /** Session RPE on the CR-10 scale (Foster et al. 2001, JSCR 15:109), 1–10; null = not answered. */
    val rpe: Int?,
    /**
     * Furthest step reached, as an index into the session workout's flattened steps ([app.blockwork.domain.training.RideSample.stepIndex]
     * of the ride's samples); null = unknown, taken as having reached the intervals.
     */
    val lastStepIndex: Int? = null,
) {
    init {
        require(rpe == null || rpe in 1..10) { "RPE must be 1–10" }
    }
}

enum class OutcomeVerdict {
    TooHard,
    AsExpected,
    TooEasy,

    /** Stopped before the intervals, or stopped early yet rated easy: the stop had another reason. Not counted. */
    Inconclusive,
}

enum class AdaptReason {
    StruggledOnce,
    StruggledTwice,
    TooEasyTwice,

    /**
     * An eased session went as expected (or easy): the eased sessions move one easing step back toward
     * their planned level (at most one level less eased than the ridden one).
     */
    BackOnPlan,
}

/**
 * Upcoming sessions of [type] that changed level ([sessionIds], in date order); [delta] is the change
 * of the first. [before] and [after] are the first one's workout, for the note shown to the rider.
 * [key] names the ride and rule that caused it; an undone change is kept in
 * [TrainingPlan.dismissedAdaptations] under this key so it does not come back.
 */
data class LevelChange(
    val type: SessionType,
    val reason: AdaptReason,
    val delta: Int,
    val sessionIds: List<String>,
    val before: Workout,
    val after: Workout,
    val key: String,
)

/** [plan] is unchanged (and [changes] empty) when nothing needs adjusting. */
data class Adaptation(val plan: TrainingPlan, val changes: List<LevelChange>)

/**
 * Adapts the progression of interval sessions to how the rider copes with them. Per session type the
 * last two rides count, and only rides started at green readiness or without a check-in (on amber
 * days the session was reduced, and red days say nothing about the plan) whose verdict is not
 * [OutcomeVerdict.Inconclusive].
 *
 * | Outcome                     | Next session of the type    |
 * |-----------------------------|-----------------------------|
 * | Struggled once              | at most the level struggled with |
 * | Struggled twice in a row    | at most one level below the last |
 * | An eased session went as expected or easy | eased sessions at most one level less eased than it, up to their planned level ([PlannedSession.baseLevel]) |
 * | Too easy twice in a row     | at least two levels above the last (skips one) |
 *
 * Except for the return toward the plan, all later sessions of the type move by the same number of
 * levels, so the progression continues from there. An eased ride rated easy counts once: for the
 * return toward the plan, not again as the first of two easy rides. Only sessions with a template
 * level change; types, days and weeks never do. Running it again with the same outcomes changes
 * nothing, and changes listed in [TrainingPlan.dismissedAdaptations] (undone by the rider) are skipped.
 * Two easy rides raise the plan only within [PlanUpdater.BREAK_DAYS] of the last one: after a break
 * they say little about today, and [PlanUpdater] may have lowered the sessions since.
 */
object PlanAdaptation {
    /**
     * Session RPE of a well-matched session of each type (CR-10 anchors: 3 moderate, 5 hard, 7 very hard,
     * 10 maximal). An assumption for this app, not taken from a study; it covers the whole session,
     * warm-up and easy parts included.
     */
    val EXPECTED_RPE: Map<SessionType, IntRange> = mapOf(
        SessionType.Tempo to 4..6,
        SessionType.SweetSpot to 5..7,
        SessionType.Threshold to 6..8,
        SessionType.LongIntervals to 6..8,
        SessionType.Vo2Max to 7..9,
        SessionType.ShortIntervals to 7..9,
    )

    /**
     * - Stopped before the first interval of [session]'s workout: inconclusive, whatever the RPE.
     * - Too hard: intensity lowered for [FtpCheck.LOWERED_SHARE] of the hard time, RPE above the expected
     *   range, or stopped early – unless the RPE is below the range, which makes it inconclusive.
     * - Too easy (finished): intensity raised for [FtpCheck.RAISED_SHARE] of the hard time or RPE below the range.
     */
    fun verdict(session: PlannedSession, outcome: SessionOutcome): OutcomeVerdict {
        val expected = EXPECTED_RPE[session.type]
        val rpe = outcome.rpe
        val belowRange = rpe != null && expected != null && rpe < expected.first
        val aboveRange = rpe != null && expected != null && rpe > expected.last
        val intensity = outcome.hardSec >= FtpCheck.MIN_HARD_SEC
        val lowered = intensity && outcome.loweredSec >= outcome.hardSec * FtpCheck.LOWERED_SHARE
        val raised = intensity && outcome.raisedSec >= outcome.hardSec * FtpCheck.RAISED_SHARE
        val reachedIntervals = outcome.lastStepIndex == null || outcome.lastStepIndex >= firstIntervalStep(session.workout)
        return when {
            !outcome.finished && !reachedIntervals -> OutcomeVerdict.Inconclusive
            lowered || aboveRange -> OutcomeVerdict.TooHard
            !outcome.finished -> if (belowRange) OutcomeVerdict.Inconclusive else OutcomeVerdict.TooHard
            raised || belowRange -> OutcomeVerdict.TooEasy
            else -> OutcomeVerdict.AsExpected
        }
    }

    /** Index of the first flattened step at the workout's highest steady target: the first interval. */
    fun firstIntervalStep(workout: Workout): Int {
        val steps = workout.flatten()
        val top = steps.filter { !it.isRamp && !it.freeRide }.maxOfOrNull { it.fromFtp } ?: return 0
        return steps.indexOfFirst { !it.isRamp && !it.freeRide && it.fromFtp == top }.coerceAtLeast(0)
    }

    /**
     * [outcomes] may hold several rides of one session (a retry after stopping early); the latest counts.
     * [rides] decide which sessions are done ([PlanProgress]); done sessions and those before [today] stay.
     */
    fun adapt(plan: TrainingPlan, today: LocalDate, rides: List<LinkedRide>, outcomes: List<SessionOutcome>): Adaptation {
        var current = plan
        val changes = mutableListOf<LevelChange>()
        for (type in SessionType.entries) {
            val levels = WorkoutTemplates.levels(type) ?: continue
            val counted = counted(current, type, outcomes)
            val (last, lastSession, verdict) = counted.lastOrNull() ?: continue
            val lastLevel = lastSession.level!!
            val previous = counted.getOrNull(counted.size - 2)?.verdict

            val upcoming = current.sessions
                .filter { s ->
                    val date = current.dateOf(s)
                    s.type == type && s.level != null && date.isAfter(last.date) && !date.isBefore(today) &&
                        PlanProgress.status(current, s, today, rides) != SessionStatus.Done
                }
                .sortedBy { current.dateOf(it) }
            val next = upcoming.firstOrNull() ?: continue
            val nextLevel = next.level!!

            /** Every upcoming session moves by the same number of levels, so that [next] lands on [target]. */
            fun shifted(target: Int): Map<String, Int> {
                val delta = target.coerceIn(0, levels - 1) - nextLevel
                return upcoming.associate { it.id to (it.level!! + delta).coerceIn(0, levels - 1) }
            }
            /**
             * Undoes one easing step: upcoming sessions end up at most one level less eased than the
             * ridden one (never above their planned level). Depends only on the ridden session, so it is stable.
             */
            val backTowardPlan = if (lastSession.adjustment < 0) {
                val allowed = lastSession.adjustment + 1
                upcoming.filter { it.adjustment < allowed }
                    .associate { it.id to (it.baseLevel!! + allowed).coerceIn(0, levels - 1) }
                    .filter { (id, level) -> level != current.session(id)!!.level }
            } else {
                emptyMap()
            }
            val wentWell = verdict == OutcomeVerdict.AsExpected || verdict == OutcomeVerdict.TooEasy
            val (reason, newLevels) = when {
                verdict == OutcomeVerdict.TooHard && previous == OutcomeVerdict.TooHard ->
                    AdaptReason.StruggledTwice to shifted(minOf(nextLevel, lastLevel - 1))
                verdict == OutcomeVerdict.TooHard -> AdaptReason.StruggledOnce to shifted(minOf(nextLevel, lastLevel))
                wentWell && backTowardPlan.isNotEmpty() -> AdaptReason.BackOnPlan to backTowardPlan
                // An eased ride rated easy already brought the plan back toward its level; it does not count twice.
                easyTwice(counted, today) -> AdaptReason.TooEasyTwice to shifted(maxOf(nextLevel, lastLevel + 2))
                else -> continue
            }
            val key = key(last, reason)
            if (key in current.dismissedAdaptations) continue
            val changed = upcoming.filter { s -> newLevels[s.id]?.let { it != s.level } == true }
            val first = changed.firstOrNull() ?: continue

            val before = current
            val ids = changed.map { it.id }.toSet()
            current = current.copy(weeks = current.weeks.map { w ->
                w.copy(sessions = w.sessions.map { s -> if (s.id in ids) regenerate(before, s, newLevels.getValue(s.id)) else s })
            })
            val after = current.session(first.id)!!
            changes += LevelChange(type, reason, after.level!! - first.level!!, changed.map { it.id }, first.workout, after.workout, key)
        }
        return Adaptation(current, changes)
    }

    private data class Counted(val outcome: SessionOutcome, val session: PlannedSession, val verdict: OutcomeVerdict)

    /** The rides of [type] that say something about the plan, one per session, oldest first. */
    private fun counted(plan: TrainingPlan, type: SessionType, outcomes: List<SessionOutcome>): List<Counted> =
        outcomes.withIndex()
            .groupBy { it.value.sessionId }
            .values.map { list -> list.maxWith(compareBy<IndexedValue<SessionOutcome>>({ it.value.date }, { it.index })).value }
            .mapNotNull { o -> plan.session(o.sessionId)?.let { o to it } }
            .filter { (o, s) -> s.type == type && s.level != null && (o.readiness == null || o.readiness == ReadinessLevel.Green) }
            .map { (o, s) -> Counted(o, s, verdict(s, o)) }
            .filter { it.verdict != OutcomeVerdict.Inconclusive }
            .sortedBy { it.outcome.date }

    /** The last two rides were too easy, the first of them not an eased one, and no break followed. */
    private fun easyTwice(counted: List<Counted>, today: LocalDate): Boolean {
        val (previous, last) = counted.takeLast(2).takeIf { it.size == 2 } ?: return false
        return last.verdict == OutcomeVerdict.TooEasy && previous.verdict == OutcomeVerdict.TooEasy &&
            previous.session.adjustment >= 0 && ChronoUnit.DAYS.between(last.outcome.date, today) < PlanUpdater.BREAK_DAYS
    }

    private fun key(last: SessionOutcome, reason: AdaptReason) = "${last.sessionId}@${last.date}/${reason.name}"

    /** The level two easy rides in a row earned the next session of [type]; null without them (or if undone). */
    internal fun earnedLevel(plan: TrainingPlan, type: SessionType, today: LocalDate, outcomes: List<SessionOutcome>): Int? {
        val counted = counted(plan, type, outcomes)
        if (!easyTwice(counted, today)) return null
        val last = counted.last()
        return (last.session.level!! + 2).takeIf { key(last.outcome, AdaptReason.TooEasyTwice) !in plan.dismissedAdaptations }
    }

    /** [session] of [plan] rebuilt from its template at [level]. */
    internal fun regenerate(
        plan: TrainingPlan,
        session: PlannedSession,
        level: Int,
        baseLevel: Int? = session.baseLevel,
    ): PlannedSession = session.copy(
        level = level,
        baseLevel = baseLevel,
        workout = WorkoutTemplates.create(
            session.type, level, session.workout.durationSec / 60, session.id, PlanGenerator.context(plan, session),
        ),
    )
}
