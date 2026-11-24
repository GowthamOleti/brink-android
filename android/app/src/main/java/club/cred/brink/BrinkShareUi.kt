package club.cred.brink

import androidx.compose.ui.res.stringResource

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Episode page share actions; the same sheet serves the player's Share shortcut. */
@Composable
internal fun BrinkEpisodeShareRow(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    var sheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    if (!(episode.link.startsWith("https://") || episode.audio.startsWith("https://") || episode.feedUrl.startsWith("https://"))) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.shareEpisode(episode, null) }, label = { Text(stringResource(R.string.brink_ui_share_29887a)) },
            leadingIcon = { Icon(Icons.Default.Share, null, Modifier.size(18.dp)) }) }
        item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); sheet = true }, label = { Text(stringResource(R.string.brink_ui_card_qr_or_clip_b12b4f)) },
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
            "card" -> item { BrinkShareCardEditor(BrinkCardContent(episode), state.sharing) { format, caption, style ->
                model.shareCard(episode, format, caption, style = style); dismiss()
            } }
            "qr" -> item {
                val link = remember(episode, position) { BrinkShareLinks.link(episode, position.takeIf { it > 0 })?.toString() ?: BrinkShareLinks.publisherLink(episode, position) }
                val bitmap by produceState<android.graphics.Bitmap?>(null, link) { value = withContext(Dispatchers.Default) { runCatching { BrinkQrCodes.bitmap(link) }.getOrNull() } }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    bitmap?.let { Image(it.asImageBitmap(), "QR code for ${episode.title}", Modifier.size(260.dp)) } ?: CircularProgressIndicator()
                    Text(if (link.startsWith("brink://")) "Scan with a phone that has Brink to open this episode${if (position > 0) " at ${BrinkShareLinks.clock(position)}" else ""}."
                        else "Scan to open the publisher's episode link.", style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = { model.shareQr(episode, position.takeIf { it > 0 }); dismiss() }, enabled = bitmap != null && !state.sharing,
                        shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_share_qr_code_6423eb)) }
                }
            }
            "clip" -> item { BrinkClipEditor(episode, state, model, dismiss) }
            else -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_share_29887a)) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_episode_link_e94fca), stringResource(R.string.brink_ui_publisher_link_and_a_brink_link_9893c8), Icons.Default.Link, true) { model.shareEpisode(episode, null); dismiss() }
                if (current && position > 0) BrinkSettingsAction("Link at ${BrinkShareLinks.clock(position)}", stringResource(R.string.brink_ui_opens_at_this_moment_in_brink_2b17ab), Icons.Default.Schedule, true) {
                    model.shareEpisode(episode, position); dismiss() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_share_card_61f132), stringResource(R.string.brink_ui_square_story_or_landscape_image_571258), Icons.Default.Image, !state.sharing) { page = "card" }
                BrinkSettingsAction(stringResource(R.string.brink_ui_qr_code_2c24d3), stringResource(R.string.brink_ui_let_someone_scan_this_episode_6ffb83), Icons.Default.QrCode2, true) { page = "qr" }
                if (episode.audio.startsWith("https://") || state.downloads[episode.id]?.localUri != null)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_create_clip_6cc23f), stringResource(R.string.brink_ui_up_to_five_minutes_as_audio_video_a_card_or_a_link_b7b0f2), Icons.Default.ContentCut, !state.sharing) { page = "clip" }
            } }
        }
    }
}

@Composable
internal fun BrinkShareCardEditor(card: BrinkCardContent, sharing: Boolean,
    onShare: (BrinkCardFormat, String?, BrinkCardStyle) -> Unit) {
    val context = LocalContext.current.applicationContext
    val feedback = LocalBrinkFeedback.current
    var format by rememberSaveable { mutableStateOf(BrinkCardFormat.Square) }
    var style by rememberSaveable { mutableStateOf(BrinkCardStyle.Cover) }
    var caption by rememberSaveable { mutableStateOf("") }
    val selectedFormat = format
    val selectedStyle = style
    val selectedCaption = caption.ifBlank { null }
    var retry by remember { mutableIntStateOf(0) }
    val preview by produceState<Result<android.graphics.Bitmap>?>(null, card, selectedFormat, selectedStyle, selectedCaption, retry) {
        value = null
        delay(150)
        val ratio = 480f / maxOf(selectedFormat.width, selectedFormat.height)
        try {
            value = Result.success(withContext(Dispatchers.Default) {
                BrinkShareCards.render(context, card, selectedFormat, selectedCaption, selectedStyle,
                    (selectedFormat.width * ratio).toInt(), (selectedFormat.height * ratio).toInt())
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { value = Result.failure(failure) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val image = preview?.getOrNull()
        Box(Modifier.fillMaxWidth().height(244.dp), contentAlignment = Alignment.Center) {
            if (image != null) Image(image.asImageBitmap(), stringResource(R.string.brink_card_preview), Modifier.fillMaxSize())
            else if (preview?.isFailure == true) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.brink_card_retry_preview)) }
            else Text(stringResource(R.string.brink_card_preparing), style = MaterialTheme.typography.bodyMedium)
        }
        BrinkSettingsChoice(stringResource(R.string.brink_card_style), style, BrinkCardStyle.entries,
            { context.getString(it.label) }, !sharing) { style = it }
        BrinkSettingsChoice(stringResource(R.string.brink_card_format), format, BrinkCardFormat.entries,
            BrinkCardFormat::label, !sharing) { format = it }
        OutlinedTextField(caption, { caption = it.take(120) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.brink_ui_caption_optional_a56653)) }, singleLine = true)
        Button(onClick = { feedback(BrinkHaptic.Confirm); onShare(format, selectedCaption, style) },
            enabled = !sharing, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.brink_ui_share_card_61f132))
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
    var format by rememberSaveable(episode.id) { mutableStateOf(BrinkCardFormat.Square) }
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
        if (state.current?.id == episode.id) TextButton(onClick = { val now = live.value; set(now, now + (end - start)) }) { Text(stringResource(R.string.brink_ui_start_at_current_position_58cf3d)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { model.previewClip(episode, start, end) }, enabled = state.connected) { Icon(Icons.Default.PlayArrow, null); Text(stringResource(R.string.brink_ui_preview_324b13)) }
            FilledTonalButton(onClick = { model.exportClip(episode, start, end); dismiss() }, enabled = !state.sharing, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_share_audio_f3a243)) }
        }
        Text(stringResource(R.string.brink_ui_card_and_video_format_a46170), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrinkCardFormat.entries.forEach { option ->
                FilterChip(selected = format == option, onClick = { format = option }, label = { Text(brinkUiLabel(option.label)) }, shapes = FilterChipDefaults.shapes())
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { model.exportVideoClip(episode, start, end, format); dismiss() }, enabled = !state.sharing) { Text(stringResource(R.string.brink_ui_share_video_401c5c)) }
            TextButton(onClick = { model.shareEpisode(episode, start, end); dismiss() }) { Text(stringResource(R.string.brink_ui_share_link_712a48)) }
            TextButton(onClick = { model.shareCard(episode, format, "${BrinkShareLinks.clock(start)} – ${BrinkShareLinks.clock(end)}", start, end); dismiss() },
                enabled = !state.sharing) { Text(stringResource(R.string.brink_ui_share_card_61f132)) }
        }
        Text(stringResource(R.string.brink_ui_audio_and_video_clips_are_made_on_this_phone_and_c_afe4e3), style = MaterialTheme.typography.bodySmall)
    }
}
