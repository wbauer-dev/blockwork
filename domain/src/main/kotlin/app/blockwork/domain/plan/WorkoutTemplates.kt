package app.blockwork.domain.plan

import app.blockwork.domain.Segment
import app.blockwork.domain.Workout
import app.blockwork.domain.training.BuiltInWorkouts
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Parameterized workouts for the plan generator. Interval sessions follow progression
 * tables: a higher [level] means more reps, then longer reps, then higher intensity.
 * Every session is warmup + main set + endurance filler + cooldown and lasts exactly the
 * requested time.
 */
object WorkoutTemplates {

    /** reps × repMin at pct FTP with restMin between reps. */
    private data class Prog(val reps: Int, val repMin: Int, val pct: Double, val restMin: Int)

    private val sweetSpot = listOf(
        Prog(3, 8, 0.88, 4), Prog(3, 10, 0.88, 4), Prog(3, 12, 0.89, 4), Prog(2, 15, 0.90, 5),
        Prog(2, 18, 0.90, 5), Prog(2, 20, 0.91, 5), Prog(3, 15, 0.92, 5), Prog(2, 25, 0.92, 5), Prog(3, 20, 0.93, 5),
    )
    private val threshold = listOf(
        Prog(3, 6, 0.95, 4), Prog(3, 8, 0.97, 4), Prog(4, 8, 0.98, 4), Prog(3, 10, 1.00, 5),
        Prog(4, 10, 1.00, 5), Prog(3, 12, 1.00, 5), Prog(2, 15, 1.02, 6), Prog(3, 15, 1.02, 6), Prog(2, 20, 1.00, 8),
    )
    private val vo2max = listOf(
        Prog(4, 3, 1.10, 3), Prog(5, 3, 1.10, 3), Prog(6, 3, 1.10, 3), Prog(4, 4, 1.12, 4),
        Prog(5, 4, 1.12, 4), Prog(6, 4, 1.12, 4), Prog(5, 4, 1.15, 4), Prog(6, 4, 1.15, 4), Prog(5, 5, 1.12, 5),
    )
    private val tempo = listOf(
        Prog(2, 12, 0.80, 5), Prog(2, 15, 0.80, 5), Prog(2, 20, 0.82, 5), Prog(3, 15, 0.83, 5),
        Prog(2, 25, 0.84, 5), Prog(3, 20, 0.85, 5), Prog(2, 30, 0.85, 5), Prog(3, 25, 0.85, 5),
    )

    /** 4×8-style long intervals (Seiler et al., 2013): 2–3 min rest, around FTP. */
    private val longIntervals = listOf(
        Prog(3, 6, 1.00, 2), Prog(3, 8, 1.00, 2), Prog(4, 6, 1.02, 2), Prog(4, 7, 1.02, 2),
        Prog(4, 8, 1.02, 2), Prog(4, 8, 1.04, 2), Prog(5, 8, 1.02, 2), Prog(5, 8, 1.04, 2), Prog(4, 10, 1.02, 3),
    )

    /** sets × reps of 30 s on / 15 s off at pct FTP (Rønnestad et al., 2015 used 3 × 13). */
    private data class SetProg(val sets: Int, val reps: Int, val pct: Double)

    private val shortIntervals = listOf(
        SetProg(2, 10, 1.18), SetProg(2, 12, 1.18), SetProg(3, 10, 1.18), SetProg(3, 11, 1.20),
        SetProg(3, 12, 1.20), SetProg(3, 13, 1.20), SetProg(3, 13, 1.22), SetProg(4, 12, 1.20), SetProg(4, 13, 1.20),
    )
    private const val SHORT_ON_SEC = 30
    private const val SHORT_OFF_SEC = 15
    private const val SET_REST_SEC = 180
    private const val REDUCED_NOTE = "Lighter version for today:"

