package app.blockwork.ui.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.blockwork.domain.plan.PlanChange
import app.blockwork.domain.plan.PlanUpdate
import app.blockwork.domain.plan.PlanUpdater
import app.blockwork.ui.common.plural
import app.blockwork.ui.training.describe

/** What the rides since the plan started mean for the plan, to apply or leave. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanUpdateSheet(update: PlanUpdate, onApply: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Update plan", style = MaterialTheme.typography.titleLarge)
            Text(update.summary(), style = MaterialTheme.typography.bodyMedium)
            update.changes.forEach { change ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(change.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(change.describe(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
            update.leftOutNote()?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (update.changes.isEmpty()) {
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("OK") }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = onApply) { Text("Update plan") }
                }
            }
        }
    }
}

private fun PlanChange.icon(): ImageVector = when (this) {
    is PlanChange.Counted -> Icons.Default.CheckCircle
    is PlanChange.MadeUp, is PlanChange.Spaced -> Icons.Default.EditCalendar
    is PlanChange.Adapted -> if (change.delta < 0) Icons.AutoMirrored.Filled.TrendingDown else Icons.AutoMirrored.Filled.TrendingUp
    is PlanChange.Resumed -> Icons.AutoMirrored.Filled.TrendingDown
}

/** "Since the plan started: 2 sessions missed, 1 off-plan ride." and whether anything changes. */
internal fun PlanUpdate.summary(): String {
    val found = listOfNotNull(
        missed.size.takeIf { it > 0 }?.let { "${plural(it, "session")} missed" },
        offPlan.size.takeIf { it > 0 }?.let { plural(it, "off-plan ride") },
    )
    val analysis = if (found.isEmpty()) "You are on plan: no missed sessions, no off-plan rides." else "Since the plan started: ${found.joinToString(", ")}."
    return if (changes.isEmpty()) "$analysis Nothing to change." else analysis
}

internal fun PlanChange.describe(): String = when (this) {
    is PlanChange.Counted -> "${ride.name} (${ride.date.dayLabel()}) counts for ${session.workout.name}, planned for ${date.dayLabel()}."
    is PlanChange.MadeUp -> "Missed ${session.workout.name} (${from.dayLabel()}) moves to ${to.dayLabel()}."
    is PlanChange.Spaced -> {
        val other = swappedWith
        if (other == null) {
            "${session.workout.name} moves from ${from.dayLabel()} to ${to.dayLabel()}"
        } else {
            "${session.workout.name} (${from.dayLabel()}) and ${other.workout.name} (${to.dayLabel()}) swap days"
        } + " – to keep it apart from your off-plan hard ride."
    }
    is PlanChange.Adapted -> change.describe(firstDate)
    is PlanChange.Resumed -> {
        val why = when {
            missed == 0 -> "it builds on the sessions you missed"
            afterBreak -> "you missed ${plural(missed, "session")} and did not ride for ${PlanUpdater.BREAK_DAYS} days or more"
            else -> "you missed ${plural(missed, "session")}"
        }
        // Short sessions can look the same at neighbouring levels.
        val what = if (before.name == after.name) {
            "${type.title} continues ${plural(steps, "step")} lower"
        } else {
            "${type.title} continues with ${after.name} instead of ${before.name}"
        }
        "$what on ${firstDate.dayLabel()} – $why." + if (sessionIds.size > 1) " Later ones follow from there." else ""
    }
}

/** Names what stays missed (up to three sessions); null when nothing does. */
internal fun PlanUpdate.leftOutNote(): String? {
    if (leftOut.isEmpty()) return null
    val what = if (leftOut.size <= 3) {
        leftOut.joinToString(", ") { "${it.workout.name} (${plan.dateOf(it).dayLabel()})" }
    } else {
        "${leftOut.size} missed sessions"
    }
    return "Left out: $what. Missed work is not stacked onto later days."
}
