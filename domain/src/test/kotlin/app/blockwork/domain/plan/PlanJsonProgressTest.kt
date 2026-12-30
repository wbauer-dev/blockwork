package app.blockwork.domain.plan

import app.blockwork.domain.io.PlanJson
import app.blockwork.domain.io.WorkoutImportException
import app.blockwork.domain.training.BuiltInWorkouts
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDate

class PlanJsonProgressTest {
    private val plan = PlanGenerator.generate(
        PlanRequest(PlanGoal.FtpBuild, 4, setOf(TUESDAY, THURSDAY, SATURDAY), 60, LocalDate.of(2026, 11, 16)),
        "orig",
    )

    @Test fun roundTripRedatesAndReassignsIds() {
        assertRoundTrip(plan)
    }

    /** Polarized plans carry the newer session types and 30/15 sets (several repeat blocks per workout). */
    @Test fun roundTripPolarized() {
        val polarized = PlanGenerator.generate(
            PlanRequest(PlanGoal.Polarized, 12, setOf(TUESDAY, THURSDAY, SATURDAY, SUNDAY), 60, LocalDate.of(2026, 11, 16)),
            "orig",
        )
        assertThat(polarized.sessions.map { it.type })
            .containsAtLeast(SessionType.LongIntervals, SessionType.ShortIntervals, SessionType.Vo2Max)
        assertRoundTrip(polarized)
    }

    private fun assertRoundTrip(plan: TrainingPlan) {
        val text = PlanJson.encode(plan)
        assertThat(text).contains("\"format\":\"blockwork-plan\"")
        val copy = PlanJson.decode(text, "new", LocalDate.of(2027, 3, 3))
        assertThat(copy.startDate).isEqualTo(LocalDate.of(2027, 3, 1))
        assertThat(copy.goal).isEqualTo(plan.goal)
        assertThat(copy.weeks.map { it.kind }).isEqualTo(plan.weeks.map { it.kind })
        assertThat(copy.sessions.map { it.type }).isEqualTo(plan.sessions.map { it.type })
        assertThat(copy.sessions.map { it.workout.segments }).isEqualTo(plan.sessions.map { it.workout.segments })
        assertThat(copy.sessions.all { it.id.startsWith("new-") && it.workout.id == it.id }).isTrue()
    }

    @Test fun exportCarriesNoIdsAndImportIgnoresStoredOnes() {
        assertThat(PlanJson.encode(plan)).doesNotContain("\"id\"")
        val stored = PlanJson.encode(plan, includeIds = true)
        assertThat(stored).contains("\"id\":\"orig-w1-tue\"")
        val imported = PlanJson.decode(stored, "new", LocalDate.of(2027, 3, 3))
        assertThat(imported.sessions.all { it.id.startsWith("new-") }).isTrue()
    }

    @Test fun storedIdsRoundTrip() {
        val stored = PlanJson.decode(PlanJson.encode(plan, includeIds = true), "orig", plan.startDate, keepIds = true)
        assertThat(stored).isEqualTo(plan)
    }

    @Test fun levelsSurviveStorageAndExport() {
        assertThat(plan.sessions.mapNotNull { it.level }).isNotEmpty()
        val stored = PlanJson.decode(PlanJson.encode(plan, includeIds = true), "orig", plan.startDate, keepIds = true)
        assertThat(stored.sessions.map { it.level }).isEqualTo(plan.sessions.map { it.level })
        val imported = PlanJson.decode(PlanJson.encode(plan), "new", plan.startDate)
        assertThat(imported.sessions.map { it.level }).isEqualTo(plan.sessions.map { it.level })
    }

    /** Undone adaptations are kept in storage only; exports and imports start without them. */
    @Test fun dismissedAdaptationsOnlyInStorage() {
        val dismissed = plan.copy(dismissedAdaptations = setOf("orig-w2-thu@2026-11-26/StruggledOnce"))
        assertThat(PlanJson.decode(PlanJson.encode(dismissed, includeIds = true), "orig", plan.startDate, keepIds = true)).isEqualTo(dismissed)
        assertThat(PlanJson.encode(dismissed)).doesNotContain("dismissed")
        assertThat(PlanJson.encode(plan, includeIds = true)).doesNotContain("dismissed")
        assertThat(PlanJson.decode(PlanJson.encode(dismissed, includeIds = true), "new", plan.startDate).dismissedAdaptations).isEmpty()
    }