    /**
     * [reduced] (interval sessions only): one interval less – one set less for 30/15 – at the same
     * intensity and total duration; a single interval gets a third shorter instead.
     */
    fun create(
        type: SessionType,
        level: Int,
        minutes: Int,
        id: String,
        context: String,
        reduced: Boolean = false,
    ): Workout = when (type) {
        SessionType.Endurance -> endurance(id, minutes, level, "Endurance", context)
        SessionType.LongRide -> endurance(id, minutes, level, "Long ride", context)
        SessionType.Recovery -> steady(id, "Recovery spin $minutes min", minutes, 0.50, "$context Very easy spin to recover.")
        SessionType.Tempo -> intervals(id, "Tempo", tempo, level, minutes, context, reduced)
        SessionType.SweetSpot -> intervals(id, "Sweet spot", sweetSpot, level, minutes, context, reduced)
        SessionType.Threshold -> intervals(id, "Threshold", threshold, level, minutes, context, reduced)
        SessionType.Vo2Max -> intervals(id, "VO2max", vo2max, level, minutes, context, reduced)
        SessionType.LongIntervals -> intervals(id, "Long intervals", longIntervals, level, minutes, context, reduced)
        SessionType.ShortIntervals -> shortIntervals(id, level, minutes, context, reduced)
        SessionType.FtpTest -> BuiltInWorkouts.rampTest.copy(
            id = id,
            description = "$context ${BuiltInWorkouts.rampTest.description}",
        )
    }

    /** Number of progression levels of an interval session type; null for types without progression. */
    fun levels(type: SessionType): Int? = when (type) {
        SessionType.Tempo -> tempo.size
        SessionType.SweetSpot -> sweetSpot.size
        SessionType.Threshold -> threshold.size
        SessionType.Vo2Max -> vo2max.size
        SessionType.LongIntervals -> longIntervals.size
        SessionType.ShortIntervals -> shortIntervals.size
        SessionType.Endurance, SessionType.LongRide, SessionType.Recovery, SessionType.FtpTest -> null
    }

    /**
     * The lowest level whose template has exactly the segments of [workout] (same duration), or null.
     * Gives plans stored before sessions carried their level a level again. Short sessions can make
     * neighbouring levels identical; the lowest is the cautious choice.
     */
    fun levelOf(type: SessionType, workout: Workout): Int? {
        val count = levels(type) ?: return null
        val seconds = workout.durationSec
        if (seconds <= 0 || seconds % 60 != 0) return null
        return (0 until count).firstOrNull { level ->
            create(type, level, seconds / 60, workout.id, "").segments == workout.segments
        }
    }

    private fun endurance(id: String, minutes: Int, level: Int, title: String, context: String): Workout {
        val pct = 0.65 + 0.01 * min(level, 5)
        val warm = 5 * 60
        val cool = 5 * 60
        return Workout(
            id = id,
            name = "$title $minutes min",
            description = "$context Steady zone 2 at ${pctText(pct)} FTP.",
            segments = listOf(
                Segment.Ramp(warm, 0.50, pct, "Warmup"),
                Segment.Steady(minutes * 60 - warm - cool, pct, "Endurance"),
                Segment.Ramp(cool, pct, 0.45, "Cooldown"),
            ),
        )
    }

    private fun steady(id: String, name: String, minutes: Int, pct: Double, description: String) = Workout(
        id = id,
        name = name,
        description = description,
        segments = listOf(Segment.Steady(minutes * 60, pct, "Easy")),
    )

    private fun intervals(
        id: String,
        title: String,
        table: List<Prog>,
        level: Int,
        minutes: Int,
        context: String,
        reduced: Boolean,
    ): Workout {
        val warm = (if (minutes >= 45) 10 else 8) * 60
        val cool = 5 * 60
        val available = minutes * 60 - warm - cool
        val planned = fit(table[level.coerceIn(0, table.lastIndex)], available)
        val p = if (!reduced) planned else if (planned.reps > 1) {
            planned.copy(reps = planned.reps - 1)
        } else {
            planned.copy(repMin = max(1, (planned.repMin * 2.0 / 3).roundToInt()))
        }
        val main = p.reps * p.repMin * 60 + (p.reps - 1) * p.restMin * 60
        val filler = available - main
        val segments = buildList {
            add(Segment.Ramp(warm, 0.50, 0.75, "Warmup"))
            val on = Segment.Steady(p.repMin * 60, p.pct, title)
            if (p.reps == 1) {
                add(on)
            } else {
                add(Segment.Repeat(p.reps - 1, listOf(on, Segment.Steady(p.restMin * 60, 0.55, "Recovery"))))
                add(on)
            }
            if (filler > 0) add(Segment.Steady(filler, 0.65, "Endurance"))
            add(Segment.Ramp(cool, 0.60, 0.45, "Cooldown"))
        }
        return Workout(
            id = id,
            name = "$title ${p.reps}×${p.repMin}",
            description = "$context ${p.reps} × ${p.repMin} min at ${pctText(p.pct)} FTP" +
                (if (p.reps > 1) " with ${p.restMin} min easy between." else ".") +
                (if (!reduced) "" else if (planned.reps > 1) " $REDUCED_NOTE one interval less." else " $REDUCED_NOTE a shorter interval."),
            segments = segments,
        )
    }

