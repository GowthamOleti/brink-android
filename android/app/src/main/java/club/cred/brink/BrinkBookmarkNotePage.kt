@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package club.cred.brink

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A pause in typing this long writes the note. Each write rewrites the saved bookmarks, so it waits for a pause. */
private const val NOTE_AUTOSAVE_MS = 2_000L

/** The store's limit for a note and for an excerpt. */
private const val NOTE_MAX_CHARS = 20_000

/** The same saved moment, whatever its note says. An edit replaces the row, so a copy held by a screen goes stale. */
internal fun Bookmark.sameMoment(other: Bookmark): Boolean = episodeId == other.episodeId && positionMs == other.positionMs

/**
 * A bookmark's note in a bottom sheet, written like a Keep note: the episode and the moment above a borderless editor
 * that saves as you type. It replaced a full-screen page with Done/Save and a Save-your-changes prompt.
 *
 * Writes go through [onSave] with the row as this sheet last wrote it, because the store edits a row only while it
 * still matches exactly. A pause in typing writes; Close, Back, a swipe, the scrim, Play in episode, Share, Move,
 * Delete, leaving the app and the sheet leaving the screen write what is left first. Only typing marks the note
 * edited, so opening and closing a note never writes, and the text the sheet opened with is never written back.
 * Back stays with the native sheet, as in the app's other sheets: nothing here provides a back owner.
 */
@Composable
internal fun BrinkBookmarkNoteSheet(
    bookmark: Bookmark,
    bookmarks: List<Bookmark>,
    episode: Episode?,
    writable: Boolean,
    playbackAvailable: Boolean,
    onSave: (original: Bookmark, note: String, excerpt: String) -> Unit,
    onPlayClip: () -> Unit,
    onPlayInEpisode: (Bookmark) -> Unit,
    onShare: ((Bookmark) -> Unit)?,
    onMove: (Bookmark) -> Unit,
    onDelete: (Bookmark) -> Unit,
    onDismiss: () -> Unit,
    extras: BrinkBookmarkNoteExtras? = null,
) {
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkBookmarkNoteSheetContent(bookmark, bookmarks, episode, writable, playbackAvailable, onSave, onPlayClip,
            onPlayInEpisode, onShare, onMove, onDelete, onDismiss, extras)
    }
}

/**
 * The iPhone bookmark detail's additions: an editable title, Play next / Play last, sharing the moment as an audio
 * clip or artwork video, and the clip as a mini-player. Pages that pass none keep the plain note sheet.
 */
internal class BrinkBookmarkNoteExtras(
    val saveWithTitle: (original: Bookmark, note: String, excerpt: String, title: String) -> Unit,
    val queue: ((next: Boolean) -> Unit)?,
    val shareClip: (() -> Unit)?,
    val shareVideo: (() -> Unit)?,
    val clip: BrinkBookmarkClipControls?,
)

/** Drives the clip mini-player; every call goes to the view model's separate preview player. */
internal class BrinkBookmarkClipControls(
    val lengthMs: Long,
    val start: ((BrinkClipPreviewState) -> Unit) -> Unit,
    val stop: () -> Unit,
    val toggle: () -> Unit,
    val seek: (Long) -> Unit,
    val position: () -> Long?,
    val playing: () -> Boolean,
)

