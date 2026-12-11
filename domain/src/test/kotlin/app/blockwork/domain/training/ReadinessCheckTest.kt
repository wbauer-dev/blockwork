package app.blockwork.domain.training

import app.blockwork.domain.plan.SessionType
import app.blockwork.domain.plan.WorkoutTemplates
import app.blockwork.domain.training.ReadinessLevel.Amber
import app.blockwork.domain.training.ReadinessLevel.Green
import app.blockwork.domain.training.ReadinessLevel.Red
import app.blockwork.domain.training.ReadinessReason.HardRideYesterday
import app.blockwork.domain.training.ReadinessReason.HeavyLegs
import app.blockwork.domain.training.ReadinessReason.HighFatigue
import app.blockwork.domain.training.ReadinessReason.HighStress
import app.blockwork.domain.training.ReadinessReason.PoorSleep
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

/** Synthetic check-ins and rides only. */
class ReadinessCheckTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val longAgo = today.minusDays(100)
    private val fresh = Fitness(fitness = 50.0, fatigue = 45.0)
    private val veryTired = Fitness(fitness = 50.0, fatigue = 85.0)

    private fun assess(
        checkIn: CheckIn? = null,
        fitness: Fitness? = fresh,
        firstRide: LocalDate? = longAgo,
        lastHardRide: LocalDate? = today.minusDays(3),
    ) = ReadinessCheck.assess(checkIn, fitness, firstRide, lastHardRide, today)

    @Test fun goodCheckInIsGreen() {
        assertThat(assess(CheckIn(4, 4, 3, 5))).isEqualTo(Readiness.GREEN)
        assertThat(assess(checkIn = null)).isEqualTo(Readiness.GREEN)
    }

    @Test fun answersOfTwoMakeAmberUntilThreeOfThem() {
        assertThat(assess(CheckIn(2, 4, 4, 4))).isEqualTo(Readiness(Amber, listOf(PoorSleep)))
        assertThat(assess(CheckIn(2, 2, 4, 3))).isEqualTo(Readiness(Amber, listOf(PoorSleep, HeavyLegs)))
        assertThat(assess(CheckIn(2, 2, 2, 3)).level).isEqualTo(Red)
    }

    @Test fun anyAnswerOfOneIsRed() {
        assertThat(assess(CheckIn(5, 5, 1, 5))).isEqualTo(Readiness(Red, listOf(HighStress)))
    }

    @Test fun twoAmberSourcesMakeRed() {
        val r = assess(CheckIn(3, 2, 4, 4), lastHardRide = today.minusDays(1))
        assertThat(r).isEqualTo(Readiness(Red, listOf(HeavyLegs, HardRideYesterday)))
        assertThat(assess(checkIn = null, fitness = veryTired, lastHardRide = today.minusDays(1)).level).isEqualTo(Red)
    }

    @Test fun hardRideYesterdayAloneIsAmber() {
        assertThat(assess(CheckIn(4, 4, 4, 4), lastHardRide = today.minusDays(1)))
            .isEqualTo(Readiness(Amber, listOf(HardRideYesterday)))
        assertThat(assess(lastHardRide = today.minusDays(2)).level).isEqualTo(Green)
        assertThat(assess(lastHardRide = null).level).isEqualTo(Green)
    }

    @Test fun highFatigueCountsOnlyWithEnoughHistory() {
        assertThat(veryTired.formLevel).isEqualTo(FormLevel.Overreaching)
        assertThat(assess(fitness = veryTired)).isEqualTo(Readiness(Amber, listOf(HighFatigue)))
        assertThat(assess(fitness = veryTired, firstRide = today.minusDays(41)).level).isEqualTo(Green)
        assertThat(assess(fitness = veryTired, firstRide = today.minusDays(42)).level).isEqualTo(Amber)
        assertThat(assess(fitness = null, firstRide = null).level).isEqualTo(Green)
        assertThat(assess(fitness = Fitness(50.0, 75.0)).level).isEqualTo(Green) // form −25: building fitness
    }

    @Test fun answersMustBeOnTheScale() {
        assertThrows(IllegalArgumentException::class.java) { CheckIn(0, 3, 3, 3) }
        assertThrows(IllegalArgumentException::class.java) { CheckIn(3, 3, 3, 6) }
    }

    @Test fun hardRideThresholds() {
        assertThat(ReadinessCheck.isHardRide(ZoneSeconds(3600, 0, 0), isFtpTest = false)).isFalse()
        assertThat(ReadinessCheck.isHardRide(ZoneSeconds(3000, 0, 300), isFtpTest = false)).isTrue()
        assertThat(ReadinessCheck.isHardRide(ZoneSeconds(3000, 1000, 200), isFtpTest = false)).isTrue()
        assertThat(ReadinessCheck.isHardRide(ZoneSeconds(3000, 600, 200), isFtpTest = false)).isFalse()
        assertThat(ReadinessCheck.isHardRide(ZoneSeconds(), isFtpTest = true)).isTrue()
    }

    /** A 1 Hz ride that holds every target of [workout] exactly. */
    private fun ridden(type: SessionType, level: Int, minutes: Int, ftp: Int = 250): ZoneSeconds {
        val w = WorkoutTemplates.create(type, level, minutes, "x", "")
        val samples = w.flatten().flatMapIndexed { i, step ->
            (0 until step.durationSec).map { t ->
                val watts = step.targetWattsAt(t, ftp)
                RideSample(step.startSec + t, 0L, watts, 90.0, 30.0, null, watts, i)
            }
        }
        return IntensityDistribution.powerZones(samples, ftp)
    }

    /** The plan's interval sessions of an hour count as hard, its easy rides do not. */
    @Test fun templateSessionsClassifyAsPlanned() {
        for (type in SessionType.entries.filter { WorkoutTemplates.levels(it) != null }) {
            assertWithMessage("$type").that(ReadinessCheck.isHardRide(ridden(type, 0, 60), isFtpTest = false)).isTrue()
        }
        for (type in listOf(SessionType.Endurance, SessionType.LongRide, SessionType.Recovery)) {
            assertWithMessage("$type").that(ReadinessCheck.isHardRide(ridden(type, 5, 90), isFtpTest = false)).isFalse()
        }
    }
}
