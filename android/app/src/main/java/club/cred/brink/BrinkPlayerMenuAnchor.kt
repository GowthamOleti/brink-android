@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Native TooltipBox owns long-press arbitration, so holding Skip never also skips seconds. */
@Composable
internal fun BrinkPlayerMenuAnchor(state: BrinkState, model: BrinkViewModel, request: Boolean, onRequestConsumed: () -> Unit, content: @Composable (Modifier) -> Unit) {
    val tooltip = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    val enabled = state.loaded && state.connected && !state.restoring && !state.loadFailed && !state.bulkWorking && state.current != null
    var target by remember { mutableStateOf<BrinkPlayerMenuView?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(request) {
        if (request) {
            if (enabled) scope.launch { tooltip.show() }
            onRequestConsumed()
        }
    }
    LaunchedEffect(tooltip.isVisible, attempt) {
        target = null; failed = false
        if (tooltip.isVisible && enabled) {
            feedback(BrinkHaptic.Press)
            val episode = state.current ?: return@LaunchedEffect
            title = episode.title; loading = true
            try { target = model.openPlayerMenu(episode.id); failed = target == null } finally { loading = false }
        }
    }
    LaunchedEffect(enabled, state.current?.id, target?.id) {
        if (!enabled || target?.id?.let { it != state.current?.id } == true) tooltip.dismiss()
    }
    fun act(action: BrinkPlayerMenuAction) {
        val captured = target ?: return
        if (working) return
        working = true; feedback(BrinkHaptic.Confirm)
        scope.launch {
            // Same feedback as Mark as played in the player's sheet; this path was silent.
            try { if (model.executePlayerMenu(captured, action) && action == BrinkPlayerMenuAction.MarkPlayed) model.message("Marked as played") }
            finally { working = false; tooltip.dismiss() }
        }
    }
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above), state = tooltip,
        enableUserInput = enabled, focusable = true, hasAction = true,
        tooltip = {
            RichTooltip(title = { Text(stringResource(R.string.brink_ui_episode_actions_5fdaa4)) }, maxWidth = 340.dp,
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                        when {
                            loading || target == null && !failed -> BrinkInlineLoadingIndicator()
                            target == null -> {
                                Text(stringResource(R.string.brink_ui_playback_changed_try_opening_these_actions_again_edebf3))
                                TextButton(onClick = { attempt++ }, enabled = enabled) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                            }
                            else -> BrinkSettingsSection(stringResource(R.string.brink_ui_current_episode_5e9ebc)) {
                                BrinkSettingsAction(stringResource(R.string.brink_ui_mark_played_ec3643), if (target?.hasNext == true) "Finish this episode and continue the queue"
                                    else if (state.playbackSettings.autoPlayOnEmpty) "Finish this episode and continue with the next one"
                                    else "Finish playback and keep listening history", Icons.Default.CheckCircle,
                                    enabled && !working) { act(BrinkPlayerMenuAction.MarkPlayed) }
                                if (target?.hasNext == true) BrinkSettingsAction(stringResource(R.string.brink_ui_next_episode_a38c4e), stringResource(R.string.brink_ui_keep_this_episode_s_listening_position_d8fd5c), Icons.Default.SkipNext,
                                    enabled && !working) { act(BrinkPlayerMenuAction.NextEpisode) }
                            }
                        }
                    }
                })
        }) {
        content(Modifier.semantics {
            if (enabled) customActions = listOf(CustomAccessibilityAction("Episode actions") {
                scope.launch { tooltip.show() }; true
            })
        })
    }
}
