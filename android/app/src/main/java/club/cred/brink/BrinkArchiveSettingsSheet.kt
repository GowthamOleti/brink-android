package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

internal fun brinkPlayedRetentionLabel(value: BrinkArchivePlayed): String = when (value) {
    BrinkArchivePlayed.Never -> "Never"
    BrinkArchivePlayed.AfterPlaying -> "After playing"
    BrinkArchivePlayed.Hours24 -> "After 24 hours"
    BrinkArchivePlayed.Days2 -> "After 2 days"
    BrinkArchivePlayed.Week1 -> "After 1 week"
}
internal fun brinkInactiveRetentionLabel(value: BrinkArchiveInactive): String = when (value) {
    BrinkArchiveInactive.Never -> "Never"
    BrinkArchiveInactive.Hours24 -> "After 24 hours"
    BrinkArchiveInactive.Days2 -> "After 2 days"
    BrinkArchiveInactive.Week1 -> "After 1 week"
    BrinkArchiveInactive.Weeks2 -> "After 2 weeks"
    BrinkArchiveInactive.Days30 -> "After 30 days"
    BrinkArchiveInactive.Days90 -> "After 90 days"
}

@Composable
internal fun <T> BrinkRetentionChoice(title: String, value: T, choices: List<T>, label: (T) -> String, changed: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box(Modifier.fillMaxWidth()) {
        TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("$title · ${label(value)}") }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { choice -> DropdownMenuItem(text = { Text(label(choice)) }, onClick = {
                expanded = false; feedback(BrinkHaptic.Selection); changed(choice)
            }) }
        }
    }
}

@Composable
internal fun BrinkArchiveSettingsCard(state: BrinkState, model: BrinkViewModel) {
    var open by remember { mutableStateOf(false) }
    Text(stringResource(R.string.brink_ui_auto_archive_eca6b8), style = MaterialTheme.typography.titleLarge)
    Card {
        ListItem(content = { Text(stringResource(R.string.brink_ui_archive_and_retention_6dda01)) },
            supportingContent = { Text(stringResource(R.string.brink_label_played_inactive, brinkPlayedRetentionLabel(state.retentionSettings.played), brinkInactiveRetentionLabel(state.retentionSettings.inactive))) },
            onClick = { open = true })
    }
    if (open) BrinkArchiveSettingsSheet(state.retentionSettings, { next -> model.updateRetentionSettings { next }; open = false }, { open = false })
}

@Composable
internal fun BrinkArchiveSettingsSheet(settings: BrinkRetentionSettings, onApply: (BrinkRetentionSettings) -> Unit, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(settings) }
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_auto_archive_eca6b8), onDismiss) { dismiss ->
        item { Text(stringResource(R.string.brink_ui_archived_episodes_are_hidden_from_your_feed_offlin_885886)) }
        item { BrinkRetentionChoice("Played episodes", draft.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel) { draft = draft.copy(played = it) } }
        item { BrinkRetentionChoice("Inactive episodes", draft.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel) { draft = draft.copy(inactive = it) } }
        item { ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_include_liked_episodes_b4c1bc)) }, trailingContent = {
            Switch(draft.includeLiked, { draft = draft.copy(includeLiked = it); feedback(BrinkHaptic.Selection) })
        }) }
        item { Text(stringResource(R.string.brink_ui_automatic_rules_keep_the_current_episode_up_next_a_87f47b), style = MaterialTheme.typography.bodySmall) }
        item { Button(onClick = { feedback(BrinkHaptic.Confirm); onApply(draft); dismiss() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.brink_ui_apply_31e392)) } }
    }
}
