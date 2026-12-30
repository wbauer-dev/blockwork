package app.blockwork.ui.plan

import app.blockwork.domain.plan.PlanChange
import app.blockwork.domain.plan.PlanGenerator
import app.blockwork.domain.plan.PlanGoal
import app.blockwork.domain.plan.PlanRequest
import app.blockwork.domain.plan.PlanUpdater
import app.blockwork.domain.plan.RiddenWorkout
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDate

/** Texts of the update sheet for a synthetic FTP build plan (Tue/Thu/Sat from Mon 16 Nov 2026). */
class PlanUpdateTextTest {
    private val plan = PlanGenerator.generate(
        PlanRequest(PlanGoal.FtpBuild, 8, setOf(TUESDAY, THURSDAY, SATURDAY), 60, LocalDate.of(2026, 11, 16)),
        "p",
    )

    private fun nov(day: Int) = LocalDate.of(2026, 11, day)

    private fun ride(id: Long, date: LocalDate, sessionId: String?, sweetSpotSec: Int = 0) =
        RiddenWorkout(id, "My ride", date, 3600, true, false, sweetSpotSec > 0, mapOf(65 to 3600 - sweetSpotSec, 88 to sweetSpotSec), sessionId)

    private val week1 = listOf("p-w1-tue", "p-w1-thu", "p-w1-sat").mapIndexed { i, id ->
        ride(i + 1L, plan.dateOf(plan.session(id)!!), id)
    }

    @Test fun onPlan() {
        val u = PlanUpdater.update(plan, nov(22), week1, emptyList())
        assertThat(u.summary()).isEqualTo("You are on plan: no missed sessions, no off-plan rides. Nothing to change.")
        assertThat(u.leftOutNote()).isNull()
    }

    @Test fun countedAndSpaced() {
        val u = PlanUpdater.update(plan, nov(25), week1 + ride(9, nov(25), null, sweetSpotSec = 1800), emptyList())
        assertThat(u.summary()).isEqualTo("Since the plan started: 1 session missed, 1 off-plan ride.")
        assertThat(u.changes.map { it.describe() }).isEqualTo(
            listOf(
                "My ride (${nov(25).dayLabel()}) counts for Sweet spot 3×10, planned for ${nov(24).dayLabel()}.",
                "Threshold 3×8 moves from ${nov(26).dayLabel()} to ${nov(27).dayLabel()} – to keep it apart from your off-plan hard ride.",
            ),
        )
    }

    @Test fun missedWeek() {
        val u = PlanUpdater.update(plan, nov(30), week1, emptyList())
        assertThat(u.summary()).isEqualTo("Since the plan started: 3 sessions missed.")
        val texts = u.changes.filterIsInstance<PlanChange.Resumed>().associate { it.type.title to it.describe() }
        val thursday = LocalDate.of(2026, 12, 3).dayLabel()
        assertThat(texts["Threshold"]).isEqualTo(
            "Threshold continues with Threshold 3×8 instead of Threshold 4×8 on $thursday – you missed 1 session. Later ones follow from there.",
        )
        assertThat(texts["VO2max"]).contains("it builds on the sessions you missed.")
        assertThat(u.leftOutNote()).isEqualTo(
            "Left out: Sweet spot 3×10 (${nov(24).dayLabel()}), Threshold 3×8 (${nov(26).dayLabel()}), " +
                "Long ride 90 min (${nov(28).dayLabel()}). Missed work is not stacked onto later days.",
        )
    }
}
