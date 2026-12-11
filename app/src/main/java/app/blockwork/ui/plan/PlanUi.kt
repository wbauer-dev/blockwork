package app.blockwork.ui.plan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.blockwork.domain.plan.PlannedSession
import app.blockwork.domain.plan.SessionStatus
import app.blockwork.domain.plan.WorkoutTemplates
import app.blockwork.domain.plan.WeekKind
import app.blockwork.ui.common.ConnectedGreen
import app.blockwork.ui.common.ConnectingAmber
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM")
private val shortFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)

fun LocalDate.dayLabel(): String = format(dayFormat)
fun LocalDate.shortLabel(): String = format(shortFormat)

@Composable
fun StatusIcon(status: SessionStatus) {
    when (status) {
        SessionStatus.Done -> Icon(Icons.Default.CheckCircle, "Done", tint = ConnectedGreen)
        SessionStatus.Partial -> Icon(Icons.Default.Timelapse, "Partly done", tint = ConnectingAmber)
        SessionStatus.Missed -> Icon(Icons.Default.Remove, "Missed", tint = MaterialTheme.colorScheme.outline)
        SessionStatus.Today -> Icon(Icons.Default.Today, "Today", tint = MaterialTheme.colorScheme.primary)
        SessionStatus.Upcoming -> Icon(Icons.Default.RadioButtonUnchecked, "Upcoming", tint = MaterialTheme.colorScheme.outline)
    }
}

/** Planned load per week (bars), recovery weeks lighter, current week highlighted. */
@Composable
fun WeeklyLoadChart(load: List<Int>, kinds: List<WeekKind>, currentWeek: Int?, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val light = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val marker = MaterialTheme.colorScheme.onSurface
    Canvas(modifier) {
        if (load.isEmpty()) return@Canvas
        val max = (load.max().coerceAtLeast(1)) * 1.1f
        val slot = size.width / load.size
        val barWidth = slot * 0.7f
        load.forEachIndexed { i, v ->
            val h = v / max * (size.height - 6f)
            val x = i * slot + (slot - barWidth) / 2
            val color: Color = if (kinds.getOrNull(i) == WeekKind.Recovery) light else primary
            drawRoundRect(color, Offset(x, size.height - h), Size(barWidth, h), CornerRadius(4f, 4f))
            if (i == currentWeek) {
                drawRect(marker, Offset(x, size.height - 3f), Size(barWidth, 3f))
            }
        }
    }
}

/** "eased" / "raised" when the plan adapted this session to recent rides, else null. */
fun PlannedSession.adjustmentLabel(): String? = when {
    adjustment < 0 -> "eased"
    adjustment > 0 -> "raised"
    else -> null
}

/** Name of the workout the plan was made with, for an adapted session; null if not adapted. */
fun PlannedSession.originalWorkoutName(): String? {
    val base = baseLevel?.takeIf { adjustment != 0 } ?: return null
    return WorkoutTemplates.create(type, base, workout.durationSec / 60, id, "").name
}

/** "↘ Eased to your recent rides – planned as Threshold 3×8"; nothing for sessions the plan did not adapt. */
@Composable
fun AdjustmentNote(session: PlannedSession, style: TextStyle = MaterialTheme.typography.labelLarge) {
    val original = session.originalWorkoutName() ?: return
    val color = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(
            if (session.adjustment < 0) Icons.AutoMirrored.Filled.TrendingDown else Icons.AutoMirrored.Filled.TrendingUp,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
        Text(
            "${session.adjustmentLabel()?.replaceFirstChar { it.uppercase() }} to your recent rides – planned as $original",
            style = style,
            color = color,
        )
    }
}
