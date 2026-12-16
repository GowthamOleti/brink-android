@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.annotation.StringRes
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

internal object BrinkUpNextToolbarPresentation {
    /** Moving and removing change the playing queue, which only the connected player can do. */
    val needsPlayer = setOf(BrinkUpNextToolbarAction.MoveToTop, BrinkUpNextToolbarAction.MoveToBottom, BrinkUpNextToolbarAction.Remove)

    @StringRes fun label(action: BrinkUpNextToolbarAction): Int = when (action) {
        BrinkUpNextToolbarAction.MoveToTop -> R.string.brink_label_move_to_top
        BrinkUpNextToolbarAction.MoveToBottom -> R.string.brink_label_move_to_bottom
        BrinkUpNextToolbarAction.Download -> R.string.brink_ui_download_d6eafe
        BrinkUpNextToolbarAction.MarkPlayed -> R.string.brink_ui_mark_played_ec3643
        BrinkUpNextToolbarAction.Archive -> R.string.brink_ui_archive_534112
        BrinkUpNextToolbarAction.AddToPlaylist -> R.string.brink_ui_add_to_playlist_5d0200
        BrinkUpNextToolbarAction.Like -> R.string.brink_p15_un_like
        BrinkUpNextToolbarAction.Remove -> R.string.brink_ui_remove_from_up_next_357fcf
    }

    fun icon(action: BrinkUpNextToolbarAction): ImageVector = when (action) {
        BrinkUpNextToolbarAction.MoveToTop -> BrinkSymbols.VerticalAlignTop
        BrinkUpNextToolbarAction.MoveToBottom -> BrinkSymbols.VerticalAlignBottom
        BrinkUpNextToolbarAction.Download -> BrinkSymbols.Download
        BrinkUpNextToolbarAction.MarkPlayed -> BrinkSymbols.DoneAll
        BrinkUpNextToolbarAction.Archive -> BrinkSymbols.Archive
        BrinkUpNextToolbarAction.AddToPlaylist -> BrinkSymbols.PlaylistAdd
        BrinkUpNextToolbarAction.Like -> BrinkSymbols.FavoriteBorder
        BrinkUpNextToolbarAction.Remove -> BrinkSymbols.RemoveCircleOutline
    }
}

