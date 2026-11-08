@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One native expressive group: a press expands its button and compresses its neighbours. */
@Composable
internal fun BrinkPlayerControls(state: BrinkState, model: BrinkViewModel, compact: Boolean = false) {
    val feedback = LocalBrinkFeedback.current
    val interactions = remember { List(5) { MutableInteractionSource() } }
    var speedMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    val labels = listOf("Playback speed ${state.speed} times", "Back ${state.skipBackSeconds} seconds",
        if (state.playing) "Pause" else "Play", "Forward ${state.skipForwardSeconds} seconds",
        if (state.sleepUntil != null) "Sleep timer active" else "Sleep timer")
    val actions: List<() -> Unit> = listOf(
        { feedback(BrinkHaptic.Press); speedMenu = true },
        { feedback(BrinkHaptic.Press); model.skip(-state.skipBackSeconds) },
        { feedback(BrinkHaptic.Press); model.togglePlayback() },
        { feedback(BrinkHaptic.Press); model.skip(state.skipForwardSeconds) },
        { feedback(BrinkHaptic.Press); sleepMenu = true })
    ButtonGroup(modifier = Modifier.fillMaxWidth().padding(top = if (compact) 8.dp else 16.dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            customItem(buttonGroupContent = {
                val interaction = interactions[index]
                Box(Modifier.weight(if (index == 2) 1.5f else 1f).animateWidth(interaction, 4.dp)) {
                    val buttonModifier = Modifier.fillMaxWidth().height(if (index == 2) { if (compact) 64.dp else 80.dp } else { if (compact) 48.dp else 56.dp })
                        .semantics { contentDescription = labels[index] }
                    val enabled = index == 0 || index == 4 || state.connected
                    val content: @Composable () -> Unit = {
                        when (index) {
                            0 -> Text("${state.speed}×", style = MaterialTheme.typography.labelLarge)
                            1 -> if (state.skipBackSeconds == 30) Icon(Icons.Default.Replay30, null, Modifier.size(28.dp)) else Text("${state.skipBackSeconds}s")
                            2 -> if (state.buffering) CircularProgressIndicator(Modifier.size(28.dp), color = MaterialTheme.colorScheme.onPrimary)
                                else Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(40.dp))
                            3 -> if (state.skipForwardSeconds == 30) Icon(Icons.Default.Forward30, null, Modifier.size(28.dp)) else Text("${state.skipForwardSeconds}s")
                            4 -> Icon(if (state.sleepUntil != null) Icons.Default.Bedtime else Icons.Default.BedtimeOff, null, Modifier.size(24.dp))
                        }
                    }
                    if (index == 2) FilledIconButton(onClick = actions[index], enabled = enabled,
                        modifier = buttonModifier, interactionSource = interaction, shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), content = content)
                    else FilledTonalIconButton(onClick = actions[index], enabled = enabled,
                        modifier = buttonModifier, interactionSource = interaction, shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer), content = content)

                }
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(labels[index]) }, onClick = { menu.dismiss(); actions[index]() },
                    enabled = index == 0 || index == 4 || state.connected)
            })
        }
    }
    if (speedMenu) BrinkBottomSheet("Playback speed", onDismiss = { speedMenu = false }) { dismiss ->
        listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { speed ->
            ListItem(headlineContent = { Text("${speed}×") },
                trailingContent = { RadioButton(selected = speed == state.speed, onClick = null) },
                modifier = Modifier.fillMaxWidth().clickable {
                    feedback(BrinkHaptic.Selection); model.setSpeed(speed); dismiss()
                }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        }
    }
    if (sleepMenu) BrinkBottomSheet("Bedtime", onDismiss = { sleepMenu = false }) { dismiss ->
        listOf(15, 30, 45, 60).forEach { minutes ->
            ListItem(headlineContent = { Text("$minutes minutes") }, leadingContent = { Icon(Icons.Default.Bedtime, null) },
                modifier = Modifier.fillMaxWidth().clickable {
                    feedback(BrinkHaptic.Confirm); model.sleep(minutes); dismiss()
                }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        }
        TextButton(onClick = { feedback(BrinkHaptic.ToggleOff); model.sleep(null); dismiss() }) { Text("Turn off timer") }
    }

}