    /** An adapted plan keeps both levels, in storage and in exports; unadapted sessions store only one. */
    @Test fun adjustmentsSurviveStorageAndExport() {
        val outcomes = listOf(SessionOutcome("orig-w1-thu", plan.dateOf(plan.session("orig-w1-thu")!!), null, false, 1200, 0, 0, 7))
        val adapted = PlanAdaptation.adapt(plan, LocalDate.of(2026, 11, 20), emptyList(), outcomes).plan
        assertThat(adapted.sessions.count { it.adjustment == -1 }).isGreaterThan(0)
        val text = PlanJson.encode(adapted, includeIds = true)
        assertThat(Regex("\"baseLevel\"").findAll(text).count()).isEqualTo(adapted.sessions.count { it.adjustment != 0 })
        assertThat(PlanJson.decode(text, "orig", plan.startDate, keepIds = true)).isEqualTo(adapted)
        val imported = PlanJson.decode(PlanJson.encode(adapted), "new", plan.startDate)
        assertThat(imported.sessions.map { it.adjustment }).isEqualTo(adapted.sessions.map { it.adjustment })
    }

    /** Plans stored before sessions carried a level get it back from their template workouts. */
    @Test fun missingLevelsAreRecognisedFromTheWorkouts() {
        val legacy = PlanJson.encode(plan, includeIds = true).replace(Regex(""","level":\d+"""), "")
        assertThat(legacy).doesNotContain("\"level\"")
        val stored = PlanJson.decode(legacy, "orig", plan.startDate, keepIds = true)
        assertThat(stored).isEqualTo(plan)
    }

    /** Hand-made sessions match no template and stay without level; out-of-range levels are not trusted. */
    @Test fun foreignWorkoutsGetNoLevel() {
        val threshold = plan.sessions.first { it.type == SessionType.Threshold }
        val foreign = threshold.copy(workout = threshold.workout.copy(segments = threshold.workout.segments.dropLast(1)), level = null)
        val edited = plan.copy(weeks = plan.weeks.map { w -> w.copy(sessions = w.sessions.map { if (it.id == threshold.id) foreign else it }) })
        val decoded = PlanJson.decode(PlanJson.encode(edited, includeIds = true), "orig", plan.startDate, keepIds = true)
        assertThat(decoded.session(threshold.id)!!.level).isNull()

        val bogus = PlanJson.encode(plan, includeIds = true).replace(Regex(""""level":\d+"""), "\"level\":99")
        val fixed = PlanJson.decode(bogus, "orig", plan.startDate, keepIds = true)
        assertThat(fixed.sessions.map { it.level }).isEqualTo(plan.sessions.map { it.level })
    }

    /** A ramp test started from a stored plan must still offer the FTP estimate afterwards. */
    @Test fun ftpTestFlagSurvivesRoundTrip() {
        assertThat(plan.sessions.filter { it.workout.isFtpTest }.map { it.type }.distinct()).containsExactly(SessionType.FtpTest)
        val copy = PlanJson.decode(PlanJson.encode(plan), "new", plan.startDate)
        assertThat(copy.sessions.map { it.workout.isFtpTest }).isEqualTo(plan.sessions.map { it.workout.isFtpTest })
    }

    /** Plans stored before ids were persisted derive the same ids as before, so their rides stay linked. */
    @Test fun storedPlanWithoutIdsKeepsDerivedIds() {
        val old = PlanJson.decode(PlanJson.encode(plan), "orig", plan.startDate, keepIds = true)
        assertThat(old.sessions.map { it.id }).isEqualTo(plan.sessions.map { it.id })
    }

    @Test fun rejectsDuplicateStoredIds() {
        val dup = PlanJson.encode(plan, includeIds = true).replace("\"orig-w1-thu\"", "\"orig-w1-tue\"")
        assertThat(assertThrows(WorkoutImportException::class.java) { PlanJson.decode(dup, "orig", plan.startDate, keepIds = true) })
            .hasMessageThat().contains("duplicate")
    }