@Composable
private fun BrinkBookmarkNoteSheetContent(
    bookmark: Bookmark,
    bookmarks: List<Bookmark>,
    episode: Episode?,
    writable: Boolean,
    playbackAvailable: Boolean,
    onSave: (Bookmark, String, String) -> Unit,
    onPlayClip: () -> Unit,
    onPlayInEpisode: (Bookmark) -> Unit,
    onShare: ((Bookmark) -> Unit)?,
    onMove: (Bookmark) -> Unit,
    onDelete: (Bookmark) -> Unit,
    onDismiss: () -> Unit,
    extras: BrinkBookmarkNoteExtras?,
) {
    val episodeId = bookmark.episodeId
    val positionMs = bookmark.positionMs
    // The saved row for this moment. It follows the library, so the sheet sees its own writes land.
    val persisted = remember(bookmarks, episodeId, positionMs) { bookmarks.firstOrNull { it.sameMoment(bookmark) } }
    val opened = remember(episodeId, positionMs) { persisted ?: bookmark }
    val canManage = writable && persisted != null
    val canWrite = canManage && rememberBrinkPlusUnlocked()
    val paywall = LocalBrinkPlusPaywall.current
    var stored by remember(episodeId, positionMs) { mutableStateOf(opened) }
    var note by rememberSaveable(episodeId, positionMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(opened.note, TextRange(opened.note.length)))
    }
    var excerpt by rememberSaveable(episodeId, positionMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(opened.excerpt, TextRange(opened.excerpt.length)))
    }
    var title by rememberSaveable(episodeId, positionMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(opened.title, TextRange(opened.title.length)))
    }
    var edited by rememberSaveable(episodeId, positionMs) { mutableStateOf(false) }
    var sourceOpen by rememberSaveable(episodeId, positionMs) { mutableStateOf(false) }
    val autoFocus = remember(episodeId, positionMs) { canWrite && opened.note.isBlank() }
    // Full height once writing starts, and it stays there, so the sheet never jumps back under the caret.
    var expanded by rememberSaveable(episodeId, positionMs) { mutableStateOf(autoFocus) }
    // Only the step up to full height animates. Animating every size change lagged behind the keyboard's own insets.
    var growing by remember { mutableStateOf(false) }
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val fillsHeight = LocalBrinkFoldingFeature.current != null || brinkWindowSizeDp().height < 480
    var typed by remember { mutableIntStateOf(0) }
    var wrote by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val latestWritable by rememberUpdatedState(canWrite)
    val latestSave by rememberUpdatedState(onSave)
    val latestPersisted by rememberUpdatedState(persisted)
    val latestShare by rememberUpdatedState(onShare)
    val noteFocus = remember { FocusRequester() }

    // Every value read here is state, so a copy of this from any composition writes the latest text.
    val latestExtras by rememberUpdatedState(extras)
    fun draft(base: Bookmark) = base.copy(note = note.text.trim(), excerpt = excerpt.text.trim(),
        title = if (extras != null) title.text.trim() else base.title)
    fun save() {
        if (!latestWritable || !edited) return
        val next = draft(stored)
        if (next == stored) return
        // The store trims and replaces the row equal to [stored]; the next write starts from the row this one makes.
        val withTitle = latestExtras?.saveWithTitle
        if (withTitle != null) withTitle(stored, note.text, excerpt.text, title.text) else latestSave(stored, note.text, excerpt.text)
        stored = next
        wrote = true
    }
    fun focusNoteAtEnd() {
        note = note.copy(selection = TextRange(note.text.length))
        runCatching { noteFocus.requestFocus() }
    }
    fun expand() {
        if (expanded) return
        growing = decorative && !fillsHeight
        expanded = true
    }

    LaunchedEffect(Unit) {
        snapshotFlow { typed }.collectLatest { count ->
            if (count > 0) {
                delay(NOTE_AUTOSAVE_MS)
                save()
            }
        }
    }
    DisposableEffect(Unit) { onDispose { save() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { save() }
    // Until something is typed or written here, a newer saved row (a sync from another device) replaces the text.
    LaunchedEffect(persisted) {
        val latest = persisted ?: return@LaunchedEffect
        if (edited || wrote || latest == stored) return@LaunchedEffect
        stored = latest
        note = TextFieldValue(latest.note, TextRange(latest.note.length))
        excerpt = TextFieldValue(latest.excerpt, TextRange(latest.excerpt.length))
        title = TextFieldValue(latest.title, TextRange(latest.title.length))
    }
    // Sharing reads the saved row, so an excerpt typed just before Share goes with it once its write lands.
    LaunchedEffect(sharing) {
        if (!sharing) return@LaunchedEffect
        withTimeoutOrNull(3_000) { snapshotFlow { latestPersisted.let { it == null || it == stored } }.first { it } }
        sharing = false
        latestPersisted?.let { latestShare?.invoke(it) }
    }
    // A note already as tall as the sheet has no step to animate and never reports one finished.
    LaunchedEffect(growing) {
        if (growing) {
            delay(800)
            growing = false
        }
    }
    // A new or empty note opens ready to type. The keyboard comes up only once the sheet's window has focus.
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(Unit) {
        if (!autoFocus) return@LaunchedEffect
        snapshotFlow { windowInfo.isWindowFocused }.first { it }
        runCatching { noteFocus.requestFocus() }
    }

    val feedback = LocalBrinkFeedback.current
    val motion = MaterialTheme.motionScheme
    val tall = expanded || fillsHeight
    val time = timestamp(bookmarkPlaybackTimeMs(positionMs))
    val saved = wrote && persisted == stored && draft(stored) == stored

    BrinkSheet(onDismiss = { save(); onDismiss() }, tonalElevation = 0.dp) { dismiss ->
        Column(Modifier.fillMaxWidth()
            .then(if (growing) Modifier.animateContentSize(motion.defaultSpatialSpec()) { _, _ -> growing = false } else Modifier)
            .then(if (tall) Modifier.fillMaxHeight() else Modifier)) {
            BrinkBookmarkNoteTopBar(saved, canManage, shareable = onShare != null, sharing = sharing,
                onClose = { save(); dismiss() },
                onShare = { save(); sharing = true },
                onShareClip = extras?.shareClip?.let { share -> { save(); share() } },
                onShareVideo = extras?.shareVideo?.let { share -> { save(); share() } },
                onMove = { save(); onMove(stored) },
                onDelete = { save(); onDelete(stored) })
            val scroll = rememberScrollState()
            val contentHeight = remember { mutableIntStateOf(0) }
            Column(
                Modifier.weight(1f, fill = tall)
                    // A tap on the blank paper below everything writes at the end of the note, as in Keep.
                    .pointerInput(canWrite) {
                        if (canWrite) detectTapGestures { at -> if (at.y + scroll.value > contentHeight.intValue) focusNoteAtEnd() }
                    }
                    .verticalScroll(scroll)
                    .onSizeChanged { contentHeight.intValue = it.height }
                    .padding(horizontal = BrinkSpacing.space300).padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space200),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
            ) {
                BrinkBookmarkNoteEpisode(episode)
                if (canManage && !canWrite) {
                    TextButton(onClick = { paywall(BrinkPlusFeature.Bookmarks) }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_plus_bookmark_edit))
                    }
                }
                if (extras != null) {
                    // iPhone: the bookmark's title is the headline, with "Bookmark at m:ss" until one is written.
                    BrinkNoteField(title, stringResource(R.string.brink_p15_bm_title_placeholder, time), canWrite,
                        MaterialTheme.typography.headlineSmallEmphasized,
                        Modifier.semantics { heading() }.onFocusChanged { if (it.isFocused && canWrite) expand() }) { value ->
                        val bounded = if (value.text.length <= Bookmark.TITLE_MAX) value else value.copy(text = value.text.take(Bookmark.TITLE_MAX))
                        if (bounded.text != title.text) { edited = true; typed++ }
                        title = bounded
                    }
                    Text(stringResource(R.string.brink_label_saved_at, time), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else Text(stringResource(R.string.brink_label_saved_at, time), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmallEmphasized)
                BrinkNoteField(note, stringResource(R.string.brink_ui_what_stood_out_5803f2), canWrite,
                    MaterialTheme.typography.bodyLarge,
                    Modifier.heightIn(min = 120.dp).focusRequester(noteFocus)
                        .onFocusChanged { if (it.isFocused && canWrite) expand() }) { value ->
                    val bounded = if (value.text.length <= NOTE_MAX_CHARS) value else value.copy(text = value.text.take(NOTE_MAX_CHARS))
                    if (bounded.text != note.text) { edited = true; typed++ }
                    note = bounded
                }
                if (canWrite || excerpt.text.isNotBlank()) {
                    if (canWrite) BrinkPassagePicker(opened, excerpt.text) { quote ->
                        if (quote != excerpt.text) { edited = true; typed++ }
                        excerpt = TextFieldValue(quote, TextRange(quote.length))
                        sourceOpen = true
                    }
                    BrinkBookmarkSource(excerpt, sourceOpen, canWrite, onToggle = { sourceOpen = !sourceOpen },
                        onFocused = { expand() }) { value ->
                        val bounded = if (value.text.length <= NOTE_MAX_CHARS) value else value.copy(text = value.text.take(NOTE_MAX_CHARS))
                        if (bounded.text != excerpt.text) { edited = true; typed++ }
                        excerpt = bounded
                    }
                }
            }
            // Hidden while typing, as on iPhone, so the keyboard leaves the note the room.
            if (episode != null && !WindowInsets.isImeVisible) {
                val clip = extras?.clip
                if (clip != null) BrinkBookmarkClipPlayer(clip, playbackAvailable)
                BrinkBookmarkNotePlayback(episode, playbackAvailable,
                    onPlayClip = { feedback(BrinkHaptic.Press); onPlayClip() }.takeIf { clip == null && bookmark.clipSeconds > 0 },
                    onPlayInEpisode = { feedback(BrinkHaptic.Press); save(); clip?.stop?.invoke(); onPlayInEpisode(stored); dismiss() },
                    onQueue = extras?.queue?.let { queue -> { next: Boolean -> feedback(BrinkHaptic.Confirm); queue(next) } })
            }
        }
    }
}

