@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun BrinkShowBookmarksSheet(show: Show, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkSheet(onDismiss, tonalElevation = 0.dp) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.brink_ui_bookmarks_96316f), style = MaterialTheme.typography.headlineSmall)
                    Text(show.title, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                IconButton(onClick = dismiss) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_close_show_bookmarks_0b3051)) }
            }
            CompositionLocalProvider(LocalBrinkPageTopInset provides 0.dp, LocalBrinkPageBottomInset provides 0.dp) {
                BrinkBookmarksScreen(state, model, {}, {}, show.id)
            }
        }
    }
}

@Composable
internal fun BrinkBookmarksScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit,
    show: (String) -> Unit, showId: String? = null, onBack: (() -> Unit)? = null) {
    var query by rememberSaveable(showId) { mutableStateOf("") }
    var notesOnly by rememberSaveable(showId) { mutableStateOf(false) }
    val sort = if (showId == null) state.librarySettings.bookmarkSortLibrary else state.librarySettings.bookmarkSortShow
    var sorting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var excerpt by rememberSaveable { mutableStateOf("") }
    val feedback = LocalBrinkFeedback.current
    val request = remember(showId, query, notesOnly, sort) { BrinkBookmarkQuery(showId, query, notesOnly, sort) }
    val writable = state.loaded && !state.restoring && !state.loadFailed
    // Cursors contain only sort keys; retain one 40-preview window however far the user browses.
    var cursors by remember(request, state.bookmarks, state.catalogVersion, writable) { mutableStateOf(listOf<BrinkBookmarkKey?>(null)) }
    val after = cursors.last()
    var retry by remember { mutableIntStateOf(0) }
    var page by remember(request, after, state.bookmarks, state.catalogVersion, writable, retry) { mutableStateOf<BrinkBookmarkPage?>(null) }
    var error by remember(request, after, state.bookmarks, state.catalogVersion, writable, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(request, after, state.bookmarks, state.catalogVersion, writable, retry) {
        if (!writable) return@LaunchedEffect
        if (request.text.isNotBlank()) delay(200)
        try { page = model.bookmarkPage(state.bookmarks, request, after) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Bookmarks could not load. Try again." }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(request, after) { listState.scrollToItem(0) }
    val entries = page?.entries.orEmpty()
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = listState, contentPadding = brinkPageContentPadding()) {
        if (onBack != null) item(key = "bookmarks-header") {
            BrinkPageHeader(stringResource(R.string.brink_ui_bookmarks_96316f),
                Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium), onBack = onBack)
        }
        item {
            Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium)) {
                BrinkPageSearchField(query, stringResource(R.string.brink_search_bookmarks)) { query = it.take(500) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    item { FilterChip(selected = !notesOnly, onClick = { feedback(BrinkHaptic.Selection); notesOnly = false }, shapes = FilterChipDefaults.shapes(), label = { Text(stringResource(R.string.brink_ui_all_a52ace)) }) }
                    item { FilterChip(selected = notesOnly, onClick = { feedback(BrinkHaptic.Selection); notesOnly = true }, shapes = FilterChipDefaults.shapes(), label = { Text(stringResource(R.string.brink_ui_with_notes_7f1c11)) }) }
                }
                Box {
                    ActionIcon(Icons.Default.Sort, "Sort bookmarks: ${sort.label}") { sorting = true }
                    DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                        BrinkBookmarkSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) }, onClick = {
                                feedback(BrinkHaptic.Selection); sorting = false
                                model.updateLibrarySettings { if (showId == null) it.copy(bookmarkSortLibrary = option) else it.copy(bookmarkSortShow = option) }
                            }, trailingIcon = { if (sort == option) Icon(Icons.Default.Check, null) })
                        }
                    }
                }
            }
        }
        item {
            Text(page?.let { "${it.total} saved moments · ${sort.label}" } ?: "Saved moments",
                Modifier.padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium), style = MaterialTheme.typography.labelLarge)
        }
        items(entries, key = { it.key }) { entry ->
            val bookmark = entry.bookmark
            val episode = entry.episode
            val position = bookmarkPlaybackTimeMs(bookmark.positionMs)
            Column(Modifier.padding(bottom = BrinkSpacing.large)) {
                if (episode != null) EpisodeRow(episode, state,
                    { model.play(episode, position) }, { show(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model,
                    primaryPlayLabel = "Play from ${timestamp(position)}")
                else ListItem(content = { Text(stringResource(R.string.brink_ui_saved_moment_e55f78)) }, supportingContent = { Text(stringResource(R.string.brink_ui_episode_unavailable_in_this_library_your_timestamp_adbfbf)) },
                    leadingContent = { Icon(Icons.Default.Bookmark, null) })
                Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    Text("Saved at ${timestamp(position)}", style = MaterialTheme.typography.labelLarge)
                    if (bookmark.note.isNotBlank()) Text(bookmark.note, style = MaterialTheme.typography.bodyMedium, maxLines = 6)
                    if (bookmark.excerpt.isNotBlank()) Text("“${bookmark.excerpt}”", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4)
                    BrinkIconActionGroup(listOf(
                        BrinkIconAction(Icons.Default.Share, "Share bookmark at ${timestamp(bookmark.positionMs)}", writable && BrinkBookmarkSharing.canShare(episode)) {
                            feedback(BrinkHaptic.Press); episode?.let { model.shareBookmark(it, bookmark) }
                        },
                        BrinkIconAction(Icons.Default.EditNote, "Edit bookmark note and excerpt", writable) {
                            feedback(BrinkHaptic.Press); editing = bookmark; note = bookmark.note; excerpt = bookmark.excerpt
                        },
                        BrinkIconAction(Icons.Default.DeleteOutline, "Delete bookmark at ${timestamp(bookmark.positionMs)}", writable) {
                            feedback(BrinkHaptic.Confirm); model.removeBookmark(bookmark)
                        }))
                }
            }
        }
        item {
            when {
                state.restoring -> Text(stringResource(R.string.brink_ui_restoring_your_library_3400af), Modifier.padding(BrinkSpacing.large))
                state.loadFailed -> Text(stringResource(R.string.brink_ui_your_library_could_not_load_your_saved_moments_are_19d9bb), Modifier.padding(BrinkSpacing.large))
                error != null -> Column(Modifier.padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    Text(error.orEmpty()); TextButton(onClick = { retry++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                }
                page == null -> Box(Modifier.fillMaxWidth().padding(BrinkSpacing.gutter), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                entries.isEmpty() -> EmptyCollection(stringResource(R.string.brink_ui_no_matching_bookmarks_aaf651),
                    if (query.isNotBlank() || notesOnly) "Try another episode, note, excerpt or filter."
                    else "Save a moment from the player to return to its exact timestamp.", Icons.Default.BookmarkBorder)
            }
        }
        if (cursors.size > 1 || page?.next != null) item {
            Column(Modifier.fillMaxWidth().padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Text("Page ${cursors.size}", style = MaterialTheme.typography.labelMedium)
                ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); cursors = cursors.dropLast(1) }, label = "Previous",
                        weight = 1f, enabled = cursors.size > 1 && page != null)
                    clickableItem(onClick = { page?.next?.let { feedback(BrinkHaptic.Press); cursors = cursors + it } },
                        label = "Next", weight = 1f, enabled = page?.next != null)
                }
            }
        }
    }
    editing?.let { bookmark ->
        BrinkAlertDialog(onDismissRequest = { editing = null }, title = { Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                OutlinedTextField(value = note, onValueChange = { note = it.take(20_000) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.brink_ui_what_stood_out_5803f2)) }, maxLines = 5)
                OutlinedTextField(value = excerpt, onValueChange = { excerpt = it.take(20_000) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.brink_ui_transcript_excerpt_2eeff6)) }, maxLines = 5)
            } },
            confirmButton = { TextButton(enabled = writable && bookmark in state.bookmarks, onClick = {
                feedback(BrinkHaptic.Confirm); model.editBookmark(bookmark, note, excerpt); editing = null
            }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
            dismissButton = { TextButton(onClick = { feedback(BrinkHaptic.Press); editing = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}
