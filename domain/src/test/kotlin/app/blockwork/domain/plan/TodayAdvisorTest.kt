package app.blockwork.domain.plan

import app.blockwork.domain.Segment
import app.blockwork.domain.training.Readiness
import app.blockwork.domain.training.ReadinessLevel
import app.blockwork.domain.training.ReadinessReason
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDate

/**
 * Plan used throughout (starts Mon 16 Nov 2026): week 1 Tue FTP test, Thu threshold, Sat long ride;
 * weeks 2–3 Tue sweet spot, Thu threshold, Sat long ride; week 4 (recovery) Tue recovery, Thu FTP test.
 */
class TodayAdvisorTest {
    private val plan = PlanGenerator.generate(
        PlanRequest(PlanGoal.FtpBuild, 4, setOf(TUESDAY, THURSDAY, SATURDAY), 60, LocalDate.of(2026, 11, 16)),
        "p",
    )
    private val monday = LocalDate.of(2026, 11, 16)
    private fun day(offset: Int): LocalDate = monday.plusDays(offset.toLong())

    private val green = Readiness.GREEN
    private val amber = Readiness(ReadinessLevel.Amber, listOf(ReadinessReason.PoorSleep))
    private val red = Readiness(ReadinessLevel.Red, listOf(ReadinessReason.PoorSleep, ReadinessReason.HardRideYesterday))

    private fun advise(date: LocalDate, readiness: Readiness, p: TrainingPlan = plan, rides: List<LinkedRide> = emptyList()) =
        TodayAdvisor.advise(p, date, rides, readiness)

    private fun sessionOn(date: LocalDate, type: SessionType): PlannedSession {
        val s = plan.sessionsOn(date).single()
        assertThat(s.type).isEqualTo(type)
        return s
    }

    private fun assertRecoverySpin(advice: TodayAdvice, minutes: Int) {
        assertThat(advice.workout.durationSec).isEqualTo(minutes * 60)
        assertThat(advice.workout.segments).containsExactly(Segment.Steady(minutes * 60, 0.50, "Easy"))
        assertThat(advice.workout.description).startsWith("Easy day instead of ${advice.session.workout.name}.")
    }

    @Test fun greenRidesThePlan() {
        val thu = sessionOn(day(10), SessionType.Threshold)
        assertThat(advise(day(10), green)).isEqualTo(TodayAdvice.AsPlanned(green, thu))
        assertThat(advise(day(10), green)!!.workout).isEqualTo(thu.workout)
    }

    @Test fun amberHardSessionLosesOneInterval() {
        val thu = sessionOn(day(10), SessionType.Threshold)
        assertThat(thu.workout.name).isEqualTo("Threshold 3×8")
        val advice = advise(day(10), amber)
        assertThat(advice).isInstanceOf(TodayAdvice.Reduced::class.java)
        assertThat(advice!!.workout.name).isEqualTo("Threshold 2×8")
        assertThat(advice.workout.id).isEqualTo(thu.id)
        assertThat(advice.workout.durationSec).isEqualTo(thu.workout.durationSec)
        assertThat(advice.workout.description).startsWith("Week 2 of 4 (build).")
        assertThat(advice.countsForSession).isTrue()
    }

    @Test fun amberEasySessionAsPlanned() {
        val sat = sessionOn(day(12), SessionType.LongRide)
        assertThat(advise(day(12), amber)).isEqualTo(TodayAdvice.AsPlanned(amber, sat))
    }

    /** Imported sessions have no template level and cannot be reduced. */
    @Test fun amberWithoutLevelAsPlanned() {
        val imported = plan.copy(weeks = plan.weeks.map { w -> w.copy(sessions = w.sessions.map { it.copy(level = null) }) })
        assertThat(advise(day(10), amber, imported)).isInstanceOf(TodayAdvice.AsPlanned::class.java)
    }

    /** Thursday's threshold: Friday is free and Saturday's long ride is easy. */
    @Test fun redMovesHardSessionToNextFreeDay() {
        val thu = sessionOn(day(10), SessionType.Threshold)
        val advice = advise(day(10), red) as TodayAdvice.Moved
        assertThat(advice.to).isEqualTo(day(11))
        assertThat(advice.plan.dateOf(advice.plan.session(thu.id)!!)).isEqualTo(day(11))
        assertThat(advice.plan.session(thu.id)!!.workout).isEqualTo(thu.workout)
        assertThat(advice.countsForSession).isFalse()
        assertRecoverySpin(advice, 30)
        assertThat(advice.workout.id).isEqualTo("${thu.id}-recovery")
    }

    /** Tuesday's sweet spot: Wednesday and Friday border Thursday's threshold, Sunday is free. */
    @Test fun movedSessionKeepsHardDaysApart() {
        sessionOn(day(8), SessionType.SweetSpot)
        val advice = advise(day(8), red) as TodayAdvice.Moved
        assertThat(advice.to).isEqualTo(day(13))
    }

    @Test fun ftpTestMovesAlreadyOnAmber() {
        sessionOn(day(1), SessionType.FtpTest)
        val advice = advise(day(1), amber) as TodayAdvice.Moved
        assertThat(advice.to).isEqualTo(day(6))
        assertThat(advise(day(1), green)).isInstanceOf(TodayAdvice.AsPlanned::class.java)
    }

    /** No day left in the plan week: the session is left out, not pushed into the next week. */
    @Test fun leftOutWhenWeekIsOver() {
        val thu = sessionOn(day(10), SessionType.Threshold)
        val onSunday = (PlanEditor.move(plan, thu.id, day(13), today = day(7), rides = emptyList()) as PlanEdit.Ok).plan
        val advice = advise(day(13), red, onSunday)
        assertThat(advice).isInstanceOf(TodayAdvice.LeftOut::class.java)
        assertThat(advice!!.session.id).isEqualTo(thu.id)
        assertThat(advice.countsForSession).isFalse()
        assertRecoverySpin(advice, 30)
    }

    @Test fun redEasySessionBecomesRecoverySpin() {
        val sat = sessionOn(day(12), SessionType.LongRide)
        val advice = advise(day(12), red)
        assertThat(advice).isInstanceOf(TodayAdvice.RecoveryInstead::class.java)
        assertThat(advice!!.countsForSession).isTrue()
        assertThat(advice.workout.id).isEqualTo(sat.id)
        assertRecoverySpin(advice, 30)
    }

    @Test fun plannedRecoveryStaysAsItIs() {
        val tue = sessionOn(day(22), SessionType.Recovery)
        assertThat(advise(day(22), red)).isEqualTo(TodayAdvice.AsPlanned(red, tue))
    }

    @Test fun nothingToAdviseWithoutOpenSessionToday() {
        assertThat(advise(day(7), red)).isNull() // rest day
        val thu = sessionOn(day(10), SessionType.Threshold)
        val started = listOf(LinkedRide(thu.id, rideId = 1, durationSec = 600, completed = false))
        assertThat(advise(day(10), red, rides = started)).isNull()
    }
}
