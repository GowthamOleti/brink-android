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
import androidx.compose.ui.platform.LocalConfiguration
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

/** The clip a bookmark's note sheet plays from its moment: the same 30 seconds as on iPhone. */
internal const val BRINK_BOOKMARK_CLIP_MS = 30_000L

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
) {
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkBookmarkNoteSheetContent(bookmark, bookmarks, episode, writable, playbackAvailable, onSave, onPlayClip,
            onPlayInEpisode, onShare, onMove, onDelete, onDismiss)
    }
}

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
) {
    val episodeId = bookmark.episodeId
    val positionMs = bookmark.positionMs
    // The saved row for this moment. It follows the library, so the sheet sees its own writes land.
    val persisted = remember(bookmarks, episodeId, positionMs) { bookmarks.firstOrNull { it.sameMoment(bookmark) } }
    val opened = remember(episodeId, positionMs) { persisted ?: bookmark }
    val canWrite = writable && persisted != null
    var stored by remember(episodeId, positionMs) { mutableStateOf(opened) }
    var note by rememberSaveable(episodeId, positionMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(opened.note, TextRange(opened.note.length)))
    }
    var excerpt by rememberSaveable(episodeId, positionMs, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(opened.excerpt, TextRange(opened.excerpt.length)))
    }
    var edited by rememberSaveable(episodeId, positionMs) { mutableStateOf(false) }
    var sourceOpen by rememberSaveable(episodeId, positionMs) { mutableStateOf(false) }
    val autoFocus = remember(episodeId, positionMs) { canWrite && opened.note.isBlank() }
    // Full height once writing starts, and it stays there, so the sheet never jumps back under the caret.
    var expanded by rememberSaveable(episodeId, positionMs) { mutableStateOf(autoFocus) }
    // Only the step up to full height animates. Animating every size change lagged behind the keyboard's own insets.
    var growing by remember { mutableStateOf(false) }
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val fillsHeight = LocalBrinkFoldingFeature.current != null || LocalConfiguration.current.screenHeightDp < 480
    var typed by remember { mutableIntStateOf(0) }
    var wrote by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val latestWritable by rememberUpdatedState(canWrite)
    val latestSave by rememberUpdatedState(onSave)
    val latestPersisted by rememberUpdatedState(persisted)
    val latestShare by rememberUpdatedState(onShare)
    val noteFocus = remember { FocusRequester() }

    // Every value read here is state, so a copy of this from any composition writes the latest text.
    fun draft(base: Bookmark) = base.copy(note = note.text.trim(), excerpt = excerpt.text.trim())
    fun save() {
        if (!latestWritable || !edited) return
        val next = draft(stored)
        if (next == stored) return
        // The store trims and replaces the row equal to [stored]; the next write starts from the row this one makes.
        latestSave(stored, note.text, excerpt.text)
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
            BrinkBookmarkNoteTopBar(saved, canWrite, shareable = onShare != null, sharing = sharing,
                onClose = { save(); dismiss() },
                onShare = { save(); sharing = true },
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
                Text(stringResource(R.string.brink_label_saved_at, time), Modifier.semantics { heading() },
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
                BrinkBookmarkNotePlayback(episode, playbackAvailable,
                    onPlayClip = { feedback(BrinkHaptic.Press); onPlayClip() },
                    onPlayInEpisode = { feedback(BrinkHaptic.Press); save(); onPlayInEpisode(stored); dismiss() })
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
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val colors = MaterialTheme.colorScheme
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
            if (shareable) BrinkIconAction(BrinkSymbols.Share, shareLabel, writable && !sharing) {
                feedback(BrinkHaptic.Press); onShare()
            } else null,
            BrinkIconAction(BrinkSymbols.Folder, moveLabel, writable) { feedback(BrinkHaptic.Press); onMove() },
            BrinkIconAction(BrinkSymbols.DeleteOutline, deleteLabel, writable) { feedback(BrinkHaptic.Press); onDelete() },
        ))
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
private fun BrinkBookmarkNotePlayback(episode: Episode, available: Boolean, onPlayClip: () -> Unit,
    onPlayInEpisode: () -> Unit) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists)
    val fill = rememberEpisodePlayTint(episode.artwork, artworkUrl, surface) ?: MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space150).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
        FilledTonalButton(onClick = onPlayClip, enabled = available,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight(),
            shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape,
                ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
            Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.brink_bookmark_note_play_clip), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Button(onClick = onPlayInEpisode, enabled = available,
            modifier = Modifier.weight(1.2f).heightIn(min = 48.dp).fillMaxHeight(),
            colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill)),
            shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape,
                ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
            Icon(BrinkSymbols.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.brink_bookmark_note_play_in_episode), maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center)
        }
    }
}
