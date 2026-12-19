@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun BrinkDevicesSheet(close: () -> Unit) {
    val devices by BrinkDevices.state.collectAsStateWithLifecycle()
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkPlaybackModalSheet("Devices", close, headerIcon = BrinkSymbols.Headphones, itemSpacing = BrinkSpacing.space200) {
            if (android.os.Build.VERSION.SDK_INT >= 37) item { BrinkOutputSettings(enabled = true, showSwitcher = true) }
            if (devices.message.isNotEmpty()) item { Text(devices.message) }
            if (devices.peers.size < 2) item {
                Text("Open Brink on another device signed in to the same account.", style = MaterialTheme.typography.bodyMedium)
            }
            items(devices.peers, key = { it.id }) { peer ->
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Text(if (devices.self == peer.id) "This device · ${peer.name}" else peer.name,
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (peer.title.isNotBlank()) Text(peer.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                    DeviceTime(peer)
                    val actions = devices.actions(peer)
                    val transport = actions.filter { !peer.sleeping && (it.to.isEmpty() || it.to == peer.id) }
                    BrinkConnectedRow(transport.size) { index, segment ->
                        val action = transport[index]
                        FilledTonalButton({ BrinkDevices.control(action) }, modifier = segment.modifier,
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space50),
                            interactionSource = segment.source, shapes = segment.buttonShapes) { Text(action.label) }
                    }
                    actions.filter { it !in transport }.forEach { action ->
                        Button({ BrinkDevices.control(action) }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(action.label) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceTime(peer: BrinkPeer) {
    val now = peer.displayTime()
    Text(peer.status(now), style = MaterialTheme.typography.bodyMedium)
    if (peer.duration > 0 && peer.title.isNotEmpty()) LinearProgressIndicator(
        progress = { peer.positionAt(now).toFloat() / peer.duration }, modifier = Modifier.fillMaxWidth())
}
