package app.blockwork.ui.plan

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.blockwork.domain.Workout
import app.blockwork.domain.plan.TodayAdvice
import app.blockwork.domain.training.CheckIn
import app.blockwork.domain.training.Readiness
import app.blockwork.domain.training.ReadinessLevel
import app.blockwork.ui.common.ConnectedGreen
import app.blockwork.ui.common.ConnectingAmber
import app.blockwork.ui.common.answerSegmentColors
import java.time.LocalDate

private data class Question(val title: String, val low: String, val high: String)

private val questions = listOf(
    Question("Sleep", "very poor", "very good"),
    Question("Legs", "heavy, sore", "fresh"),
    Question("Stress", "very high", "relaxed"),
    Question("Motivation", "none", "can't wait"),
)

/** The pre-ride check-in: four questions, 1 (worst) to 5 (best). */
@Composable
fun CheckInCard(initial: CheckIn?, onSubmit: (CheckIn) -> Unit, onCancel: (() -> Unit)?) {
    val answers = remember(initial) { mutableStateListOf(*(initial?.answers ?: List(questions.size) { 0 }).toTypedArray()) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("How do you feel today?", style = MaterialTheme.typography.titleMedium)
            Text(
                "Today's session is adjusted to your answers. They stay on this phone.",
                style = MaterialTheme.typography.bodySmall,
            )
            questions.forEachIndexed { q, question ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(question.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        Text(
                            "1 = ${question.low} · 5 = ${question.high}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        CheckIn.SCALE.forEachIndexed { i, value ->
                            SegmentedButton(
                                selected = answers[q] == value,
                                onClick = { answers[q] = value },
                                shape = SegmentedButtonDefaults.itemShape(i, CheckIn.SCALE.count()),
                                icon = {},
                            colors = answerSegmentColors(),
                            ) { Text("$value") }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { onSubmit(CheckIn(answers[0], answers[1], answers[2], answers[3])) },
                    enabled = answers.all { it in CheckIn.SCALE },
                ) { Text("Check in") }
                if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

fun ReadinessLevel.title(): String = when (this) {
    ReadinessLevel.Green -> "Ready to go"
    ReadinessLevel.Amber -> "Take it a bit easier"
    ReadinessLevel.Red -> "Take it easy today"
}

@Composable
fun ReadinessLevel.color(): Color = when (this) {
    ReadinessLevel.Green -> ConnectedGreen
    ReadinessLevel.Amber -> ConnectingAmber
    ReadinessLevel.Red -> MaterialTheme.colorScheme.error
}

/** Dot, level and reasons, e.g. "● Take it a bit easier · Poor sleep". */
@Composable
fun ReadinessLine(readiness: Readiness, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).background(readiness.level.color(), CircleShape))
        Text(
            (listOf(readiness.level.title()) + readiness.reasons.map { it.title }).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Today's advice with its start buttons. [onStart] gets the workout and whether the ride counts for
 * the planned session; [onMove] applies a [TodayAdvice.Moved].
 */
@Composable
fun AdviceCard(
    advice: TodayAdvice,
    onStart: (Workout, linked: Boolean) -> Unit,
    onMove: (TodayAdvice.Moved) -> Unit,
    onChangeCheckIn: () -> Unit,
) {
    val planned = advice.session.workout
    val spinMinutes = advice.workout.durationSec / 60
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ReadinessLine(advice.readiness, Modifier.weight(1f))
                TextButton(onClick = onChangeCheckIn) { Text("Change") }
            }
            Text(
                when (advice) {
                    is TodayAdvice.AsPlanned -> "Ride the session as planned."
                    is TodayAdvice.Reduced -> "Lighter version: ${advice.workout.name}, at the same intensity."
                    is TodayAdvice.RecoveryInstead -> "Ride an easy $spinMinutes-min recovery spin instead, or rest."
                    is TodayAdvice.Moved -> "Move ${planned.name} to ${advice.to.dayLabel()} and rest today, " +
                        "or ride an easy $spinMinutes-min spin."
                    is TodayAdvice.LeftOut -> "No free day left this week for ${planned.name}. Leave it out rather " +
                        "than squeeze it in: rest today, or ride an easy $spinMinutes-min spin."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            when (advice) {
                is TodayAdvice.Moved -> Button(onClick = { onMove(advice) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Move to ${advice.to.dayLabel()}")
                }
                else -> Button(onClick = { onStart(advice.workout, advice.countsForSession) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PlayArrow, null)
                    Text(
                        when (advice) {
                            is TodayAdvice.AsPlanned -> " Start"
                            is TodayAdvice.Reduced -> " Start ${advice.workout.name}"
                            is TodayAdvice.RecoveryInstead -> " Start recovery spin"
                            else -> " Start easy spin"
                        },
                    )
                }
            }
            if (advice !is TodayAdvice.AsPlanned) {
                OutlinedButton(onClick = { onStart(planned, true) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Ride ${planned.name} as planned")
                }
            }
        }
    }
}

/** After a [TodayAdvice.Moved] was applied: the session is on [to]; offer the easy spin for today. */
@Composable
fun MovedTodayCard(to: LocalDate, spin: Workout, onStart: (Workout) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Moved to ${to.dayLabel()}. Rest today, or ride an easy ${spin.durationSec / 60}-min spin.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = { onStart(spin) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.PlayArrow, null)
                Text(" Start easy spin")
            }
        }
    }
}
