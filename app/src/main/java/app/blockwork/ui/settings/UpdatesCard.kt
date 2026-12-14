package app.blockwork.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.blockwork.BuildConfig
import app.blockwork.data.update.UpdateCheckState
import app.blockwork.update.AvailableUpdate
import app.blockwork.update.CheckOutcome
import app.blockwork.update.UpdateChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class UpdatesViewModel @Inject constructor(private val checker: UpdateChecker) : ViewModel() {
    /** null while loading, so the switch does not flash. */
    val state: StateFlow<UpdateCheckState?> = checker.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val available: StateFlow<AvailableUpdate?> = checker.available
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val checking = checker.checking

    fun setEnabled(enabled: Boolean, notify: (String) -> Unit) {
        viewModelScope.launch {
            checker.setEnabled(enabled)
            if (enabled) report(checker.check(), notify)
        }
    }

    fun checkNow(notify: (String) -> Unit) {
        viewModelScope.launch { report(checker.check(), notify) }
    }

    private fun report(outcome: CheckOutcome, notify: (String) -> Unit) = notify(
        when (outcome) {
            is CheckOutcome.UpdateAvailable -> "Blockwork ${outcome.version} is available"
            CheckOutcome.UpToDate -> "You have the latest version"
            is CheckOutcome.Failed -> "Update check failed: ${outcome.message}"
        },
    )
}

@Composable
fun UpdatesCard(notify: (String) -> Unit, viewModel: UpdatesViewModel = hiltViewModel()) {
    val loaded by viewModel.state.collectAsStateWithLifecycle()
    val available by viewModel.available.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("App updates", style = MaterialTheme.typography.titleMedium)
            val s = loaded ?: return@Column
            SwitchRow(
                "Check for updates",
                "Once a day, Blockwork asks GitHub whether there's a newer release. GitHub sees your " +
                    "IP address. Nothing else is sent, and your rides never leave the phone this way.",
                s.enabled,
            ) { viewModel.setEnabled(it, notify) }
            if (!s.enabled) return@Column

            val update = available
            if (update != null) {
                Text("Blockwork ${update.version} is available (you have ${BuildConfig.VERSION_NAME}).", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "On the release page, download the APK, open it and tap Update. Your rides and settings stay.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (s.lastCheckedAt != null) {
                Text("You have the latest version (${BuildConfig.VERSION_NAME}).", style = MaterialTheme.typography.bodyMedium)
            }
            s.lastCheckedAt?.let { Text("Last checked ${formatChecked(it)}", style = MaterialTheme.typography.bodySmall) }
            s.lastError?.let {
                Text("Last check failed: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (BuildConfig.DEBUG) {
                Text(
                    "Development build: checks only when you tap Check now. A release installs as a separate app.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (update != null) Button(onClick = { uri.openUri(update.url) }) { Text("Open release page") }
                OutlinedButton(onClick = { viewModel.checkNow(notify) }, enabled = !checking) {
                    Text(if (checking) "Checking…" else "Check now")
                }
            }
        }
    }
}

private val checkedFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatChecked(epochMs: Long): String =
    checkedFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