/** Close, the quiet saved line, and the bookmark's own actions as one connected group. */
@Composable
private fun BrinkBookmarkNoteTopBar(
    saved: Boolean,
    writable: Boolean,
    shareable: Boolean,
    sharing: Boolean,
    onClose: () -> Unit,
    onShare: () -> Unit,
    onShareClip: (() -> Unit)? = null,
    onShareVideo: (() -> Unit)? = null,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val colors = MaterialTheme.colorScheme
    var shareMenu by remember { mutableStateOf(false) }
    val shareChoices = onShareClip != null || onShareVideo != null
    val savedAlpha by animateFloatAsState(if (saved) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Note saved")
    val shareLabel = stringResource(R.string.brink_ui_share_29887a)
    val moveLabel = stringResource(R.string.brink_bookmark_move_to_folder)
    val deleteLabel = stringResource(R.string.brink_ui_delete_e2d0a5)
    Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); onClose() }, shapes = IconButtonDefaults.shapes()) {
            Icon(BrinkSymbols.Close, stringResource(R.string.brink_bookmark_note_close))
        }
        Row(Modifier.weight(1f).graphicsLayer { alpha = savedAlpha }
            .then(if (saved) Modifier else Modifier.clearAndSetSemantics { }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Icon(BrinkSymbols.Check, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            Text(stringResource(R.string.brink_bookmark_note_saved), style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BrinkIconActionGroup(listOfNotNull(
            if (shareable || shareChoices) BrinkIconAction(BrinkSymbols.Share, shareLabel, writable && !sharing) {
                feedback(BrinkHaptic.Press); if (shareChoices) shareMenu = true else onShare()
            } else null,
            BrinkIconAction(BrinkSymbols.Folder, moveLabel, writable) { feedback(BrinkHaptic.Press); onMove() },
            BrinkIconAction(BrinkSymbols.DeleteOutline, deleteLabel, writable) { feedback(BrinkHaptic.Press); onDelete() },
        ), menuAnchor = 0) {
            BrinkMoreMenu(shareMenu, { shareMenu = false }) {
                if (shareable) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_bm_share_text)) },
                    leadingIcon = { Icon(BrinkSymbols.Notes, null) }, onClick = { shareMenu = false; onShare() })
                onShareClip?.let { share -> BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_bm_share_clip)) },
                    leadingIcon = { Icon(BrinkSymbols.GraphicEq, null) }, onClick = { shareMenu = false; share() }) }
                onShareVideo?.let { share -> BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_bm_share_video)) },
                    leadingIcon = { Icon(Icons.Default.Movie, null) }, onClick = { shareMenu = false; share() }) }
            }
        }
    }
}

