@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package club.cred.brink

import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs

/** The clip a bookmark plays on its own page, from its moment: the same 30 seconds as on iPhone. */
internal const val BRINK_BOOKMARK_CLIP_MS = 30_000L

/**
 * A bookmark's notes on a page of their own, as on iPhone: the episode, the moment as the heading, a roomy note
 * editor, the transcript excerpt, and Play clip / Play in episode at the bottom. Done becomes Save once something
 * changed, and leaving with unsaved edits asks first. It replaced a small dialog with two outlined fields.
 */
@Composable
internal fun BrinkBookmarkNotePage(
    bookmark: Bookmark,
    episode: Episode?,
    writable: Boolean,
    playbackAvailable: Boolean,
    onSave: (note: String, excerpt: String) -> Unit,
    onPlayClip: () -> Unit,
    onPlayInEpisode: () -> Unit,
    onShare: (() -> Unit)?,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    BrinkFullScreen(onDismiss, paneTitle = stringResource(R.string.brink_ui_bookmark_note_cefaf2)) { dismiss ->
        BrinkBookmarkNoteContent(bookmark, episode, writable, playbackAvailable, onSave, onPlayClip, onPlayInEpisode,
            onShare, onMove, onDelete, dismiss)
    }
}

@Composable
private fun BrinkBookmarkNoteContent(
    bookmark: Bookmark,
    episode: Episode?,
    writable: Boolean,
    playbackAvailable: Boolean,
    onSave: (String, String) -> Unit,
    onPlayClip: () -> Unit,
    onPlayInEpisode: () -> Unit,
    onShare: (() -> Unit)?,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    dismiss: () -> Unit,
) {
    var note by rememberSaveable(bookmark.episodeId, bookmark.positionMs) { mutableStateOf(bookmark.note) }
    var excerpt by rememberSaveable(bookmark.episodeId, bookmark.positionMs) { mutableStateOf(bookmark.excerpt) }
    var sourceOpen by rememberSaveable(bookmark.episodeId, bookmark.positionMs) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // What to do once the unsaved edits are saved or discarded: close, or close and play.
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    val changed = writable && (note != bookmark.note || excerpt != bookmark.excerpt)
    val feedback = LocalBrinkFeedback.current
    val time = timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))
    fun save() { feedback(BrinkHaptic.Confirm); onSave(note, excerpt) }
    fun leave(then: () -> Unit) { if (changed) leaving = then else then() }
    BrinkDialogBackHandler(enabled = changed) { leaving = dismiss }

    Column(Modifier.fillMaxSize().padding(top = LocalBrinkPageTopInset.current)) {
        CenterAlignedTopAppBar(
            title = {
                Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            navigationIcon = {
                FilledTonalIconButton(onClick = { leave(dismiss) }, shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.padding(start = 12.dp).size(48.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.brink_bookmark_note_close))
                }
            },
            actions = {
                Box {
                    IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes(), enabled = writable) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.brink_bookmark_options))
                    }
                    DropdownMenu(menu, { menu = false }) {
                        if (onShare != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
                            leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menu = false; onShare() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_bookmark_move_to_folder)) },
                            leadingIcon = { Icon(Icons.Default.Folder, null) }, onClick = { menu = false; onMove() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, null) }, onClick = { menu = false; onDelete() })
                    }
                }
                Button(onClick = { if (changed) save(); dismiss() }, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.padding(end = 12.dp)) {
                    Text(stringResource(if (changed) R.string.brink_ui_save_1509f5 else R.string.brink_ui_done_11a676))
                }
            },
        )
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                BrinkBookmarkNoteEpisode(episode)
                Text(stringResource(R.string.brink_label_saved_at, time), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMediumEmphasized)
                BrinkNoteField(note, stringResource(R.string.brink_ui_what_stood_out_5803f2), writable,
                    MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp), Modifier.heightIn(min = 160.dp)) {
                    note = it.take(20_000)
                }
                BrinkBookmarkSource(excerpt, sourceOpen, writable, { sourceOpen = !sourceOpen }) { excerpt = it.take(20_000) }
            }
        }
        // Hidden while typing, as on iPhone, so the keyboard keeps the note in view.
        if (!WindowInsets.isImeVisible) BrinkBookmarkNotePlayback(episode, playbackAvailable,
            onPlayClip = onPlayClip, onPlayInEpisode = { leave { onPlayInEpisode(); dismiss() } })
    }

    leaving?.let { then ->
        BrinkAlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.brink_bookmark_note_unsaved)) },
            confirmButton = {
                TextButton(onClick = { leaving = null; save(); then() }) { Text(stringResource(R.string.brink_ui_save_1509f5)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { leaving = null }) { Text(stringResource(R.string.brink_bookmark_note_keep_editing)) }
                    TextButton(onClick = { leaving = null; then() }) { Text(stringResource(R.string.brink_bookmark_note_discard)) }
                }
            },
        )
    }
}

