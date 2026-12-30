package app.blockwork.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.blockwork.domain.plan.AdaptReason
import app.blockwork.domain.plan.LevelChange
import app.blockwork.plan.AppliedAdaptation
import app.blockwork.ui.common.plural
import app.blockwork.ui.plan.dayLabel
import java.time.LocalDate
import app.blockwork.ui.common.answerSegmentColors
import kotlin.math.abs

/** After a ride (not a ramp test): the RPE answer and, for plan rides, what the plan adaptation did with it. */
data class PostRideUi(
    val rideId: Long,
    /** Linked to a plan session: the answer also adapts the plan. */
    val planRide: Boolean,
    val rpe: Int? = null,
    /** The adaptation ran for this ride (after the RPE answer, or on Done without one). */
    val adapted: Boolean = false,
    val applied: AppliedAdaptation? = null,
    val undone: Boolean = false,
)

/** CR-10 anchors (Foster et al. 2001); values between anchors get a plain description. */
private fun rpeLabel(rpe: Int): String = when (rpe) {
    1 -> "Very easy"
    2 -> "Easy"
    3 -> "Moderate"
    4 -> "Somewhat hard"
    5 -> "Hard"
    6 -> "Hard to very hard"
    7 -> "Very hard"
    8, 9 -> "Very, very hard"
    else -> "Maximal"
}

/** One sentence on what changed and why; [firstDate] is the day of the first changed session. */
fun LevelChange.describe(firstDate: LocalDate?): String {
    val why = when (reason) {
        AdaptReason.StruggledOnce -> "the last one was too hard"
        AdaptReason.StruggledTwice -> "the last two were too hard"
        AdaptReason.TooEasyTwice -> "the last two were easy"
        AdaptReason.BackOnPlan -> "back toward the plan, the eased one went well"
    }
    // The return toward the plan changes only eased sessions, so the first one changed need not be the next.
    val which = if (reason == AdaptReason.BackOnPlan) "${type.title} session" else "Next ${type.title} session"
    return if (before.name != after.name) {
        "$which${firstDate?.let { ", ${it.dayLabel()}" } ?: ""}: ${before.name} → ${after.name} – $why."
    } else if (reason == AdaptReason.BackOnPlan) {
        "${type.title} sessions moved $why."
    } else {
        "${type.title} sessions ${if (delta < 0) "eased" else "raised"} by ${plural(abs(delta), "step")} – $why."
    }
}

@Composable
fun PostRideCard(ui: PostRideUi, onRpe: (Int) -> Unit, onUndo: () -> Unit) {
    val changed = ui.applied != null && !ui.undone
    Card(
        Modifier.fillMaxWidth(),
        colors = if (changed) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("How hard was the whole session?", style = MaterialTheme.typography.titleMedium)
            listOf(1..5, 6..10).forEach { values ->
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    values.forEachIndexed { i, value ->
                        SegmentedButton(
                            selected = ui.rpe == value,
                            onClick = { onRpe(value) },
                            shape = SegmentedButtonDefaults.itemShape(i, values.count()),
                            icon = {},
                            colors = answerSegmentColors(),
                        ) { Text("$value") }
                    }
                }
            }
            Text(
                ui.rpe?.let { "$it · ${rpeLabel(it)}" } ?: "1 = very easy · 5 = hard · 7 = very hard · 10 = maximal",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (ui.rpe != null) FontWeight.SemiBold else null,
            )
            val applied = ui.applied
            when {
                applied != null && !ui.undone -> {
                    Text("Plan adjusted", style = MaterialTheme.typography.labelLarge)
                    applied.changes.forEach { change ->
                        val next = applied.before.session(change.sessionIds.first())?.let(applied.before::dateOf)
                        Text(change.describe(next), style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = onUndo) { Text("Undo") }
                }
                ui.undone -> Text("Change undone – the plan stays as it was.", style = MaterialTheme.typography.bodySmall)
                ui.adapted -> Text("Your next sessions stay as planned.", style = MaterialTheme.typography.bodySmall)
                ui.planRide -> Text("Used to adjust your next sessions of this type.", style = MaterialTheme.typography.bodySmall)
                else -> Text("Saved with the ride.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
