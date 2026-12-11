package app.blockwork.domain.plan

import app.blockwork.domain.Workout
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WorkoutTemplatesTest {
    private val intervalTypes = SessionType.entries.filter { WorkoutTemplates.levels(it) != null }

    /** Seconds at the workout's highest steady target, i.e. the interval work. */
    private fun workSec(w: Workout): Int {
        val steps = w.flatten().filter { !it.isRamp }
        val top = steps.maxOf { it.fromFtp }
        return steps.filter { it.fromFtp == top }.sumOf { it.durationSec }
    }

    private fun topTarget(w: Workout) = w.flatten().maxOf { maxOf(it.fromFtp, it.toFtp) }

    @Test fun levelsOnlyForIntervalTypes() {
        assertThat(intervalTypes).containsExactly(
            SessionType.Tempo, SessionType.SweetSpot, SessionType.Threshold,
            SessionType.Vo2Max, SessionType.LongIntervals, SessionType.ShortIntervals,
        )
        assertThat(WorkoutTemplates.levels(SessionType.Tempo)).isEqualTo(8)
        assertThat(WorkoutTemplates.levels(SessionType.Threshold)).isEqualTo(9)
    }

    @Test fun reducedDropsOneIntervalAtSameIntensityAndDuration() {
        val planned = WorkoutTemplates.create(SessionType.Threshold, 1, 60, "t", "Week 2.")
        val reduced = WorkoutTemplates.create(SessionType.Threshold, 1, 60, "t", "Week 2.", reduced = true)
        assertThat(planned.name).isEqualTo("Threshold 3×8")
        assertThat(reduced.name).isEqualTo("Threshold 2×8")
        assertThat(reduced.durationSec).isEqualTo(planned.durationSec)
        assertThat(reduced.description).endsWith("Lighter version for today: one interval less.")
    }

    @Test fun reducedThirtyFifteenDropsOneSet() {
        val planned = WorkoutTemplates.create(SessionType.ShortIntervals, 2, 60, "s", "")
        val reduced = WorkoutTemplates.create(SessionType.ShortIntervals, 2, 60, "s", "", reduced = true)
        assertThat(planned.name).isEqualTo("30/15 intervals 3×10")
        assertThat(reduced.name).isEqualTo("30/15 intervals 2×10")
        assertThat(reduced.durationSec).isEqualTo(planned.durationSec)
    }

    /** A single interval cannot lose one: it gets a third shorter. */
    @Test fun reducedSingleIntervalGetsShorter() {
        val planned = WorkoutTemplates.create(SessionType.Tempo, 0, 30, "x", "")
        assertThat(planned.name).isEqualTo("Tempo 2×6")
        val one = WorkoutTemplates.create(SessionType.Threshold, 8, 30, "x", "")
        assertThat(one.name).isEqualTo("Threshold 1×17")
        val reduced = WorkoutTemplates.create(SessionType.Threshold, 8, 30, "x", "", reduced = true)
        assertThat(reduced.name).isEqualTo("Threshold 1×11")
        assertThat(reduced.description).endsWith("a shorter interval.")
    }

    @Test fun reducedIsLighterForEveryTypeLevelAndLength() {
        for (type in intervalTypes) for (level in 0 until WorkoutTemplates.levels(type)!!) for (minutes in listOf(30, 60, 90)) {
            val planned = WorkoutTemplates.create(type, level, minutes, "x", "")
            val reduced = WorkoutTemplates.create(type, level, minutes, "x", "", reduced = true)
            val what = "$type level $level, $minutes min"
            assertWithMessage(what).that(reduced.durationSec).isEqualTo(planned.durationSec)
            assertWithMessage(what).that(topTarget(reduced)).isEqualTo(topTarget(planned))
            assertWithMessage(what).that(workSec(reduced)).isLessThan(workSec(planned))
            assertWithMessage(what).that(workSec(reduced)).isAtLeast(workSec(planned) / 2)
        }
    }

    @Test fun reducedChangesNothingForEasySessions() {
        for (type in listOf(SessionType.Endurance, SessionType.LongRide, SessionType.Recovery)) {
            assertThat(WorkoutTemplates.create(type, 2, 60, "e", "", reduced = true))
                .isEqualTo(WorkoutTemplates.create(type, 2, 60, "e", ""))
        }
    }

    /** levelOf finds a level whose template is identical – the lowest one if short sessions collapse levels. */
    @Test fun levelOfRecognisesTemplates() {
        for (type in intervalTypes) for (level in 0 until WorkoutTemplates.levels(type)!!) for (minutes in listOf(30, 60, 90)) {
            val w = WorkoutTemplates.create(type, level, minutes, "id", "Week 1 of 4 (build).")
            val found = WorkoutTemplates.levelOf(type, w)
            val what = "$type level $level, $minutes min"
            assertWithMessage(what).that(found).isNotNull()
            assertWithMessage(what).that(found).isAtMost(level)
            assertWithMessage(what).that(WorkoutTemplates.create(type, found!!, minutes, "id", "").segments).isEqualTo(w.segments)
        }
        // 60 min: threshold level 4 (4×10) is cut to 3×10, which is level 3.
        assertThat(WorkoutTemplates.levelOf(SessionType.Threshold, WorkoutTemplates.create(SessionType.Threshold, 4, 60, "t", ""))).isEqualTo(3)
    }

    @Test fun levelOfRejectsOtherWorkouts() {
        val sweetSpot = WorkoutTemplates.create(SessionType.SweetSpot, 2, 60, "s", "")
        assertThat(WorkoutTemplates.levelOf(SessionType.Threshold, sweetSpot)).isNull()
        assertThat(WorkoutTemplates.levelOf(SessionType.Endurance, WorkoutTemplates.create(SessionType.Endurance, 1, 60, "e", ""))).isNull()
        val edited = sweetSpot.copy(segments = sweetSpot.segments.dropLast(1))
        assertThat(WorkoutTemplates.levelOf(SessionType.SweetSpot, edited)).isNull()
    }
}