    private fun shortIntervals(id: String, level: Int, minutes: Int, context: String, reduced: Boolean): Workout {
        val warm = (if (minutes >= 45) 10 else 8) * 60
        val cool = 5 * 60
        val available = minutes * 60 - warm - cool
        val planned = fitSets(shortIntervals[level.coerceIn(0, shortIntervals.lastIndex)], available)
        val p = if (!reduced) planned else if (planned.sets > 1) {
            planned.copy(sets = planned.sets - 1)
        } else {
            planned.copy(reps = max(1, (planned.reps * 2.0 / 3).roundToInt()))
        }
        val filler = available - setsDuration(p)
        val set = Segment.Repeat(
            p.reps,
            listOf(Segment.Steady(SHORT_ON_SEC, p.pct, "On"), Segment.Steady(SHORT_OFF_SEC, 0.50, "Off")),
        )
        val segments = buildList {
            add(Segment.Ramp(warm, 0.50, 0.75, "Warmup"))
            repeat(p.sets) { i ->
                if (i > 0) add(Segment.Steady(SET_REST_SEC, 0.50, "Set rest"))
                add(set)
            }
            if (filler > 0) add(Segment.Steady(filler, 0.65, "Endurance"))
            add(Segment.Ramp(cool, 0.60, 0.45, "Cooldown"))
        }
        return Workout(
            id = id,
            name = "30/15 intervals ${p.sets}×${p.reps}",
            description = "$context ${p.sets} " + (if (p.sets == 1) "set" else "sets") +
                " of ${p.reps} × (30 s at ${pctText(p.pct)} / 15 s easy)" +
                (if (p.sets > 1) ", ${SET_REST_SEC / 60} min easy between sets." else ".") +
                (if (!reduced) "" else if (planned.sets > 1) " $REDUCED_NOTE one set less." else " $REDUCED_NOTE fewer repeats."),
            segments = segments,
        )
    }

    private fun setsDuration(p: SetProg) = p.sets * p.reps * (SHORT_ON_SEC + SHORT_OFF_SEC) + (p.sets - 1) * SET_REST_SEC

    /** Like [fit] for 30/15 sets: fewer sets and/or reps, keeping the most work (ties: more sets). */
    private fun fitSets(p: SetProg, availableSec: Int): SetProg {
        if (setsDuration(p) <= availableSec) return p
        val candidates = (p.sets downTo 1).flatMap { sets ->
            (p.reps downTo 1).map { reps -> p.copy(sets = sets, reps = reps) }
        }.filter { setsDuration(it) <= availableSec }
        return candidates.maxWithOrNull(compareBy<SetProg>({ it.sets * it.reps }, { it.sets }))
            ?: p.copy(sets = 1, reps = max(1, availableSec / (SHORT_ON_SEC + SHORT_OFF_SEC)))
    }

    /**
     * If the main set does not fit into [availableSec], picks the variant with fewer and/or
     * shorter reps that keeps the most work time (ties: more reps). Rest stays unchanged.
     */
    private fun fit(p: Prog, availableSec: Int): Prog {
        fun total(q: Prog) = (q.reps * q.repMin + (q.reps - 1) * q.restMin) * 60
        if (total(p) <= availableSec) return p
        val candidates = (p.reps downTo 1).flatMap { reps ->
            (p.repMin downTo 1).map { repMin -> p.copy(reps = reps, repMin = repMin) }
        }.filter { total(it) <= availableSec }
        return candidates.maxWithOrNull(compareBy<Prog>({ it.reps * it.repMin }, { it.reps }))
            ?: p.copy(reps = 1, repMin = max(1, availableSec / 60))
    }

    private fun pctText(f: Double) = "${(f * 100).roundToInt()} %"
}