/** iPhone Settings › Up Next › Selection Toolbar, as a sheet: the bar, More's order, and Restore defaults. */
@Composable
internal fun BrinkUpNextToolbarSheet(state: BrinkState, model: BrinkViewModel, enabled: Boolean, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val layout = state.playbackSettings.upNextToolbar
    fun update(change: (BrinkUpNextToolbarLayout) -> BrinkUpNextToolbarLayout) {
        feedback(BrinkHaptic.Selection)
        model.updatePlaybackSettings { it.copy(upNextToolbar = change(it.upNextToolbar)) }
    }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_un_toolbar), onDismiss, headerIcon = BrinkSymbols.Tune) { _ ->
        item(key = "shown") { BrinkSettingsSection(stringResource(R.string.brink_p15_un_toolbar_shown),
            stringResource(R.string.brink_p15_un_toolbar_shown_help)) {
            if (layout.shown.isEmpty()) ListItem(content = { Text(stringResource(R.string.brink_p15_un_toolbar_only_more)) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            layout.shown.forEachIndexed { index, action ->
                val label = stringResource(BrinkUpNextToolbarPresentation.label(action))
                BrinkUpNextToolbarRow(action, label) {
                    BrinkSheetOrderButtons(label, index, layout.shown.lastIndex, enabled,
                        extra = BrinkIconAction(BrinkSymbols.RemoveCircleOutline, stringResource(R.string.brink_p15_un_move_to_more, label),
                            enabled) { update { it.moveToMore(action) } }) { offset ->
                        update { it.moveShown(action, offset) }
                    }
                }
            }
        } }
        item(key = "more") { BrinkSettingsSection(stringResource(R.string.brink_p15_un_in_more), stringResource(R.string.brink_p15_un_in_more_help)) {
            layout.more.forEachIndexed { index, action ->
                val label = stringResource(BrinkUpNextToolbarPresentation.label(action))
                BrinkUpNextToolbarRow(action, label) {
                    BrinkSheetOrderButtons(label, index, layout.more.lastIndex, enabled,
                        extra = BrinkIconAction(BrinkSymbols.Add, stringResource(R.string.brink_p15_un_add_to_toolbar, label),
                            enabled && layout.canAdd) { update { it.moveToBar(action) } }) { offset ->
                        update { it.moveMore(action, offset) }
                    }
                }
            }
        } }
        item(key = "restore") { BrinkSettingsSection(stringResource(R.string.brink_p15_un_restore_defaults)) {
            BrinkSettingsAction(stringResource(R.string.brink_p15_un_restore_defaults), "", BrinkSymbols.RestartAlt,
                enabled && layout != BrinkUpNextToolbarLayout.Standard) { update { BrinkUpNextToolbarLayout.Standard } }
        } }
    }
}

@Composable
private fun BrinkUpNextToolbarRow(action: BrinkUpNextToolbarAction, label: String, buttons: @Composable () -> Unit) {
    ListItem(content = { Text(label) },
        leadingContent = { Icon(BrinkUpNextToolbarPresentation.icon(action), null) },
        supportingContent = buttons,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** Settings › Up Next additions: Keep played episodes and the Selection toolbar row. */
@Composable
internal fun BrinkUpNextExtraSettings(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    var toolbar by remember { mutableStateOf(false) }
    val keep = state.playbackSettings.keepPlayedInUpNext
    BrinkSettingsSwitch(stringResource(R.string.brink_p15_un_keep_played),
        stringResource(if (keep) R.string.brink_p15_un_keep_played_on else R.string.brink_p15_un_keep_played_off),
        keep, enabled) { model.setKeepPlayedInUpNext(it) }
    val layout = state.playbackSettings.upNextToolbar
    BrinkSettingsAction(stringResource(R.string.brink_p15_un_toolbar),
        if (layout.shown.isEmpty()) stringResource(R.string.brink_p15_un_toolbar_only_more_short)
        else layout.shown.map { stringResource(BrinkUpNextToolbarPresentation.label(it)) }.joinToString(", "),
        BrinkSymbols.Checklist, enabled) { toolbar = true }
    if (toolbar) BrinkUpNextToolbarSheet(state, model, enabled) { toolbar = false }
}

/** iPhone Speed, Skip & Audio › Every Podcast: Apply to all podcasts and Reset playback settings. */
@Composable
internal fun BrinkEveryPodcastSettings(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val feedback = LocalBrinkFeedback.current
    var apply by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val differing = remember(state.showPreferences) { BrinkPlaybackOverrides.count(state.showPreferences) }
    BrinkSettingsSection(stringResource(R.string.brink_p15_un_every_podcast),
        if (differing == 0) stringResource(R.string.brink_p15_un_apply_none)
        else pluralStringResource(R.plurals.brink_p15_un_apply_footer, differing, differing)) {
        BrinkSettingsAction(stringResource(R.string.brink_p15_un_apply_all),
            if (differing == 0) "" else pluralStringResource(R.plurals.brink_p15_un_podcasts, differing, differing),
            BrinkSymbols.DoneAll, enabled && differing > 0) { apply = true }
        BrinkSettingsAction(stringResource(R.string.brink_p15_un_reset), "", BrinkSymbols.RestartAlt, enabled) { reset = true }
    }
    if (apply) BrinkAlertDialog(onDismissRequest = { apply = false },
        title = { Text(stringResource(R.string.brink_p15_un_apply_title)) },
        text = { Text(pluralStringResource(R.plurals.brink_p15_un_apply_body, differing, differing)) },
        confirmButton = { TextButton(onClick = { apply = false; feedback(BrinkHaptic.Confirm); model.applyPlaybackDefaultsToAllShows(reset = false) },
            shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_un_apply_confirm)) } },
        dismissButton = { TextButton(onClick = { apply = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (reset) BrinkAlertDialog(onDismissRequest = { reset = false },
        title = { Text(stringResource(R.string.brink_p15_un_reset_title)) },
        text = { Text(stringResource(R.string.brink_p15_un_reset_body)) },
        confirmButton = { TextButton(onClick = { reset = false; feedback(BrinkHaptic.Confirm); model.applyPlaybackDefaultsToAllShows(reset = true) },
            shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_un_reset)) } },
        dismissButton = { TextButton(onClick = { reset = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