/**
 * Back inside the page's dialog window. A Compose BackHandler there registered with the activity, which never sees
 * Back while the dialog is up, so Back closed the page and dropped unsaved edits. Added after the dialog's own
 * close callback, this one runs first while it is enabled.
 */
@Composable
private fun BrinkDialogBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val view = LocalView.current
    val latest by rememberUpdatedState(onBack)
    val callback = remember { object : OnBackPressedCallback(enabled) { override fun handleOnBackPressed() = latest() } }
    SideEffect { callback.isEnabled = enabled }
    DisposableEffect(view) {
        view.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.addCallback(callback)
        onDispose { callback.remove() }
    }
}

@Composable
private fun BrinkBookmarkNoteEpisode(episode: Episode?) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) }.orEmpty()
        val decodeSize = with(LocalDensity.current) { 52.dp.roundToPx().coerceIn(1, 208) }
        Cover(episode?.artwork ?: 0, size = 52.dp, cornerRadius = 12.dp, artworkUrl = artworkUrl, decodeSizePx = decodeSize)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (episode != null && episode.showTitle.isNotBlank()) Text(episode.showTitle,
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(episode?.title ?: stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A borderless editor: the page is the paper, as in Notes. */
@Composable
private fun BrinkNoteField(value: String, placeholder: String, enabled: Boolean, style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier, onValueChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, onValueChange, modifier.fillMaxWidth(), enabled = enabled,
        textStyle = style.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { field ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = style, color = colors.onSurfaceVariant)
                field()
            }
        })
}

@Composable
private fun BrinkBookmarkSource(excerpt: String, open: Boolean, writable: Boolean, onToggle: () -> Unit,
    onValueChange: (String) -> Unit) {
    val (badge, ink) = brinkPastelPair(BrinkLibraryCollection.Bookmarks.accent)
    val motion = MaterialTheme.motionScheme
    val turn by animateFloatAsState(if (open) 180f else 0f, motion.fastSpatialSpec(), label = "Source chevron")
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrinkShapedIcon(Icons.Default.FormatQuote, MaterialShapes.Cookie9Sided, badge, ink, size = 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.brink_ui_transcript_excerpt_2eeff6), style = MaterialTheme.typography.titleSmallEmphasized)
                    if (!open && excerpt.isNotBlank()) Text(excerpt, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Default.ExpandMore, null, Modifier.rotate(turn))
            }
            AnimatedVisibility(open,
                enter = expandVertically(motion.fastSpatialSpec(), expandFrom = Alignment.Top) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec(), shrinkTowards = Alignment.Top) + fadeOut(motion.fastEffectsSpec()),
            ) {
                BrinkNoteField(excerpt, stringResource(R.string.brink_ui_transcript_excerpt_2eeff6), writable,
                    MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), Modifier.padding(top = 8.dp, bottom = 4.dp),
                    onValueChange)
            }
        }
    }
}

@Composable
private fun BrinkBookmarkNotePlayback(episode: Episode?, available: Boolean, onPlayClip: () -> Unit,
    onPlayInEpisode: () -> Unit) {
    if (episode == null) return
    val feedback = LocalBrinkFeedback.current
    val surface = MaterialTheme.colorScheme.background
    val artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists)
    val fill = rememberEpisodePlayTint(episode.artwork, artworkUrl, surface) ?: MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding(),
        horizontalArrangement = Arrangement.Center) {
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onPlayClip() }, enabled = available,
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight(),
                shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape,
                    ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.brink_bookmark_note_play_clip), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = { feedback(BrinkHaptic.Press); onPlayInEpisode() }, enabled = available,
                modifier = Modifier.weight(1.2f).heightIn(min = 56.dp).fillMaxHeight(),
                colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill)),
                shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape,
                    ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.brink_bookmark_note_play_in_episode), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center)
            }
        }
    }
}
