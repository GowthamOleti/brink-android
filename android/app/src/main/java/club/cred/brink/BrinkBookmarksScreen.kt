@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.PocketBookmarkEntry
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.lang.ref.WeakReference

private data class BrinkBookmarkScrollIndex(
    val query: BrinkBookmarkQuery,
    val bookmarks: WeakReference<List<Bookmark>>,
    val indices: IntArray,
    val folderVersion: Long,
)

/** The episode previews the bookmark rows last showed, so reopening the page builds real rows in its first frame. */
private class BrinkBookmarkPreviewPages(
    val bookmarks: WeakReference<List<Bookmark>>,
    val order: IntArray,
    val catalog: Long,
    val pages: Map<Int, Map<String, Episode?>>,
)

/** Rows of about one screen, plus the half page the row loader reads ahead. */
private const val FIRST_SCREEN_ROWS = 10

/**
 * Reads the previews of the rows [order] shows first, reusing any [shown] already holds, and leaves them where the
 * page looks when it applies [order]. A failed read is left to the row loader, which offers Retry.
 */
private suspend fun seedBookmarkPreviews(
    model: BrinkViewModel,
    bookmarks: List<Bookmark>,
    order: IntArray,
    catalog: Long,
    firstVisibleItem: Int,
    pageSize: Int,
    shown: Map<Int, Map<String, Episode?>>,
    memoryKey: String,
) {
    if (order.isEmpty()) return
    // The first lazy item is the page's header and search controls.
    val first = (firstVisibleItem - 1).coerceIn(0, order.lastIndex)
    val through = (first + FIRST_SCREEN_ROWS + pageSize / 2).coerceAtMost(order.lastIndex)
    // Page 0 too: the header's artwork comes from it, so scrolling back up never grows the header.
    val wanted = (listOf(0) + (first / pageSize..through / pageSize)).distinct().associateWith { page ->
        (page * pageSize until minOf(page * pageSize + pageSize, order.size)).map { bookmarks[order[it]].episodeId }.distinct()
    }
    val known = HashMap<String, Episode?>()
    shown.values.forEach(known::putAll)
    val missing = wanted.values.flatten().filterNot(known::containsKey).distinct()
    try {
        if (missing.isNotEmpty()) known.putAll(model.bookmarkPreviews(missing))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return
    }
    BrinkPageMemory.remember(memoryKey, BrinkBookmarkPreviewPages(WeakReference(bookmarks), order, catalog,
        wanted.mapValues { (_, ids) -> ids.associateWith { known[it] } }))
}

@Composable
internal fun BrinkShowBookmarksPage(
    show: Show,
    state: BrinkState,
    model: BrinkViewModel,
    openEpisode: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkFullScreen(onDismiss) { dismiss ->
            BrinkBookmarksScreen(state, model, openEpisode = { id -> onDismiss(); openEpisode(id) },
                show = show, onClose = dismiss, onPlay = dismiss)
        }
    }
}

