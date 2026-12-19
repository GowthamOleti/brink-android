@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun BrinkShareSheet(episode: Episode, state: BrinkState, model: BrinkViewModel, together: Boolean = false, onDismiss: () -> Unit) {
    val current = state.current?.id == episode.id
    // Read the live position once per page, not every tick: a ticking value would re-encode the QR code each second.
    val live = LocalBrinkPlaybackPosition.current
    var page by rememberSaveable(episode.id) { mutableStateOf(if (together) "together" else "menu") }
    // Keep the host outside the lazy item. Layout and keyboard changes can dispose a row.
    val room = if (page == "together") rememberBrinkRoom(episode, state, model) else null
    val position = remember(episode.id, page, current) { if (current) live.value else 0L }
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(stringResource(when (page) { "together" -> R.string.brink_together; "card" -> R.string.brink_ui_share_card_61f132; "qr" -> R.string.brink_ui_qr_code_2c24d3
        "clip" -> R.string.brink_ui_create_clip_6cc23f; else -> R.string.brink_ui_share_episode_5a0321 }), onDismiss, headerIcon = BrinkSymbols.Share,
        // Back from the card, QR or clip page returns to the share options; it closed the whole sheet.
        onBack = { page = "menu" }.takeIf { page != "menu" }) { dismiss ->
        when (page) {
            "together" -> item("together") { if (room != null) BrinkTogetherPage(episode, state, model, room) }
            "card" -> item { BrinkShareCardEditor(BrinkCardContent(episode), state.sharing) { format, caption, style ->
                model.shareCard(episode, format, caption, style = style); dismiss()
            } }
            "qr" -> item {
                val link = remember(episode, position) { BrinkShareLinks.publisherLink(episode, position.takeIf { it > 0 }) }
                var retry by remember(link) { mutableIntStateOf(0) }
                val qr by key(link, retry) {
                    produceState<Result<android.graphics.Bitmap>?>(null) {
                        value = withContext(Dispatchers.Default) { runCatching { BrinkQrCodes.bitmap(link) } }
                    }
                }
                val bitmap = qr?.getOrNull()
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    Box(Modifier.size(260.dp), contentAlignment = Alignment.Center) {
                        when {
                            bitmap != null -> Image(bitmap.asImageBitmap(), stringResource(R.string.brink_ui2_qr_code_for, episode.title), Modifier.fillMaxSize())
                            qr == null -> BrinkSkeletonBlock(Modifier.fillMaxSize().brinkLoadingSemantics(), MaterialTheme.shapes.large, artwork = true)
                            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.brink_onboarding_error))
                                TextButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                            }
                        }
                    }
                    Text(when {
                        !link.startsWith("https://${BrinkWebShareLinks.HOST}/p/") -> stringResource(R.string.brink_ui2_qr_scan_publisher)
                        position > 0 -> stringResource(R.string.brink_ui2_qr_scan_brink_at, BrinkShareLinks.clock(position))
                        else -> stringResource(R.string.brink_ui2_qr_scan_brink)
                    }, style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = { model.shareQr(episode, position.takeIf { it > 0 }); dismiss() }, enabled = bitmap != null && !state.sharing,
                        shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_share_qr_code_6423eb)) }
                }
            }
            "clip" -> item { BrinkClipEditor(episode, state, model, dismiss) }
            else -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_share_29887a)) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_episode_link_e94fca), stringResource(R.string.brink_ui_share_link_712a48), BrinkSymbols.Link, true) { model.shareEpisode(episode, null); dismiss() }
                BrinkSettingsAction(stringResource(R.string.brink_together), stringResource(R.string.brink_room_help), BrinkSymbols.Share, true) { page = "together" }
                if (current && position > 0) BrinkSettingsAction(stringResource(R.string.brink_label_link_at, BrinkShareLinks.clock(position)), stringResource(R.string.brink_ui_opens_at_this_moment_in_brink_2b17ab), BrinkSymbols.Schedule, true) {
                    model.shareEpisode(episode, position); dismiss() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_share_card_61f132), stringResource(R.string.brink_ui_square_story_or_landscape_image_571258), BrinkSymbols.Image, !state.sharing) { page = "card" }
                BrinkSettingsAction(stringResource(R.string.brink_ui_qr_code_2c24d3), stringResource(R.string.brink_ui_let_someone_scan_this_episode_6ffb83), BrinkSymbols.QrCode2, true) { page = "qr" }
                if (episode.audio.startsWith("https://") || state.downloads[episode.id]?.localUri != null)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_create_clip_6cc23f), stringResource(R.string.brink_ui_up_to_five_minutes_as_audio_video_a_card_or_a_link_b7b0f2), BrinkSymbols.ContentCut, !state.sharing) { page = "clip" }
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
        // Keep the last card on screen while the next one renders: clearing it flashed "Preparing…" on every
        // caption keystroke and every style or format change.
        if (value?.isFailure == true) value = null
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
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        val image = preview?.getOrNull()
        Box(Modifier.fillMaxWidth().height(244.dp), contentAlignment = Alignment.Center) {
            if (image != null) Image(image.asImageBitmap(), stringResource(R.string.brink_card_preview), Modifier.fillMaxSize())
            else if (preview?.isFailure == true) TextButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_card_retry_preview)) }
            else Text(stringResource(R.string.brink_card_preparing), style = MaterialTheme.typography.bodyMedium)
        }
        BrinkSettingsChoice(stringResource(R.string.brink_card_style), style, BrinkCardStyle.entries,
            { context.getString(it.label) }, !sharing) { style = it }
        BrinkSettingsChoice(stringResource(R.string.brink_card_format), format, BrinkCardFormat.entries,
            BrinkCardFormat::label, !sharing) { format = it }
        OutlinedTextField(caption, { caption = it.take(120) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.brink_ui_caption_optional_a56653)) }, singleLine = true, shape = brinkInputShape())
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
    var preview by remember(episode.id) { mutableStateOf(BrinkClipPreviewState.Idle) }
    fun set(newStart: Long, newEnd: Long) {
        if (preview.active) model.stopClipPreview()
        preview = BrinkClipPreviewState.Idle
        val range = BrinkClipPolicy.normalize(newStart, newEnd, duration)
        start = range.first
        end = range.second
    }
    var format by rememberSaveable(episode.id) { mutableStateOf(BrinkCardFormat.Square) }
    DisposableEffect(episode.id) { onDispose { model.stopClipPreview() } }
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text(stringResource(R.string.brink_clip_duration, BrinkShareLinks.clock(end - start)),
            style = MaterialTheme.typography.titleMedium)
        @Composable fun Adjust(label: String, time: Long, onChange: (Long) -> Unit) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center) {
                Column(Modifier.align(Alignment.CenterVertically)) {
                    Text(label)
                    Text(BrinkShareLinks.clock(time), style = MaterialTheme.typography.titleMedium)
                }
                val steps = listOf(-10_000L, -1_000L, 1_000L, 10_000L)
                BrinkConnectedRow(steps.size, Modifier.align(Alignment.CenterVertically), scrollable = true) { index, segment ->
                    val delta = steps[index]
                    FilledTonalButton(onClick = { onChange(delta) }, modifier = segment.modifier,
                        shapes = segment.buttonShapes, interactionSource = segment.source,
                        contentPadding = PaddingValues(horizontal = BrinkSpacing.space100)) {
                        Text(stringResource(if (delta > 0) R.string.brink_ui2_seconds_later else R.string.brink_ui2_seconds_earlier,
                            kotlin.math.abs(delta) / 1000), Modifier.wrapContentWidth(unbounded = true))
                    }
                }
            }
        }
        Adjust(stringResource(R.string.brink_ui2_clip_start), start) { set(start + it, end) }
        Adjust(stringResource(R.string.brink_ui2_clip_end), end) { set(start, end + it) }
        if (state.current?.id == episode.id) TextButton(shapes = ButtonDefaults.shapes(), onClick = { val now = live.value; set(now, now + (end - start)) }) { Text(stringResource(R.string.brink_ui_start_at_current_position_58cf3d)) }
        BrinkConnectedRow(2) { index, segment ->
            val previewLabel = when (preview) {
                BrinkClipPreviewState.Preparing -> R.string.brink_clip_cancel_preview
                BrinkClipPreviewState.Playing -> R.string.brink_clip_stop_preview
                else -> R.string.brink_ui_preview_324b13
            }
            if (index == 0) FilledTonalButton(modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes, onClick = {
                if (preview.active) model.stopClipPreview()
                else model.previewClip(episode, start, end) { preview = it }
            }) {
                when (preview) {
                    BrinkClipPreviewState.Preparing -> CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), strokeWidth = 2.dp)
                    BrinkClipPreviewState.Playing -> Icon(BrinkSymbols.Stop, contentDescription = null)
                    else -> Icon(BrinkSymbols.PlayArrow, contentDescription = null)
                }
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(previewLabel))
            } else Button(onClick = { model.exportClip(episode, start, end); dismiss() }, enabled = !state.sharing,
                modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                Text(stringResource(R.string.brink_ui_share_audio_f3a243))
            }
        }
        if (preview == BrinkClipPreviewState.Preparing || preview == BrinkClipPreviewState.Failed) {
            Text(stringResource(if (preview == BrinkClipPreviewState.Failed) R.string.brink_clip_preview_failed else R.string.brink_card_preparing),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        }
        Text(stringResource(R.string.brink_ui_card_and_video_format_a46170), style = MaterialTheme.typography.labelLarge)
        BrinkSegmentedChoices(BrinkCardFormat.entries, format, scrollable = true,
            label = { brinkUiLabel(it.label) }) { format = it }
        val exports = listOf(R.string.brink_ui_share_video_401c5c, R.string.brink_ui_share_link_712a48, R.string.brink_ui_share_card_61f132)
        BrinkConnectedRow(exports.size, scrollable = true) { index, segment ->
            val export = exports[index]
            FilledTonalButton(onClick = {
                when (export) {
                    R.string.brink_ui_share_video_401c5c -> model.exportVideoClip(episode, start, end, format)
                    R.string.brink_ui_share_link_712a48 -> model.shareEpisode(episode, start, end)
                    else -> model.shareCard(episode, format, "${BrinkShareLinks.clock(start)} – ${BrinkShareLinks.clock(end)}", start, end)
                }
                dismiss()
            }, enabled = !state.sharing || export == R.string.brink_ui_share_link_712a48,
                modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                Text(stringResource(export), Modifier.wrapContentWidth(unbounded = true))
            }
        }
        Text(stringResource(R.string.brink_ui_audio_and_video_clips_are_made_on_this_phone_and_c_afe4e3), style = MaterialTheme.typography.bodySmall)
    }
}
