@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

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
    Text(stringResource(R.string.brink_ui_offline_listening_5f59e9), style = MaterialTheme.typography.titleLarge)
    Card {
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_automatic_downloads_349326)) }, supportingContent = { Text(stringResource(R.string.brink_ui_allow_background_download_rules_27ad66)) }, trailingContent = {
            Switch(settings.enabled, { value -> feedback(BrinkHaptic.Selection); update { it.copy(enabled = value) } })
        })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_download_latest_episode_when_following_d07cf2)) },
            supportingContent = { Text(stringResource(R.string.brink_ui_save_the_newest_episode_when_you_follow_a_show_51b8ef)) }, trailingContent = {
                Switch(settings.autoDownloadOnFollow, { value -> feedback(BrinkHaptic.Selection); update { it.copy(autoDownloadOnFollow = value) } })
            })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_only_while_charging_06587d)) }, supportingContent = { Text(stringResource(R.string.brink_ui_applies_to_automatic_downloads_0d13d8)) }, trailingContent = {
            Switch(settings.onlyWhenCharging, { value -> feedback(BrinkHaptic.Selection); update { it.copy(onlyWhenCharging = value) } })
        })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_download_up_next_automatically_dc62a6)) },
            supportingContent = { Text(stringResource(R.string.brink_ui_save_queued_episodes_for_offline_listening_a4bf1e)) },
            trailingContent = { Switch(settings.autoDownloadUpNext, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(autoDownloadUpNext = value) }
            }) })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_automatic_downloads_on_wi_fi_only_459215)) },
            supportingContent = { Text(stringResource(R.string.brink_ui_manual_downloads_use_the_mobile_data_setting_above_e1c00c)) },
            trailingContent = { Switch(settings.wifiOnly, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(wifiOnly = value) }
            }) })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_clean_up_played_automatic_downloads_f20b74)) },
            supportingContent = { Text(stringResource(R.string.brink_ui_after_24_hours_keeps_manual_downloads_likes_bookma_cb6928)) },
            trailingContent = { Switch(settings.cleanupPlayed, { value ->
                feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff)
                update { it.copy(cleanupPlayed = value) }
            }) })
        ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_automatic_download_limit_per_show_1c884b)) },
            supportingContent = { Text(stringResource(R.string.brink_ui_choose_shows_from_their_show_settings_existing_dow_988f96)) })
        androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(5) { index ->
                val limit = listOf(1, 2, 3, 5, 10)[index]
                BrinkSelectionChip(selected = settings.perShowLimit == limit,
                    onClick = { feedback(BrinkHaptic.Selection); update { it.copy(perShowLimit = limit) } }, label = { Text(stringResource(R.string.brink_label_episodes_2, limit)) })
            }
        }
    }
    if (playlists.isNotEmpty()) TextButton(onClick = { feedback(BrinkHaptic.Press); choosingPlaylists = true }) {
        Text(stringResource(R.string.brink_ui_download_playlists_automatically_1f4e1b) + " · " +
            stringResource(R.string.brink_label_selected, playlists.count { it.first in settings.playlistIds }))
    }
    if (choosingPlaylists) BrinkBottomSheet(stringResource(R.string.brink_ui_automatic_playlist_downloads_104f19), { choosingPlaylists = false }) {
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
    Text(stringResource(R.string.brink_ui_automatic_work_waits_for_adequate_battery_and_stor_8621b0),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