    @Test fun legacyPlanFormatStillImports() {
        val legacy = PlanJson.encode(plan).replace("\"blockwork-plan\"", "\"indoortrain-plan\"")
        assertThat(legacy).contains("\"indoortrain-plan\"")
        assertThat(PlanJson.looksLikePlan(legacy)).isTrue()
        assertThat(PlanJson.decode(legacy, "old", LocalDate.of(2027, 3, 3)).weeks).hasSize(plan.weeks.size)
    }

    @Test fun rejectsBadFiles() {
        assertThrows(WorkoutImportException::class.java) { PlanJson.decode("{}", "x", LocalDate.now()) }
        assertThrows(WorkoutImportException::class.java) {
            PlanJson.decode("""{"format":"blockwork-workout","name":"x","goal":"FtpBuild","weeks":[]}""", "x", LocalDate.now())
        }
        val dupDay = PlanJson.encode(plan).replace("\"THURSDAY\"", "\"TUESDAY\"")
        assertThat(assertThrows(WorkoutImportException::class.java) { PlanJson.decode(dupDay, "x", LocalDate.now()) })
            .hasMessageThat().contains("same day")
    }

    /** A ramp test is ended at exhaustion, around minute 20 of 30 with a correct FTP setting. */
    @Test fun rampTestEndedAtExhaustionIsDone() {
        val test = plan.sessions[0]
        assertThat(test.type).isEqualTo(SessionType.FtpTest)
        val today = plan.dateOf(test)
        fun status(session: PlannedSession, minutes: Int) =
            PlanProgress.status(plan, session, today, listOf(LinkedRide(session.id, 1, minutes * 60, completed = false)))
        assertThat(status(test, 20)).isEqualTo(SessionStatus.Done)
        assertThat(status(test, 10)).isEqualTo(SessionStatus.Done)
        // Stopped in the warmup or right after it.
        assertThat(status(test, 9)).isEqualTo(SessionStatus.Partial)
        // Also after storing the plan.
        val stored = PlanJson.decode(PlanJson.encode(plan, includeIds = true), "orig", plan.startDate, keepIds = true)
        assertThat(status(stored.session(test.id)!!, 20)).isEqualTo(SessionStatus.Done)

        val ride = LinkedRide(test.id, 1, durationSec = 1200, completed = false)
        assertThat(PlanProgress.nextSession(plan, today, listOf(ride))).isEqualTo(plan.sessions[1])
        assertThat(PlanProgress.doneCount(plan, today, listOf(ride))).isEqualTo(1)

        // Only ramp tests: a test of fixed length and interval sessions keep the 80 % rule.
        val fixedLength = test.copy(workout = BuiltInWorkouts.byId("builtin-2x20")!!.copy(id = test.id, isFtpTest = true))
        assertThat(status(fixedLength, 20)).isEqualTo(SessionStatus.Partial)
        assertThat(status(plan.sessions[1], 20)).isEqualTo(SessionStatus.Partial)
    }

    @Test fun statuses() {
        val first = plan.sessions[0]   // Tue 17 Nov
        val second = plan.sessions[1]  // Thu 19 Nov
        val today = LocalDate.of(2026, 11, 19)
        val partial = LinkedRide(first.id, 1, durationSec = 300, completed = false)
        assertThat(PlanProgress.status(plan, first, today, emptyList())).isEqualTo(SessionStatus.Missed)
        assertThat(PlanProgress.status(plan, first, today, listOf(partial))).isEqualTo(SessionStatus.Partial)
        assertThat(PlanProgress.status(plan, first, today, listOf(partial.copy(completed = true)))).isEqualTo(SessionStatus.Done)
        assertThat(PlanProgress.status(plan, second, today, emptyList())).isEqualTo(SessionStatus.Today)
        assertThat(PlanProgress.status(plan, plan.sessions[2], today, emptyList())).isEqualTo(SessionStatus.Upcoming)
        val done80 = LinkedRide(second.id, 2, durationSec = (second.workout.durationSec * 0.8).toInt(), completed = false)
        assertThat(PlanProgress.nextSession(plan, today, listOf(done80))).isEqualTo(plan.sessions[2])
        assertThat(PlanProgress.doneCount(plan, today, listOf(done80, partial))).isEqualTo(1)
    }
}