@Composable
private fun BrinkBookmarkNoteEpisode(episode: Episode?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        val artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) }.orEmpty()
        val decodeSize = with(LocalDensity.current) { 48.dp.roundToPx().coerceIn(1, 192) }
        Cover(episode?.artwork ?: 0, size = 48.dp, cornerRadius = 12.dp, artworkUrl = artworkUrl, decodeSizePx = decodeSize)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            if (episode != null && episode.showTitle.isNotBlank()) Text(episode.showTitle,
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(episode?.title ?: stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A borderless editor: the sheet is the paper, as in Keep. Read-only text can still be selected and copied. */
@Composable
private fun BrinkNoteField(value: TextFieldValue, placeholder: String, writable: Boolean, style: TextStyle,
    modifier: Modifier = Modifier, onValueChange: (TextFieldValue) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, onValueChange, modifier.fillMaxWidth(), readOnly = !writable,
        textStyle = style.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { field ->
            Box {
                if (value.text.isEmpty()) Text(placeholder, style = style, color = colors.onSurfaceVariant)
                field()
            }
        })
}

@Composable
private fun BrinkBookmarkSource(excerpt: TextFieldValue, open: Boolean, writable: Boolean, onToggle: () -> Unit,
    onFocused: () -> Unit, onValueChange: (TextFieldValue) -> Unit) {
    val (badge, ink) = brinkPastelPair(BrinkLibraryCollection.Bookmarks.accent)
    val motion = MaterialTheme.motionScheme
    val turn by animateFloatAsState(if (open) 180f else 0f, motion.fastSpatialSpec(), label = "Source chevron")
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkShapedIcon(BrinkSymbols.FormatQuote, MaterialShapes.Cookie9Sided, badge, ink, size = 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.brink_ui_transcript_excerpt_2eeff6), style = MaterialTheme.typography.titleSmallEmphasized)
                    if (!open && excerpt.text.isNotBlank()) Text(excerpt.text, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(BrinkSymbols.ExpandMore, null, Modifier.rotate(turn))
            }
            AnimatedVisibility(open,
                enter = expandVertically(motion.fastSpatialSpec(), expandFrom = Alignment.Top) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec(), shrinkTowards = Alignment.Top) + fadeOut(motion.fastEffectsSpec()),
            ) {
                BrinkNoteField(excerpt, stringResource(R.string.brink_ui_transcript_excerpt_2eeff6), writable,
                    MaterialTheme.typography.bodyLarge,
                    Modifier.padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space50).onFocusChanged { if (it.isFocused && writable) onFocused() },
                    onValueChange)
            }
        }
    }
}

