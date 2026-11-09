package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Native horizontal drag arbitration; transient gesture state is never restored as an action. */
@Composable
internal fun BrinkEpisodeSwipe(enabled: Boolean, episodeId: String, epoch: Long, queueLabel: String?, archiveLabel: String?,
    onQueue: () -> Unit, onArchive: () -> Unit, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    key(episodeId, epoch) {
        val feedback = LocalBrinkFeedback.current
        val currentQueue by rememberUpdatedState(onQueue)
        val currentArchive by rememberUpdatedState(onArchive)
        val latestQueueLabel by rememberUpdatedState(queueLabel)
        val latestArchiveLabel by rememberUpdatedState(archiveLabel)
        // Intentionally remember, not rememberSaveable: a completed old gesture must not execute
        // again after process restoration/rotation or on another library generation.
        val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { distance -> distance * .4f } }
        val scope = rememberCoroutineScope()
        var handling by remember { mutableStateOf(false) }
        SwipeToDismissBox(state = swipe, enableDismissFromStartToEnd = queueLabel != null,
            enableDismissFromEndToStart = archiveLabel != null,
            modifier = Modifier.semantics {
                customActions = buildList {
                    queueLabel?.let { label -> add(CustomAccessibilityAction(label) { feedback(BrinkHaptic.Confirm); currentQueue(); true }) }
                    archiveLabel?.let { label -> add(CustomAccessibilityAction(label) { feedback(BrinkHaptic.Confirm); currentArchive(); true }) }
                }
            },
            onDismiss = { direction ->
                if (direction != SwipeToDismissBoxValue.Settled && !handling) {
                    handling = true
                    scope.launch {
                        try {
                            if (!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()) {
                                if (direction == SwipeToDismissBoxValue.StartToEnd && latestQueueLabel != null) {
                                    feedback(BrinkHaptic.Confirm); currentQueue()
                                } else if (direction == SwipeToDismissBoxValue.EndToStart && latestArchiveLabel != null) {
                                    feedback(BrinkHaptic.Confirm); currentArchive()
                                }
                            }
                        } finally {
                            // Native settling motion; the latch prevents recompositions from
                            // committing again while settledValue still points offscreen.
                            try { swipe.reset() } finally { handling = false }
                        }
                    }
                }
            },
            backgroundContent = {
                val leading = swipe.dismissDirection != SwipeToDismissBoxValue.EndToStart
                val label = if (leading) queueLabel else archiveLabel
                val background = if (leading) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                val ink = if (leading) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                Box(Modifier.fillMaxSize().background(background).padding(horizontal = 24.dp),
                    contentAlignment = if (leading) Alignment.CenterStart else Alignment.CenterEnd) {
                    if (label != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(if (leading) Icons.AutoMirrored.Filled.QueueMusic else if (archiveLabel == "Unarchive") Icons.Default.Unarchive else Icons.Default.Archive, null, tint = ink)
                        Text(label, style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }) {
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) { content() }
        }
    }
}
