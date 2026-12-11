package app.blockwork.domain.training

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Pre-ride check-in, every answer from 1 (worst) to 5 (best): sleep quality, how the legs feel,
 * stress (5 = relaxed) and motivation. Modelled on short self-report wellness questionnaires
 * (Hooper & Mackinnon 1995, Sports Med 20:321; McLean et al. 2010, IJSPP 5:367), which reflect
 * training stress better than most objective markers (Saw et al. 2016, BJSM 50:281).
 */
data class CheckIn(val sleep: Int, val legs: Int, val stress: Int, val motivation: Int) {
    init {
        require(answers.all { it in SCALE }) { "Check-in answers must be in $SCALE" }
    }

    val answers: List<Int> get() = listOf(sleep, legs, stress, motivation)

    companion object {
        val SCALE = 1..5
    }
}

enum class ReadinessLevel { Green, Amber, Red }

enum class ReadinessReason(val title: String) {
    PoorSleep("Poor sleep"),
    HeavyLegs("Heavy legs"),
    HighStress("High stress"),
    LowMotivation("Low motivation"),
    HighFatigue("Very tired from recent training"),
    HardRideYesterday("Hard ride yesterday"),
}

/** [reasons] lists every signal that lowered the level, check-in answers first. */
data class Readiness(val level: ReadinessLevel, val reasons: List<ReadinessReason>) {
    companion object {
        val GREEN = Readiness(ReadinessLevel.Green, emptyList())
    }
}

/**
 * Readiness for today's session from three independent sources: the check-in, form from the
 * fatigue model ([TrainingLoad]) and a hard ride yesterday. The level is the worst source; two
 * amber sources make red.
 */
object ReadinessCheck {
    /** Answers at or below this lower the check-in to amber. */
    const val LOW_ANSWER = 2
    /** This many answers at [LOW_ANSWER] make the check-in red. */
    const val LOW_ANSWERS_FOR_RED = 3
    /** A ride with this much time above threshold (power zone 3) is hard … */
    const val HARD_Z3_SEC = 5 * 60
    /** … and so is one with this much time above the first threshold (zones 2 and 3). */
    const val HARD_Z2_Z3_SEC = 15 * 60

    fun assess(
        checkIn: CheckIn?,
        /** Fitness and fatigue as of this morning (rides up to yesterday). */
        fitness: Fitness?,
        firstRide: LocalDate?,
        lastHardRide: LocalDate?,
        today: LocalDate,
    ): Readiness {
        val sources = mutableListOf<ReadinessLevel>()
        val reasons = mutableListOf<ReadinessReason>()

        if (checkIn != null) {
            sources += checkInLevel(checkIn)
            val low = listOf(
                checkIn.sleep to ReadinessReason.PoorSleep,
                checkIn.legs to ReadinessReason.HeavyLegs,
                checkIn.stress to ReadinessReason.HighStress,
                checkIn.motivation to ReadinessReason.LowMotivation,
            )
            reasons += low.filter { it.first <= LOW_ANSWER }.map { it.second }
        }

        // With less history than the fitness time constant, fitness reads low and form too negative.
        val historyLongEnough = firstRide != null && ChronoUnit.DAYS.between(firstRide, today) >= TrainingLoad.FITNESS_DAYS
        if (historyLongEnough && fitness?.formLevel == FormLevel.Overreaching) {
            sources += ReadinessLevel.Amber
            reasons += ReadinessReason.HighFatigue
        }

        if (lastHardRide == today.minusDays(1)) {
            sources += ReadinessLevel.Amber
            reasons += ReadinessReason.HardRideYesterday
        }

        val level = when {
            ReadinessLevel.Red in sources || sources.count { it == ReadinessLevel.Amber } >= 2 -> ReadinessLevel.Red
            ReadinessLevel.Amber in sources -> ReadinessLevel.Amber
            else -> ReadinessLevel.Green
        }
        return Readiness(level, reasons)
    }

    /** Any answer 1, or [LOW_ANSWERS_FOR_RED] answers at 2 → red; any answer 2 → amber. */
    fun checkInLevel(checkIn: CheckIn): ReadinessLevel {
        val low = checkIn.answers.count { it <= LOW_ANSWER }
        return when {
            checkIn.answers.any { it == 1 } || low >= LOW_ANSWERS_FOR_RED -> ReadinessLevel.Red
            low > 0 -> ReadinessLevel.Amber
            else -> ReadinessLevel.Green
        }
    }

    /**
     * Hard by time in the power zones of [IntensityDistribution]: covers threshold, sweet spot and
     * tempo work of 15+ min (the lightest one-hour plan session, 3 × 6 min threshold, has 18) as well as
     * VO2max and 30/15 work; an FTP test is always hard.
     */
    fun isHardRide(powerZones: ZoneSeconds, isFtpTest: Boolean): Boolean =
        isFtpTest || powerZones.z3 >= HARD_Z3_SEC || powerZones.z2 + powerZones.z3 >= HARD_Z2_Z3_SEC
}
