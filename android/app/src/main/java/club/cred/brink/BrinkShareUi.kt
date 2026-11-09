package club.cred.brink

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Episode page share actions; the same sheet serves the player's Share shortcut. */
@Composable
internal fun BrinkEpisodeShareRow(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    var sheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    if (!(episode.link.startsWith("https://") || episode.audio.startsWith("https://") || episode.feedUrl.startsWith("https://"))) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.shareEpisode(episode, null) }, label = { Text("Share") },
            leadingIcon = { Icon(Icons.Default.Share, null, Modifier.size(18.dp)) }) }
        item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); sheet = true }, label = { Text("Card, QR or clip") },
            leadingIcon = { Icon(Icons.Default.IosShare, null, Modifier.size(18.dp)) }) }
    }
    if (sheet) BrinkShareSheet(episode, state, model) { sheet = false }
}

@Composable
internal fun BrinkShareSheet(episode: Episode, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val current = state.current?.id == episode.id
    // Read the live position once per page, not every tick: a ticking value would re-encode the QR code each second.
    val live = LocalBrinkPlaybackPosition.current
    var page by rememberSaveable(episode.id) { mutableStateOf("menu") }
    val position = remember(episode.id, page, current) { if (current) live.value else 0L }
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(when (page) { "card" -> "Share card"; "qr" -> "QR code"; "clip" -> "Create clip"; else -> "Share episode" }, onDismiss) { dismiss ->
        when (page) {
            "card" -> item {
                var caption by rememberSaveable(episode.id) { mutableStateOf("") }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(caption, { caption = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Caption (optional)") }, singleLine = true)
                    BrinkCardFormat.entries.forEach { format ->
                        BrinkSettingsAction(format.label, "${format.width} × ${format.height}", Icons.Default.Image, !state.sharing) {
                            feedback(BrinkHaptic.Confirm); model.shareCard(episode, format, caption.ifBlank { null }); dismiss()
                        }
                    }
                }
            }
            "qr" -> item {
                val link = remember(episode, position) { BrinkShareLinks.link(episode, position.takeIf { it > 0 })?.toString() ?: BrinkShareLinks.publisherLink(episode, position) }
                val bitmap by produceState<android.graphics.Bitmap?>(null, link) { value = withContext(Dispatchers.Default) { runCatching { BrinkQrCodes.bitmap(link) }.getOrNull() } }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    bitmap?.let { Image(it.asImageBitmap(), "QR code for ${episode.title}", Modifier.size(260.dp)) } ?: CircularProgressIndicator()
                    Text(if (link.startsWith("brink://")) "Scan with a phone that has Brink to open this episode${if (position > 0) " at ${BrinkShareLinks.clock(position)}" else ""}."
                        else "Scan to open the publisher's episode link.", style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = { model.shareQr(episode, position.takeIf { it > 0 }); dismiss() }, enabled = bitmap != null && !state.sharing,
                        shapes = ButtonDefaults.shapes()) { Text("Share QR code") }
                }
            }
            "clip" -> item { BrinkClipEditor(episode, state, model, dismiss) }
            else -> item { BrinkSettingsSection("Share") {
                BrinkSettingsAction("Episode link", "Publisher link and a Brink link", Icons.Default.Link, true) { model.shareEpisode(episode, null); dismiss() }
                if (current && position > 0) BrinkSettingsAction("Link at ${BrinkShareLinks.clock(position)}", "Opens at this moment in Brink", Icons.Default.Schedule, true) {
                    model.shareEpisode(episode, position); dismiss() }
                BrinkSettingsAction("Share card", "Square, story or landscape image", Icons.Default.Image, !state.sharing) { page = "card" }
                BrinkSettingsAction("QR code", "Let someone scan this episode", Icons.Default.QrCode2, true) { page = "qr" }
                if (episode.audio.startsWith("https://") || state.downloads[episode.id]?.localUri != null)
                    BrinkSettingsAction("Create clip", "Up to five minutes as audio, video, a card or a link", Icons.Default.ContentCut, !state.sharing) { page = "clip" }
            } }
        }
    }
}

@Composable
private fun BrinkClipEditor(episode: Episode, state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit) {
    val duration = if (state.current?.id == episode.id && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000
    val live = LocalBrinkPlaybackPosition.current
    val initial = remember(episode.id) { BrinkClipPolicy.initial(if (state.current?.id == episode.id) live.value else 0, duration) }
    var start by rememberSaveable(episode.id) { mutableLongStateOf(initial.first) }
    var end by rememberSaveable(episode.id) { mutableLongStateOf(initial.second) }
    fun set(newStart: Long, newEnd: Long) { BrinkClipPolicy.normalize(newStart, newEnd, duration).let { start = it.first; end = it.second } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${BrinkShareLinks.clock(start)} – ${BrinkShareLinks.clock(end)} · ${(end - start) / 1000} seconds", style = MaterialTheme.typography.titleMedium)
        @Composable fun Adjust(label: String, onChange: (Long) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            listOf(-10_000L, -1_000L, 1_000L, 10_000L).forEach { delta ->
                TextButton(onClick = { onChange(delta) }) { Text((if (delta > 0) "+" else "−") + "${kotlin.math.abs(delta) / 1000}s") }
            }
        }
        Adjust("Start") { set(start + it, end) }
        Adjust("End") { set(start, end + it) }
        if (state.current?.id == episode.id) TextButton(onClick = { val now = live.value; set(now, now + (end - start)) }) { Text("Start at current position") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { model.previewClip(episode, start, end) }, enabled = state.connected) { Icon(Icons.Default.PlayArrow, null); Text("Preview") }
            FilledTonalButton(onClick = { model.exportClip(episode, start, end); dismiss() }, enabled = !state.sharing, shapes = ButtonDefaults.shapes()) { Text("Share audio") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { model.exportVideoClip(episode, start, end); dismiss() }, enabled = !state.sharing) { Text("Share video") }
            TextButton(onClick = { model.shareEpisode(episode, start, end); dismiss() }) { Text("Share link") }
            TextButton(onClick = { model.shareCard(episode, BrinkCardFormat.Square, "${BrinkShareLinks.clock(start)} – ${BrinkShareLinks.clock(end)}", start, end); dismiss() },
                enabled = !state.sharing) { Text("Share card") }
        }
        Text("Audio and video clips are made on this phone and can take a moment for streamed episodes.", style = MaterialTheme.typography.bodySmall)
    }
}