@Composable
private fun BrinkBookmarkNotePlayback(episode: Episode, available: Boolean, onPlayClip: (() -> Unit)?,
    onPlayInEpisode: () -> Unit, onQueue: ((Boolean) -> Unit)? = null) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists)
    val fill = rememberEpisodePlayTint(episode.artwork, artworkUrl, surface) ?: MaterialTheme.colorScheme.primary
    val queueIndex = if (onPlayClip == null) 0 else 1
    val playIndex = queueIndex + if (onQueue == null) 0 else 1
    BrinkConnectedRow(playIndex + 1, Modifier.padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space150),
        weight = { when (it) { playIndex -> 1.2f; queueIndex -> 0f; else -> 1f } }) { index, segment ->
        if (index == 0 && onPlayClip != null) FilledTonalButton(onClick = onPlayClip, enabled = available,
            modifier = segment.modifier.heightIn(min = 48.dp),
            interactionSource = segment.source, shapes = segment.buttonShapes) {
            Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.brink_bookmark_note_play_clip), maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (index == queueIndex && onQueue != null) {
            var queueMenu by remember { mutableStateOf(false) }
            Box(segment.modifier.width(56.dp)) {
                FilledTonalIconButton(onClick = { queueMenu = true },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    interactionSource = segment.source, shapes = segment.iconShapes) {
                    Icon(BrinkSymbols.UpNext, stringResource(R.string.brink_p15_bm_up_next_options), Modifier.size(ButtonDefaults.IconSize))
                }
                BrinkMoreMenu(queueMenu, { queueMenu = false }) {
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) },
                        leadingIcon = { Icon(BrinkSymbols.PlaylistPlay, null) }, enabled = available,
                        onClick = { queueMenu = false; onQueue(true) })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) },
                        leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) }, enabled = available,
                        onClick = { queueMenu = false; onQueue(false) })
                }
            }
        } else Button(onClick = onPlayInEpisode, enabled = available,
            modifier = segment.modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill)),
            interactionSource = segment.source, shapes = segment.buttonShapes) {
            Icon(BrinkSymbols.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.brink_bookmark_note_play_in_episode), maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center)
        }
    }
}

