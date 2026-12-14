package app.blockwork.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.blockwork.update.AvailableUpdate

/** "A new version is available" on the home screen, until the user taps Later (Settings still shows it). */
@Composable
fun UpdateBanner(update: AvailableUpdate, onLater: () -> Unit) {
    val uri = LocalUriHandler.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Blockwork ${update.version} is available", style = MaterialTheme.typography.titleMedium)
            Text(
                "Download the APK from the release page, open it and tap Update. Your rides and settings stay.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onLater) { Text("Later") }
                Button(onClick = { uri.openUri(update.url) }) { Text("Release page") }
            }
        }
    }
}