@Composable
internal fun BrinkBookmarksScreen(
    state: BrinkState,
    model: BrinkViewModel,
    openEpisode: (String) -> Unit,
    openShow: ((String) -> Unit)? = null,
    show: Show? = null,
    onClose: (() -> Unit)? = null,
    onPlay: () -> Unit = {},
) {
    val showId = show?.id
    var query by rememberSaveable(showId) { mutableStateOf("") }
    var notesOnly by rememberSaveable(showId) { mutableStateOf(false) }
    var searchOpen by rememberSaveable(showId) { mutableStateOf(false) }
    var focusSearch by remember(showId) { mutableStateOf(false) }
    var menu by remember(showId) { mutableStateOf(false) }
    var choosingSort by rememberSaveable(showId) { mutableStateOf(false) }
    val sort = if (showId == null) state.librarySettings.bookmarkSortLibrary else state.librarySettings.bookmarkSortShow
    var activeBookmark by remember(showId) { mutableStateOf<Bookmark?>(null) }
    var editing by remember(showId) { mutableStateOf<PocketBookmarkEntry?>(null) }
    var deleting by remember(showId) { mutableStateOf<Bookmark?>(null) }
    var selectedFolderId by rememberSaveable(showId) { mutableStateOf<String?>(null) }
    var folderEditor by remember(showId) { mutableStateOf(false) }
    var renamingFolder by remember(showId) { mutableStateOf<BrinkBookmarkFolder?>(null) }
    var deletingFolder by remember(showId) { mutableStateOf<BrinkBookmarkFolder?>(null) }
    var moving by remember(showId) { mutableStateOf<Bookmark?>(null) }
    val selectedFolder = state.bookmarkFolders.firstOrNull { it.id == selectedFolderId }
    val folderVersion = if (selectedFolder != null) state.bookmarkFoldersVersion else 0L
    val feedback = LocalBrinkFeedback.current
    val request = remember(showId, query, notesOnly, sort, selectedFolder?.id) {
        BrinkBookmarkQuery(showId, query, notesOnly, sort, selectedFolder?.id)
    }
    val writable = state.loaded && !state.restoring && !state.loadFailed

    val listState = rememberLazyListState()
    val sourceBookmarks = state.bookmarks
    val catalogRevision = state.catalogVersion
    val cacheKey = BrinkPageMemory.key("bookmark-index:$showId")
    var retry by remember { mutableIntStateOf(0) }
    var index by remember(request, writable, cacheKey) {
        val cached = BrinkPageMemory.get<BrinkBookmarkScrollIndex>(cacheKey)
        mutableStateOf(cached?.takeIf {
            writable && it.query == request && it.bookmarks.get() === sourceBookmarks && it.folderVersion == folderVersion
        }?.let { sourceBookmarks to it.indices })
    }
    var indexError by remember { mutableStateOf(false) }
    var previousRequest by remember { mutableStateOf(request) }
    val previewMemory = BrinkPageMemory.key("bookmark-previews:$showId")
    val pageSize = BrinkEpisodePaging.PAGE_SIZE
    val bookmarks = index?.first.orEmpty()
    val order = index?.second
    val pages = remember(order, catalogRevision, cacheKey) {
        mutableStateMapOf<Int, Map<String, Episode?>>().apply {
            val saved = BrinkPageMemory.get<BrinkBookmarkPreviewPages>(previewMemory)
            if (order != null && saved != null && saved.catalog == catalogRevision && saved.bookmarks.get() === bookmarks &&
                saved.order.contentEquals(order)) putAll(saved.pages)
        }
    }
    var previewError by remember(order, catalogRevision) { mutableStateOf(false) }
    val firstPreviews = pages[0]
    val heroArtwork = remember(order, firstPreviews) {
        if (order == null || firstPreviews == null) emptyList()
        else order.asSequence().take(pageSize).mapNotNull { firstPreviews[bookmarks[it].episodeId] }
            .distinctBy { it.id }.take(8).toList()
    }
    LaunchedEffect(request, sourceBookmarks, catalogRevision, writable, retry, cacheKey, folderVersion) {
        if (previousRequest != request) {
            previousRequest = request
            listState.scrollToItem(0)
        }
        indexError = false
        if (!writable) return@LaunchedEffect
        if (request.text.isNotBlank()) delay(200)
        try {
            val result = model.bookmarkIndex(sourceBookmarks, request)
            // An unchanged order keeps its array: a new one restarted the row previews, so every open drew the
            // rows as skeletons, then again with the same episodes.
            val shown = index
            if (shown == null || shown.first !== sourceBookmarks || !shown.second.contentEquals(result)) {
                // A new order comes with the previews of the rows it shows first. Without them an open after the
                // app had been in the background went loading rows, skeleton rows, then bookmarks, and each step
                // rebuilt every visible row while the page was sliding in. Edits reuse the previews on screen.
                seedBookmarkPreviews(model, sourceBookmarks, result, catalogRevision, listState.firstVisibleItemIndex,
                    pageSize, pages, previewMemory)
                index = sourceBookmarks to result
            }
            // Cache compact sort results without keeping another snapshot of the saved notes alive.
            if (result.size <= 10_000) BrinkPageMemory.remember(cacheKey,
                BrinkBookmarkScrollIndex(request, WeakReference(sourceBookmarks), result, folderVersion))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            indexError = true
        }
    }
    LaunchedEffect(bookmarks, order, catalogRevision, cacheKey, retry, writable) {
        if (order == null || order.isEmpty() || !writable) return@LaunchedEffect
        snapshotFlow {
            val items = listState.layoutInfo.visibleItemsInfo
            // The first lazy item is the page's header and search controls.
            val first = ((items.firstOrNull()?.index ?: 1) - 1).coerceIn(0, order.lastIndex)
            val last = ((items.lastOrNull()?.index ?: 1) - 1).coerceIn(first, order.lastIndex)
            val through = (last + pageSize / 2).coerceAtMost(order.lastIndex)
            (first / pageSize)..(through / pageSize)
        }.collectLatest { visible ->
            val retained = (visible.first - 1)..visible.last
            // Page 0 stays: it holds the header's artwork (a page of previews, no rich bodies).
            pages.keys.toList().filterNot { it in retained || it == 0 }.forEach(pages::remove)
            previewError = false
            try {
                for (page in visible) if (page !in pages) {
                    val start = page * pageSize
                    val ids = (start until minOf(start + pageSize, order.size))
                        .map { bookmarks[order[it]].episodeId }.distinct()
                    pages[page] = model.bookmarkPreviews(ids)
                }
                // Only the retained pages (a few previews each, no rich bodies) are kept for the next visit.
                BrinkPageMemory.remember(previewMemory,
                    BrinkBookmarkPreviewPages(WeakReference(bookmarks), order, catalogRevision, pages.toMap()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                previewError = true
            }
        }
    }
    fun sortBy(option: BrinkBookmarkSort) {
        model.updateLibrarySettings {
            if (showId == null) it.copy(bookmarkSortLibrary = option) else it.copy(bookmarkSortShow = option)
        }
    }

    val options: @Composable RowScope.() -> Unit = {
        if (writable && (state.bookmarks.isNotEmpty() || searchOpen || notesOnly || selectedFolder != null)) {
            BrinkCollectionMenu(stringResource(R.string.brink_bookmark_options), menu, { menu = it }) {
                if (show != null) {
                    DropdownMenuItem(text = {
                        Text(stringResource(if (searchOpen) R.string.brink_queue_hide_search else R.string.brink_ui_search_49c266))
                    }, leadingIcon = { Icon(BrinkSymbols.Search, null) }, onClick = {
                        menu = false
                        searchOpen = !searchOpen
                        focusSearch = searchOpen
                        if (!searchOpen) query = ""
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_with_notes_7f1c11)) },
                        leadingIcon = { Icon(BrinkSymbols.Notes, null) },
                        trailingIcon = { Checkbox(notesOnly, onCheckedChange = null) },
                        onClick = { feedback(BrinkHaptic.Selection); menu = false; notesOnly = !notesOnly })
                }
                if (show == null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_with_notes_7f1c11)) },
                    leadingIcon = { Icon(BrinkSymbols.Notes, null) },
                    trailingIcon = { Checkbox(notesOnly, onCheckedChange = null) },
                    onClick = { feedback(BrinkHaptic.Selection); menu = false; notesOnly = !notesOnly })
                if (selectedFolder != null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_edit_folder)) },
                        leadingIcon = { Icon(BrinkSymbols.Edit, null) },
                        onClick = { menu = false; renamingFolder = selectedFolder; folderEditor = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) },
                        leadingIcon = { Icon(BrinkSymbols.DeleteOutline, null) },
                        onClick = { menu = false; deletingFolder = selectedFolder })
                    HorizontalDivider()
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_sort)) },
                    leadingIcon = { Icon(BrinkSymbols.Sort, null) },
                    onClick = { menu = false; choosingSort = true })
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val stackActions = maxWidth < 336.dp || LocalDensity.current.fontScale >= 1.4f
        LazyColumn(
            Modifier.brinkReadableWidth(640.dp),
            state = listState,
            contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (show == null) BrinkSpacing.space50 else BrinkSpacing.space100),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    val title = stringResource(R.string.brink_ui_bookmarks_96316f)
                    if (onClose != null) BrinkDetailTopBar(title, onClose, edgePadding = 0.dp, actions = options)
                    else BrinkCollectionToolbar(title, onClose = null, actions = options)
                    if (show != null) Text(show.title, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (writable && (show == null || searchOpen)) {
                        BrinkCollectionSearch(query, stringResource(R.string.brink_search_bookmarks), focusSearch,
                            { focusSearch = false }) { query = it.take(500) }
                    }
                    // The same expressive header as Liked and Downloads, on the Bookmarks card's own cookie shape.
                    // It waits for its artwork so it arrives with the rows instead of jumping in after them.
                    if (show == null && writable && query.isBlank() && heroArtwork.isNotEmpty()) {
                        val count = state.bookmarks.size
                        BrinkCollectionHero(
                            title = title,
                            category = stringResource(R.string.brink_collection_saved_moments),
                            summary = pluralStringResource(R.plurals.brink_shortcut_moments, count, count),
                            artwork = heroArtwork,
                            icon = BrinkLibraryCollection.Bookmarks.icon,
                            playLabel = "",
                            enabled = false,
                            onPlay = null,
                            onPlayLater = null,
                            backdrop = BrinkLibraryCollection.Bookmarks.shape,
                            // The lavender of the Bookmarks card in Library, so the shape reads behind the covers.
                            backdropColor = brinkPastelPair(BrinkLibraryCollection.Bookmarks.accent).first,
                            coverSide = 116.dp,
                        )
                    }
                    if (show == null && writable) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                            LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                                verticalAlignment = Alignment.CenterVertically) {
                                item(key = "all-bookmarks") {
                                    BrinkFilterPill(selectedFolder == null, { selectedFolderId = null },
                                        label = { Text(stringResource(R.string.brink_ui_all_a52ace)) })
                                }
                                items(state.bookmarkFolders, key = { "bookmark-folder:${it.id}" }) { folder ->
                                    BrinkFilterPill(selectedFolder?.id == folder.id, { selectedFolderId = folder.id },
                                        modifier = Modifier.widthIn(max = 240.dp),
                                        label = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                                }
                            }
                            ActionIcon(BrinkSymbols.CreateNewFolder, stringResource(R.string.brink_ui_new_folder_cf28f4)) {
                                renamingFolder = null
                                folderEditor = true
                            }
                        }
                    }
                    if (notesOnly && writable) InputChip(selected = true, onClick = { notesOnly = false },
                        shapes = InputChipDefaults.shapes(), label = { Text(stringResource(R.string.brink_ui_with_notes_7f1c11)) },
                        trailingIcon = { Icon(BrinkSymbols.Close, stringResource(R.string.brink_empty_clear_filters),
                            Modifier.size(InputChipDefaults.IconSize)) })
                }
            }
            when {
                state.restoring -> item { Text(stringResource(R.string.brink_ui_restoring_your_library_3400af)) }
                state.loadFailed -> item { Text(stringResource(R.string.brink_ui_your_library_could_not_load_your_saved_moments_are_19d9bb)) }
                indexError -> item(key = "bookmarks-index-error") {
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        Text(stringResource(R.string.brink_onboarding_error))
                        TextButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                    }
                }
                order == null -> item(key = "bookmarks-loading") {
                    BrinkRowSkeletons(artworkSize = 44.dp, rowHeight = 80.dp, trailing = true, horizontal = 0.dp)
                }
                order.isEmpty() && (query.isNotBlank() || notesOnly) -> item {
                    EmptyCollection(stringResource(R.string.brink_ui_no_matching_bookmarks_aaf651),
                        stringResource(R.string.brink_empty_bookmarks_search_support), BrinkSymbols.Search,
                        BrinkEmptyStyle.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(if (notesOnly) R.string.brink_empty_clear_filters else R.string.brink_ui_clear_search_3b7ea5)) {
                            query = ""
                            notesOnly = false
                        }
                    }
                }
                order.isEmpty() && selectedFolder != null -> item {
                    EmptyCollection(stringResource(R.string.brink_bookmark_folder_empty),
                        stringResource(R.string.brink_bookmark_folder_empty_support), BrinkSymbols.Folder, centerInList = true)
                }
                order.isEmpty() -> item {
                    EmptyCollection(stringResource(R.string.brink_empty_bookmarks),
                        stringResource(R.string.brink_empty_bookmarks_support), BrinkSymbols.BookmarkBorder, centerInList = true)
                }
                else -> {
                    items(order.size, key = { result ->
                        val source = order[result]
                        val bookmark = bookmarks[source]
                        "$source:${bookmark.episodeId}:${bookmark.positionMs}"
                    }, contentType = { "bookmark" }) { result ->
                        val source = order[result]
                        val bookmark = bookmarks[source]
                        val previews = pages[result / pageSize]
                        if (previews == null) {
                            if (previewError) {
                                TextButton(onClick = { retry++ }, modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp), shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.brink_ui_retry_942087))
                                }
                            } else BrinkSkeletonRow(artworkSize = 44.dp, rowHeight = 68.dp, trailing = true, horizontal = 0.dp)
                            return@items
                        }
                        val episode = previews[bookmark.episodeId]
                        val entry = PocketBookmarkEntry(source, bookmark, episode)
                        val playBookmark: (Long) -> Unit = { position ->
                            if (episode != null) {
                                activeBookmark = bookmark
                                model.play(episode, position, source = BrinkAutoPlaySource.None)
                                onPlay()
                            }
                        }
                        val shareBookmark = { if (episode != null) model.shareBookmark(episode, bookmark) }
                        val openDetails = episode?.let { { openEpisode(it.id) } }
                        val openPodcast = if (openShow != null && episode != null) ({ openShow(episode.showId) }) else null
                        val playing = episode != null && activeBookmark == bookmark && state.current?.id == episode.id &&
                            (state.playing || state.buffering)
                        BrinkLibraryBookmarkRow(
                            bookmark, episode, state.connected && writable, writable, playing, stackActions,
                            onPlay = { if (playing) model.togglePlayback() else playBookmark(bookmarkPlaybackTimeMs(bookmark.positionMs)) },
                            onOpen = { editing = entry },
                            onDelete = { deleting = bookmark },
                            onMove = { moving = bookmark },
                            onShare = shareBookmark,
                            onOpenEpisode = openDetails,
                            onOpenShow = openPodcast,
                            modifier = brinkAnimateItem(),
                        )
                    }
                }
            }
        }
    }

    if (folderEditor) {
        val folder = renamingFolder
        BrinkBookmarkFolderNameDialog(folder, onDismiss = { folderEditor = false }) { name, done ->
            if (folder != null) model.renameBookmarkFolder(folder.id, name, done)
            else model.createBookmarkFolder(name) { created ->
                if (created != null) selectedFolderId = created.id
                done(created != null)
            }
        }
    }
    deletingFolder?.let { folder ->
        BrinkAlertDialog(onDismissRequest = { deletingFolder = null },
            title = { Text(stringResource(R.string.brink_label_delete, folder.name)) },
            text = { Text(stringResource(R.string.brink_bookmark_folder_delete_support)) },
            confirmButton = {
                TextButton(enabled = writable, onClick = {
                    deletingFolder = null
                    model.deleteBookmarkFolder(folder.id)
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) }
            },
            dismissButton = {
                TextButton(onClick = { deletingFolder = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
            },
        )
    }
    moving?.let { bookmark ->
        BrinkBookmarkFolderPicker(bookmark, state.bookmarkFolders, model, writable, onDismiss = { moving = null })
    }

    if (choosingSort) BrinkAlertDialog(
        onDismissRequest = { choosingSort = false },
        title = { Text(stringResource(R.string.brink_label_sort)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                BrinkBookmarkSort.entries.forEach { option ->
                    ListItem(onClick = {
                        choosingSort = false
                        if (option != sort) {
                            feedback(BrinkHaptic.Selection)
                            sortBy(option)
                        }
                    }, selected = option == sort, content = { Text(brinkUiLabel(option.label)) },
                        leadingContent = { RadioButton(option == sort, onClick = null) })
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosingSort = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
    )
    editing?.let { entry ->
        val bookmark = entry.bookmark
        val episode = entry.episode
        val position = bookmarkPlaybackTimeMs(bookmark.positionMs)
        // The sheet follows the saved row in state.bookmarks and hands back the row as it last wrote it.
        BrinkBookmarkNoteSheet(bookmark, state.bookmarks, episode, writable,
            playbackAvailable = state.connected && writable && episode != null,
            onSave = { original, note, excerpt -> model.editBookmark(original, note, excerpt) },
            onPlayClip = { if (episode != null) model.previewClip(episode, position, position + BRINK_BOOKMARK_CLIP_MS) },
            onPlayInEpisode = { latest ->
                if (episode != null) {
                    activeBookmark = latest
                    model.play(episode, position, source = BrinkAutoPlaySource.None)
                    onPlay()
                }
            },
            onShare = if (episode != null && BrinkBookmarkSharing.canShare(episode)) ({ latest -> model.shareBookmark(episode, latest) }) else null,
            onMove = { latest -> moving = latest },
            onDelete = { latest -> deleting = latest },
            onDismiss = { editing = null })
    }
    deleting?.let { bookmark ->
        BrinkBookmarkDeleteDialog(bookmark, writable && bookmark in state.bookmarks,
            onDismiss = { deleting = null }, onDelete = {
                model.removeBookmark(bookmark)
                deleting = null
                // Deleted from its note sheet: the sheet has nothing left to show. Its copy may predate an edit.
                if (editing?.bookmark?.sameMoment(bookmark) == true) editing = null
            })
    }
}

@Composable
private fun BrinkLibraryBookmarkRow(
    bookmark: Bookmark,
    episode: Episode?,
    playbackAvailable: Boolean,
    writable: Boolean,
    playing: Boolean,
    stackActions: Boolean,
    onPlay: () -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onMove: () -> Unit,
    onShare: () -> Unit,
    onOpenEpisode: (() -> Unit)?,
    onOpenShow: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val shareAvailable = remember(episode) { BrinkBookmarkSharing.canShare(episode) }
    val time = timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))
    val detailsLabel = stringResource(R.string.brink_ui_bookmark_note_cefaf2)
    val playbackLabel = if (playing) stringResource(R.string.brink_bookmark_pause) else stringResource(R.string.brink_episode_play_from, time)
    val shareLabel = stringResource(R.string.brink_ui_share_29887a)
    val deleteLabel = stringResource(R.string.brink_ui_delete_e2d0a5)
    val moveLabel = stringResource(R.string.brink_bookmark_move_to_folder)
    val artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) }.orEmpty()
    val card = MaterialTheme.colorScheme.surfaceContainerLow
    val playFill = episode?.let { rememberEpisodePlayTint(it.artwork, artworkUrl, card) }
        ?: MaterialTheme.colorScheme.primary
    val details: @Composable (Modifier) -> Unit = { width ->
        Row(
            width.heightIn(min = 48.dp).brinkContextClick(writable) { feedback(BrinkHaptic.Selection); menu = true }.combinedClickable(
                enabled = writable, role = Role.Button, onClickLabel = detailsLabel,
                onLongClickLabel = stringResource(R.string.brink_bookmark_options),
                onLongClick = { feedback(BrinkHaptic.Selection); menu = true },
                onClick = { feedback(BrinkHaptic.Press); onOpen() },
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        ) {
            val decodeSize = with(LocalDensity.current) { 44.dp.roundToPx().coerceIn(1, 176) }
            Cover(episode?.artwork ?: 0, size = 44.dp, cornerRadius = 10.dp,
                artworkUrl = artworkUrl, decodeSizePx = decodeSize, sampleColorsFromImage = episode != null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(episode?.title ?: stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (episode != null && episode.showTitle.isNotBlank()) {
                    Text(episode.showTitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val preview = bookmark.note.ifBlank { bookmark.excerpt }
                if (preview.isNotBlank()) Text(preview,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val playback: @Composable () -> Unit = {
        if (episode != null) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            Button(
                onClick = { feedback(BrinkHaptic.Press); onPlay() },
                enabled = playbackAvailable,
                shapes = ButtonDefaults.shapes(shape = rememberBrinkPlayPauseShape(playing, pressed, 48.dp)),
                interactionSource = interaction,
                colors = ButtonDefaults.buttonColors(containerColor = playFill, contentColor = BrinkArtworkTones.ink(playFill)),
                contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, playbackLabel, Modifier.size(20.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(time, maxLines = 1)
            }
        } else Text(time, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // A card per moment, as Liked and Downloads show their episodes; the swipe actions stay inside its shape.
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = card) { Box {
        BrinkEpisodeSwipe(
            enabled = writable,
            episodeId = bookmark.episodeId,
            epoch = BrinkStorage.restoreEpoch(),
            leading = if (shareAvailable) listOf(BrinkSwipeAction(shareLabel, BrinkSymbols.Share, run = onShare)) else emptyList(),
            trailing = listOf(BrinkSwipeAction(deleteLabel, BrinkSymbols.DeleteOutline, run = onDelete),
                BrinkSwipeAction(moveLabel, BrinkSymbols.Folder, run = onMove)),
            containerColor = card,
        ) {
            if (stackActions) Column(Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space125)) {
                details(Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.End)) { playback() }
            } else Row(Modifier.padding(start = BrinkSpacing.space150, end = BrinkSpacing.space125, top = BrinkSpacing.space125, bottom = BrinkSpacing.space125),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                details(Modifier.weight(1f))
                playback()
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text(detailsLabel) }, onClick = { menu = false; onOpen() })
            if (onOpenEpisode != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_episode_details_8476bd)) },
                onClick = { menu = false; onOpenEpisode() })
            if (onOpenShow != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) },
                onClick = { menu = false; onOpenShow() })
            if (shareAvailable) DropdownMenuItem(text = { Text(shareLabel) }, onClick = { menu = false; onShare() })
            DropdownMenuItem(text = { Text(moveLabel) }, leadingIcon = { Icon(BrinkSymbols.Folder, null) },
                onClick = { menu = false; onMove() })
            DropdownMenuItem(text = { Text(deleteLabel) }, onClick = { menu = false; onDelete() })
        }
    } }
}
