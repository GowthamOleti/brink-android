@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs

@Composable
internal fun BrinkPlayerBookmarkSheet(
    episode: Episode,
    state: BrinkState,
    model: BrinkViewModel,
    playerContext: Boolean = true,
    onDismiss: () -> Unit,
) {
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        val feedback = LocalBrinkFeedback.current
        val sort = if (playerContext) state.librarySettings.bookmarkSortPlayer else state.librarySettings.bookmarkSortEpisode
        val entries = remember(episode.id, state.bookmarks, sort) {
            val matching = state.bookmarks.withIndex().filter { it.value.episodeId == episode.id }
            when (sort) {
                BrinkBookmarkSort.Timestamp, BrinkBookmarkSort.Episode -> matching.sortedBy { it.value.positionMs }
                BrinkBookmarkSort.Newest -> matching.asReversed()
                BrinkBookmarkSort.Oldest -> matching
            }
        }
        val writable = state.loaded && !state.restoring && !state.loadFailed
        val playbackAvailable = state.connected && writable
        val canAdd = playbackAvailable && state.current?.id == episode.id
        var saving by remember(episode.id) { mutableStateOf(false) }
        var saveFailed by remember(episode.id) { mutableStateOf(false) }
        var savedPosition by remember(episode.id) { mutableStateOf<Long?>(null) }
        var editing by remember(episode.id) { mutableStateOf<Bookmark?>(null) }
        var deleting by remember(episode.id) { mutableStateOf<Bookmark?>(null) }
        var moving by remember(episode.id) { mutableStateOf<Bookmark?>(null) }
        val saved = savedPosition?.let { position -> entries.firstOrNull { it.value.positionMs == position }?.value }
        val fillsHeight = LocalBrinkFoldingFeature.current != null || brinkWindowSizeDp().height < 480
        BrinkSheet(onDismiss, tonalElevation = 0.dp) { dismiss ->
            Column(Modifier.fillMaxWidth().fillMaxHeight(if (fillsHeight) 1f else .88f), horizontalAlignment = Alignment.CenterHorizontally) {
                BrinkSheetHeader(stringResource(R.string.brink_ui_bookmarks_96316f), dismiss, headerIcon = BrinkSymbols.BookmarkBorder)
                LazyColumn(
                    Modifier.brinkReadableWidth(640.dp),
                    contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space300),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                ) {
                    item(key = "header") {
                        BrinkBookmarkEpisodeContext(episode, Modifier.padding(vertical = BrinkSpacing.space50))
                    }
                    if (canAdd) item(key = "capture") {
                        BrinkBookmarkCapture(saving, saveFailed, saved, onAdd = {
                            feedback(BrinkHaptic.Press)
                            saving = true
                            saveFailed = false
                            savedPosition = null
                            model.bookmark(episode.id) { bookmark ->
                                saving = false
                                saveFailed = bookmark == null
                                savedPosition = bookmark?.positionMs
                                if (bookmark != null) {
                                    feedback(BrinkHaptic.Confirm)
                                    if (state.playbackSettings.bookmarkConfirmationSound) BrinkBookmarkChime.play()
                                }
                            }
                        }, onNote = { editing = it })
                    }
                    when {
                        state.restoring -> item { Text(stringResource(R.string.brink_ui_restoring_your_library_3400af)) }
                        state.loadFailed -> item { Text(stringResource(R.string.brink_ui_your_library_could_not_load_your_saved_moments_are_19d9bb)) }
                        !state.loaded -> item(key = "bookmarks-loading") {
                            BrinkRowSkeletons(artworkSize = 0.dp, rowHeight = 80.dp, trailing = true, horizontal = 0.dp)
                        }
                        entries.isEmpty() -> item {
                            EmptyCollection(
                                stringResource(R.string.brink_empty_bookmarks),
                                stringResource(if (canAdd) R.string.brink_ui_add_a_bookmark_to_return_to_its_exact_timestamp_or_888ca0
                                    else R.string.brink_empty_bookmarks_support),
                                icon = Icons.Default.BookmarkBorder,
                                compact = true,
                            )
                        }
                        else -> item(key = "sort") {
                            BrinkBookmarkListHeading(entries.size, sort) { option ->
                                model.updateLibrarySettings {
                                    if (playerContext) it.copy(bookmarkSortPlayer = option) else it.copy(bookmarkSortEpisode = option)
                                }
                            }
                        }
                    }
                    if (writable) items(entries, key = { "${it.index}:${it.value.positionMs}" }) { entry ->
                        val bookmark = entry.value
                        BrinkBookmarkCard(bookmark, episode, playbackAvailable, writable,
                            onPlay = { position -> model.play(episode, position); dismiss() },
                            onEdit = { editing = bookmark },
                            onDelete = { deleting = bookmark },
                            onShare = { model.shareBookmark(episode, bookmark) },
                            modifier = Modifier.brinkAnimateItem(this),
                        )
                    }
                }
            }

            editing?.let { bookmark ->
                val position = bookmarkPlaybackTimeMs(bookmark.positionMs)
                BrinkBookmarkNoteSheet(bookmark, state.bookmarks, episode, writable, playbackAvailable,
                    onSave = { original, note, excerpt -> model.editBookmark(original, note, excerpt) },
                    onPlayClip = { model.previewClip(episode, position, position + BRINK_BOOKMARK_CLIP_MS) },
                    onPlayInEpisode = { model.play(episode, position); dismiss() },
                    onShare = if (BrinkBookmarkSharing.canShare(episode)) ({ latest -> model.shareBookmark(episode, latest) }) else null,
                    onMove = { latest -> moving = latest },
                    onDelete = { latest -> deleting = latest },
                    onDismiss = { editing = null },
                    extras = remember(episode.id, position) { model.bookmarkNoteExtras(episode, position) })
            }
            deleting?.let { bookmark ->
                BrinkBookmarkDeleteDialog(bookmark, writable && bookmark in state.bookmarks,
                    onDismiss = { deleting = null }, onDelete = {
                        model.removeBookmark(bookmark)
                        deleting = null
                        // Deleted from its note sheet: the sheet has nothing left to show.
                        if (editing?.sameMoment(bookmark) == true) editing = null
                    })
            }
            moving?.let { bookmark ->
                BrinkBookmarkFolderPicker(bookmark, state.bookmarkFolders, model, writable, onDismiss = { moving = null })
            }
        }
    }
}

@Composable
private fun BrinkBookmarkCapture(saving: Boolean, failed: Boolean, saved: Bookmark?, onAdd: () -> Unit, onNote: (Bookmark) -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space50), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            BrinkBookmarkCaptureButton(saving, onAdd)
            if (failed) {
                Text(stringResource(R.string.brink_onboarding_error),
                    Modifier.padding(BrinkSpacing.space50).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (saved != null) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.padding(horizontal = BrinkSpacing.space50), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        Icon(Icons.Default.Check, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.brink_label_saved_at, timestamp(bookmarkPlaybackTimeMs(saved.positionMs))),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelLarge)
                    }
                    TextButton(onClick = { onNote(saved) }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Default.EditNote, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2))
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkBookmarkCaptureButton(saving: Boolean, onAdd: () -> Unit) {
    val position = LocalBrinkPlaybackPosition.current
    val seconds by remember(position) { derivedStateOf { position.value / 1000 } }
    Button(onClick = onAdd, enabled = !saving, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        if (saving) CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), strokeWidth = 2.dp, color = LocalContentColor.current)
        else Icon(Icons.Default.BookmarkAdd, null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.brink_label_add_at, timestamp(seconds * 1000)))
    }
}
