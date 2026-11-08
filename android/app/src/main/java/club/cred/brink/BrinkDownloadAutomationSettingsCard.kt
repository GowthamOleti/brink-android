@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkDownloadAutomationSettingsCard(settings: BrinkDownloadAutomationSettings,
    update: ((BrinkDownloadAutomationSettings) -> BrinkDownloadAutomationSettings) -> Unit,
    playlists: List<Pair<String, String>> = emptyList()) {
    val feedback = LocalBrinkFeedback.current
    var choosingPlaylists by remember { mutableStateOf(false) }
    Text("Offline listening", style = MaterialTheme.typography.titleLarge)
    Card {
        ListItem(headlineContent = { Text("Automatic downloads") }, supportingContent = { Text("Allow background download rules") }, trailingContent = {
            Switch(settings.enabled, { value -> feedback(BrinkHaptic.Selection); update { it.copy(enabled = value) } })
        })
        ListItem(headlineContent = { Text("Download latest episode when following") },
            supportingContent = { Text("Save the newest episode when you follow a show") }, trailingContent = {
                Switch(settings.autoDownloadOnFollow, { value -> feedback(BrinkHaptic.Selection); update { it.copy(autoDownloadOnFollow = value) } })
            })
        ListItem(headlineContent = { Text("Only while charging") }, supportingContent = { Text("Applies to automatic downloads") }, trailingContent = {
            Switch(settings.onlyWhenCharging, { value -> feedback(BrinkHaptic.Selection); update { it.copy(onlyWhenCharging = value) } })
        })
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
        androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(5) { index ->
                val limit = listOf(1, 2, 3, 5, 10)[index]
                BrinkSelectionChip(selected = settings.perShowLimit == limit,
                    onClick = { feedback(BrinkHaptic.Selection); update { it.copy(perShowLimit = limit) } }, label = { Text("$limit episodes") })
            }
        }
    }
    if (playlists.isNotEmpty()) TextButton(onClick = { feedback(BrinkHaptic.Press); choosingPlaylists = true }) {
        Text("Download playlists automatically · ${playlists.count { it.first in settings.playlistIds }} selected")
    }
    if (choosingPlaylists) BrinkBottomSheet("Automatic playlist downloads", { choosingPlaylists = false }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(playlists, key = { it.first }) { (id, name) ->
                ListItem(headlineContent = { Text(name) }, trailingContent = {
                    Switch(id in settings.playlistIds, { value -> feedback(BrinkHaptic.Selection); update {
                        it.copy(playlistIds = if (value) it.playlistIds + id else it.playlistIds - id)
                    } })
                })
            }
        }
    }
    Text("Automatic work waits for adequate battery and storage. Android may delay it. Streaming cache is temporary; use Download for a saved offline copy.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
