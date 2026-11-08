@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkDownloadAutomationSettingsCard(settings: BrinkDownloadAutomationSettings,
    update: ((BrinkDownloadAutomationSettings) -> BrinkDownloadAutomationSettings) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Text("Offline listening", style = MaterialTheme.typography.titleLarge)
    Card {
        ListItem(headlineContent = { Text("Download Up Next automatically") },
            supportingContent = { Text("Save queued episodes for offline listening") },
            trailingContent = { Switch(settings.autoDownloadUpNext, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(autoDownloadUpNext = value) }
            }) })
        ListItem(headlineContent = { Text("Automatic downloads on Wi-Fi only") },
            supportingContent = { Text("Manual downloads use the mobile-data setting above") },
            trailingContent = { Switch(settings.wifiOnly, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(wifiOnly = value) }
            }) })
        ListItem(headlineContent = { Text("Clean up played automatic downloads") },
            supportingContent = { Text("After 24 hours. Keeps manual downloads, likes, bookmarks and episodes in Up Next.") },
            trailingContent = { Switch(settings.cleanupPlayed, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(cleanupPlayed = value) }
            }) })
        ListItem(headlineContent = { Text("Automatic download limit per show") },
            supportingContent = { Text("Choose shows from their show settings. Existing downloads are kept when this limit changes.") })
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 3, 5).forEach { limit ->
                BrinkSelectionChip(selected = settings.perShowLimit == limit,
                    onClick = { feedback(BrinkHaptic.Selection); update { it.copy(perShowLimit = limit) } }, label = { Text("$limit episodes") })
            }
        }
    }
    Text("Automatic work waits for adequate battery and storage. Android may delay it. Streaming cache is temporary; use Download for a saved offline copy.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