/** iPhone's clip mini-player: play/pause, back and forward 10 seconds, and progress through the bookmark's clip. */
@Composable
private fun BrinkBookmarkClipPlayer(clip: BrinkBookmarkClipControls, available: Boolean) {
    val feedback = LocalBrinkFeedback.current
    var state by remember { mutableStateOf(BrinkClipPreviewState.Idle) }
    var position by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { clip.stop() } }
    LaunchedEffect(state) {
        // A light poll while the clip is live; nothing runs once it ends.
        while (state.active) {
            position = clip.position() ?: 0L
            playing = clip.playing()
            delay(250)
        }
        if (!state.active) { position = 0L; playing = false }
    }
    val active = state.active
    Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(stringResource(R.string.brink_bookmark_note_play_clip), Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized)
                BrinkConnectedRow(3, Modifier.width(168.dp)) { index, segment ->
                    val button = segment.modifier.height(48.dp)
                    if (index == 1) FilledIconButton(onClick = {
                        feedback(BrinkHaptic.Press)
                        if (active) { clip.toggle(); playing = !playing } else clip.start { state = it }
                    }, enabled = available, modifier = button, interactionSource = segment.source, shapes = segment.iconShapes) {
                        Icon(if (active && playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow,
                            stringResource(if (active && playing) R.string.brink_p15_bm_clip_pause else R.string.brink_bookmark_note_play_clip))
                    } else FilledTonalIconButton(onClick = {
                        feedback(BrinkHaptic.Press)
                        clip.seek(if (index == 0) -10_000 else 10_000)
                    }, enabled = active, modifier = button, interactionSource = segment.source, shapes = segment.iconShapes) {
                        Icon(if (index == 0) Icons.Default.Replay10 else Icons.Default.Forward10,
                            stringResource(if (index == 0) R.string.brink_p15_bm_clip_back else R.string.brink_p15_bm_clip_forward))
                    }
                }
            }
            if (state == BrinkClipPreviewState.Preparing) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            else LinearWavyProgressIndicator(progress = { if (clip.lengthMs > 0) (position.toFloat() / clip.lengthMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth())
            if (state == BrinkClipPreviewState.Failed) Text(stringResource(R.string.brink_p15_bm_clip_failed),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The note sheet's iPhone additions for a saved moment, all routed to the view model. */
internal fun BrinkViewModel.bookmarkNoteExtras(episode: Episode?, positionMs: Long, clipSeconds: Int): BrinkBookmarkNoteExtras {
    val source = episode?.takeIf { clipSeconds > 0 }
    val length = clipSeconds * 1000L
    val end = positionMs + length
    return BrinkBookmarkNoteExtras(
        saveWithTitle = { original, note, excerpt, title -> editBookmark(original, note, excerpt, title) },
        queue = episode?.let { target -> { next: Boolean -> enqueue(target, next) } },
        shareClip = source?.let { target -> { exportClip(target, positionMs, end) } },
        shareVideo = source?.let { target -> { exportVideoClip(target, positionMs, end) } },
        clip = source?.let { target ->
            BrinkBookmarkClipControls(length,
                start = { onState -> previewBookmarkClip(target, positionMs, end, onState) },
                stop = { stopClipPreview() }, toggle = { toggleClipPreview() }, seek = { seekClipPreview(it) },
                position = { clipPreviewPositionMs }, playing = { clipPreviewPlaying })
        },
    )
}

@Composable
private fun BrinkPassagePicker(bookmark: Bookmark, existing: String, applyQuote: (String) -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var open by remember(bookmark) { mutableStateOf(false) }
    TextButton(shapes = ButtonDefaults.shapes(), onClick = { open = true }, modifier = Modifier.padding(horizontal = BrinkSpacing.space200)) {
        Text(stringResource(R.string.brink_choose_passage))
    }
    if (!open) return
    var field by remember(bookmark) { mutableStateOf<TextFieldValue?>(null) }
    LaunchedEffect(bookmark) {
        val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            BrinkTranscriptCache.passage(app, bookmark, bookmark.clipSeconds)
        }
        val index = if (existing.isBlank()) -1 else text.indexOf(existing)
        field = TextFieldValue(text, if (index >= 0) TextRange(index, index + existing.length) else TextRange(0, text.length))
    }
    val value = field
    val selected = value?.let { it.text.substring(it.selection.min, it.selection.max).trim() }.orEmpty()
    BrinkAlertDialog(onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.brink_choose_passage)) },
        text = {
            when {
                value == null -> CircularProgressIndicator()
                value.text.isBlank() -> Text(stringResource(R.string.brink_passage_missing))
                else -> OutlinedTextField(value = value, onValueChange = { field = it }, readOnly = true,
                    modifier = Modifier.fillMaxWidth(), maxLines = 10, shape = MaterialTheme.shapes.large)
            }
        },
        confirmButton = {
            if (value != null && value.text.isNotBlank()) Button(shapes = ButtonDefaults.shapes(), enabled = selected.isNotBlank(), onClick = {
                applyQuote(selected)
                open = false
            }) { Text(stringResource(R.string.brink_use_passage)) }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { open = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
