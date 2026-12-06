@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.content.ClipData
import android.content.ClipDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.text.Collator

private const val PLAYLIST_DRAG_TYPE = "application/vnd.brink.playlist"

private data class PlaylistFolder(
    val key: String,
    val title: String,
    val episodeIds: List<String>? = null,
    val smartRules: BrinkSmartRules? = null,
)

private enum class SmartPlaylistTemplate(val title: Int, val icon: ImageVector, val template: BrinkSmartPlaylistDefaults.Template) {
    NewReleases(R.string.brink_collection_new_releases, BrinkSymbols.AutoAwesome, BrinkSmartPlaylistDefaults.Template.NewReleases),
    InProgress(R.string.brink_ui_in_progress_c1f88e, BrinkSymbols.PlayCircle, BrinkSmartPlaylistDefaults.Template.InProgress),
    Liked(R.string.brink_collection_liked_episodes, BrinkSymbols.Favorite, BrinkSmartPlaylistDefaults.Template.Liked);
    val rules: BrinkSmartRules get() = template.rules
}

@Composable
internal fun BrinkPlaylistGrid(
    state: BrinkState,
    model: BrinkViewModel,
    writable: Boolean,
    onBack: (() -> Unit)?,
    onManual: () -> Unit,
    onSmart: () -> Unit,
    onOpen: (String) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val playlistLayout by model.playlistLayout.collectAsStateWithLifecycle()
    val sort = playlistLayout.sort
    var sortMenu by remember { mutableStateOf(false) }
    var createMenu by remember { mutableStateOf(false) }
    val query = search.trim()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember { mutableIntStateOf(0) }
    var searchFailed by remember(query, state.playlists, state.catalogVersion, readable, retry) { mutableStateOf(false) }
    val manualMatches by produceState<Pair<String, Set<String>>?>(null, state.playlists, state.catalogVersion, query, readable, retry) {
        if (query.isEmpty() || !readable) return@produceState
        delay(200)
        try {
            value = query to model.readCatalog { app, check ->
                state.playlists.asSequence()
                    .filterNot { it.name.contains(query, ignoreCase = true) }
                    .filter { playlist ->
                        check()
                        batchedPreviews(app, playlist.episodeIds, check).any { it.matchesCollectionQuery(query) }
                    }
                    .mapTo(HashSet()) { it.id }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            searchFailed = true
        }
    }
    val matches = manualMatches?.takeIf { it.first == query }?.second
    val locale = LocalConfiguration.current.locales[0]
    val folders = remember(state.playlists, state.smartPlaylists, query, matches, playlistLayout, locale) {
        val manual = state.playlists.asReversed().asSequence()
            .filter { query.isEmpty() || it.name.contains(query, ignoreCase = true) || matches?.contains(it.id) == true }
            .map { PlaylistFolder("manual:${it.id}", it.name, it.episodeIds) }
        val smart = state.smartPlaylists.asReversed().asSequence().filter { it.name.contains(query, ignoreCase = true) }
            .map { PlaylistFolder("smart:${it.id}", it.name, smartRules = it.rules) }
        val entries = (manual + smart).toList()
        when (sort) {
            PlaylistGridSort.SavedOrder -> entries
            PlaylistGridSort.Manual -> {
                val byKey = entries.associateBy { it.key }
                BrinkPlaylistOrder.ordered(entries.map { it.key }, playlistLayout.order).map(byKey::getValue)
            }
            PlaylistGridSort.Title -> {
                val collator = Collator.getInstance(locale)
                entries.sortedWith { a, b -> collator.compare(a.title, b.title) }
            }
            PlaylistGridSort.MostEpisodes -> entries.sortedByDescending { it.episodeIds?.size ?: 0 }
        }
    }
    val hasSmartPlaylists = state.smartPlaylists.isNotEmpty()
    val followedArtwork = remember(state.shows, state.followed, hasSmartPlaylists) {
        if (!hasSmartPlaylists) emptyMap() else state.shows.asSequence()
            .filter { it.id in state.followed && it.artworkUrl.isNotBlank() }
            .associate { it.id to BrinkFolderCover(it.artwork, it.artworkUrl) }
    }
    val showFolders = remember(state.folders, hasSmartPlaylists) {
        if (!hasSmartPlaylists) emptyMap() else state.folders.associate { it.id to it.showIds }
    }
    val constrainedDevice = rememberBrinkDeviceProfile().constrained
    // Each smart card shows its own first episodes: one catalog pass for all of them (the cost of opening one smart
    // playlist), remembered per catalog version. Low-RAM phones keep one match per playlist, matching their one cover.
    val smartRules = remember(state.smartPlaylists) { state.smartPlaylists.associate { it.id to it.rules } }
    val smartCoverMemory = BrinkPageMemory.key("playlist-smart-covers")
    val smartTop by produceState(
        BrinkPageMemory.get<Pair<Pair<Long, Map<String, BrinkSmartRules>>, Map<String, List<Episode>>>>(smartCoverMemory)
            ?.takeIf { it.first == (state.catalogVersion to smartRules) }?.second ?: emptyMap(),
        smartRules, state.catalogVersion, state.followed, state.folders, state.completed, state.liked, state.archived, constrainedDevice,
    ) {
        if (smartRules.isEmpty()) { value = emptyMap(); return@produceState }
        val key = state.catalogVersion to smartRules
        BrinkPageMemory.get<Pair<Pair<Long, Map<String, BrinkSmartRules>>, Map<String, List<Episode>>>>(smartCoverMemory)
            ?.takeIf { it.first == key }?.let { value = it.second; return@produceState }
        try {
            val context = BrinkSmartPlaylistContext(state.followed, state.folders, state.completed,
                state.resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet(),
                state.downloads.asSequence().filter { it.value.status == android.app.DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet(),
                state.liked, System.currentTimeMillis(), state.archived)
            value = model.readCatalog { app, check ->
                BrinkSmartPlaylistEngine.top(BrinkCatalogStore.browsePreviews(app, checkCurrent = check), smartRules, context,
                    if (constrainedDevice) 1 else 8, check)
            }
            BrinkPageMemory.remember(smartCoverMemory, key to value)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the followed-show covers while a catalog edit settles. */ }
    }
    val smartArtworkFor = LocalBrinkEpisodeArtwork.current
    val empty = state.playlists.isEmpty() && state.smartPlaylists.isEmpty()
    val templates = remember(state.smartPlaylists) {
        val existing = state.smartPlaylists.mapTo(HashSet()) { it.rules }
        SmartPlaylistTemplate.entries.filterNot { it.rules in existing }
    }
    val feedback = LocalBrinkFeedback.current
    val constrained = rememberBrinkDeviceProfile().constrained
    val motion = MaterialTheme.motionScheme
    val fade = if (constrained) null else motion.defaultEffectsSpec<Float>()
    val coverScope = rememberCoroutineScope()
    val coverReader = remember(model, coverScope) { BrinkPlaylistCoverReader(model, coverScope) }
    val gridState = rememberLazyGridState()
    var previousQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (previousQuery != query) {
            previousQuery = query
            gridState.scrollToItem(0)
        }
    }
    val keys = remember(folders) { folders.map { it.key } }
    val positions = remember(keys) { keys.withIndex().associate { it.value to it.index } }
    val canReorder = writable && query.isEmpty() && keys.size > 1
    val reorder: (String, String) -> Boolean = { source, target ->
        val moved = if (canReorder) BrinkPlaylistOrder.move(keys, source, target) else keys
        if (moved == keys) false else {
            model.savePlaylistLayout(BrinkPlaylistLayout(PlaylistGridSort.Manual, moved))
            feedback(BrinkHaptic.Reorder)
            true
        }
    }
    val latestReorder by rememberUpdatedState(reorder)
    val latestEnabled by rememberUpdatedState(canReorder)
    val cardBounds = remember { mutableMapOf<String, Rect>() }
    var gridBounds by remember { mutableStateOf(Rect.Zero) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var targeted by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val density = LocalDensity.current
    val bottomInset = with(density) { LocalBrinkPageBottomInset.current.toPx() }
    val edge = with(density) { 64.dp.toPx() }
    fun cardAt(position: Offset): String? {
        if (!gridBounds.contains(position) || position.y >= gridBounds.bottom - bottomInset) return null
        return gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
            (info.key as? String)?.takeIf { it != dragging && cardBounds[it]?.contains(position) == true }
        }
    }
    val latestCardAt by rememberUpdatedState<(Offset) -> String?> { cardAt(it) }
    val target = remember {
        object : DragAndDropTarget {
            override fun onMoved(event: DragAndDropEvent) {
                val native = event.toAndroidDragEvent()
                pointer = Offset(native.x, native.y).also { targeted = latestCardAt(it) }
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                val native = event.toAndroidDragEvent()
                val source = native.localState as? String ?: return false
                if (source != dragging || !latestEnabled) return false
                val destination = latestCardAt(Offset(native.x, native.y)) ?: return false
                return latestReorder(source, destination)
            }

            override fun onExited(event: DragAndDropEvent) { pointer = null; targeted = null }

            override fun onEnded(event: DragAndDropEvent) {
                dragging = null
                pointer = null
                targeted = null
                feedback(BrinkHaptic.DragEnd)
            }
        }
    }
    LaunchedEffect(dragging, canReorder, bottomInset, edge) {
        if (dragging == null || !canReorder) return@LaunchedEffect
        while (true) {
            withFrameNanos {}
            val position = pointer ?: continue
            val margin = minOf(edge, (gridBounds.height - bottomInset) / 3f)
            if (margin <= 0f) continue
            val top = (gridBounds.top + margin - position.y).coerceIn(0f, margin)
            val bottom = (position.y - (gridBounds.bottom - bottomInset - margin)).coerceIn(0f, margin)
            val scroll = (bottom - top) / 5f
            if (scroll != 0f && gridState.scrollBy(scroll) != 0f) targeted = latestCardAt(position)
        }
    }
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(gridState), Modifier.fillMaxSize().imePadding(), bar = {
        BrinkCollectionTopBar(stringResource(R.string.brink_ui_playlists_dcd0a4), onBack) {
            BrinkIconActionGroup(
                listOf(
                    BrinkIconAction(BrinkSymbols.Sort, stringResource(R.string.brink_playlist_sort), readable && !empty) {
                        createMenu = false
                        sortMenu = true
                    },
                    BrinkIconAction(BrinkSymbols.Add, stringResource(R.string.brink_playlist_create), writable) {
                        sortMenu = false
                        createMenu = true
                    },
                ),
            ) {
                // Anchor both menus to the connected group.
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    PlaylistGridSort.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(stringResource(option.label)) },
                            trailingIcon = if (option == sort) ({ Icon(BrinkSymbols.Check, null) }) else null,
                            onClick = {
                                feedback(BrinkHaptic.Selection)
                                sortMenu = false
                                model.savePlaylistLayout(playlistLayout.copy(sort = option))
                            })
                    }
                }
                DropdownMenu(createMenu, { createMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_new_playlist_b5db70)) },
                        leadingIcon = { Icon(BrinkSymbols.QueueMusic, null) },
                        onClick = { createMenu = false; onManual() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_playlist_new_smart)) },
                        leadingIcon = { Icon(BrinkSymbols.AutoAwesome, null) },
                        onClick = { createMenu = false; onSmart() })
                }
            }
        }
    }) { scroll, barHeight ->
        val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
        val padding = brinkPageContentPadding(horizontal = BrinkSpacing.space200)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.align(Alignment.TopCenter).widthIn(max = 440.dp).fillMaxSize().then(scroll)
                .onGloballyPositioned { gridBounds = it.boundsInRoot() }
                .dragAndDropTarget(target = target, shouldStartDragAndDrop = {
                    latestEnabled && it.toAndroidDragEvent().clipDescription?.hasMimeType(PLAYLIST_DRAG_TYPE) == true
                }),
            state = gridState,
            contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                top = barHeight + BrinkSpacing.space50, bottom = padding.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space250),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
        ) {
            item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                BrinkPageSearchField(search, stringResource(R.string.brink_playlist_search)) { search = it.take(120) }
            }
            when {
                state.loadFailed -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.brink_onboarding_error))
                }
                searchFailed -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Text(stringResource(R.string.brink_onboarding_error))
                        TextButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                    }
                }
                !readable || query.isNotEmpty() && matches == null && state.playlists.isNotEmpty() && folders.isEmpty() ->
                    item(span = { GridItemSpan(maxLineSpan) }) { BrinkRowSkeletons(horizontal = 0.dp) }
                folders.isEmpty() && query.isNotEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619),
                        stringResource(R.string.brink_empty_search_support), BrinkSymbols.Search, BrinkEmptyStyle.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                    }
                }
                empty -> item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyCollection(stringResource(R.string.brink_empty_playlists),
                        stringResource(R.string.brink_playlist_empty_hint), BrinkSymbols.QueueMusic, centerInList = true) {
                        if (writable) BrinkEmptyAction(stringResource(R.string.brink_playlist_create), BrinkSymbols.Add, onManual)
                    }
                }
            }
            if (readable && query.isEmpty() && templates.isNotEmpty()) item(key = "smart-suggestions", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(stringResource(R.string.brink_playlist_suggestions), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleSmallEmphasized)
                    val plusPaywall = LocalBrinkPlusPaywall.current
                    val smartAllowed = { brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists) }
                    if (empty) {
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                            templates.forEach { template ->
                                val name = stringResource(template.title)
                                ListItem(
                                    onClick = { if (writable && smartAllowed()) model.addSmartPlaylistTemplate(template.template, name) },
                                    leadingContent = { Icon(template.icon, null) },
                                    trailingContent = { Icon(BrinkSymbols.Add, null) },
                                    content = { Text(name) },
                                )
                            }
                            ListItem(onClick = { if (writable) onSmart() }, leadingContent = { Icon(BrinkSymbols.AutoAwesome, null) },
                                content = { Text(stringResource(R.string.brink_playlist_new_smart)) })
                        }
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                            items(templates.size) { index ->
                                val template = templates[index]
                                val name = stringResource(template.title)
                                BrinkActionPill(onClick = { if (smartAllowed()) model.addSmartPlaylistTemplate(template.template, name) }, enabled = writable,
                                    label = { Text(name) }, leadingIcon = { Icon(template.icon, null, Modifier.size(18.dp)) })
                            }
                        }
                    }
                }
            }
            if (readable) items(folders, key = { it.key }, contentType = { "playlist-folder" }) { folder ->
                val moveEarlier = stringResource(R.string.brink_ui_move_earlier_736612)
                val moveLater = stringResource(R.string.brink_ui_move_later_d6e856)
                val index = if (canReorder) positions.getValue(folder.key) else -1
                val prior = if (index > 0) keys[index - 1] else null
                val next = if (index >= 0) keys.getOrNull(index + 1) else null
                DisposableEffect(folder.key) { onDispose { cardBounds.remove(folder.key) } }
                val moveModifier = if (!canReorder) Modifier else Modifier
                    .semantics {
                        customActions = buildList {
                            if (prior != null) add(CustomAccessibilityAction(moveEarlier) { latestReorder(folder.key, prior) })
                            if (next != null) add(CustomAccessibilityAction(moveLater) { latestReorder(folder.key, next) })
                        }
                    }
                    .dragAndDropSource { _: Offset ->
                        if (!latestEnabled || dragging != null) null else {
                            dragging = folder.key
                            feedback(BrinkHaptic.DragStart)
                            DragAndDropTransferData(
                                ClipData(ClipDescription("Brink playlist", arrayOf(PLAYLIST_DRAG_TYPE)), ClipData.Item(folder.key)),
                                localState = folder.key,
                            )
                        }
                    }
                val tileModifier = Modifier.animateItem(fadeInSpec = fade, placementSpec = motion.fastSpatialSpec(), fadeOutSpec = fade)
                    .onGloballyPositioned { cardBounds[folder.key] = it.boundsInRoot() }
                    .then(if (targeted == folder.key) Modifier.background(
                        MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.extraLarge) else Modifier)
                    .then(moveModifier)
                val rules = folder.smartRules
                val previewLimit = if (constrained) 1 else 3
                val smartCovers = remember(rules, smartTop, followedArtwork, showFolders, previewLimit) {
                    if (rules == null) emptyList() else smartTop[folder.key.removePrefix("smart:")]?.let { own ->
                        own.asSequence().map { BrinkFolderCover(it.artwork, smartArtworkFor(it, BrinkArtworkSurface.Lists)) }
                            .filter { it.artworkUrl.isNotBlank() }.distinctBy { it.artworkUrl }.take(previewLimit).toList()
                    } ?: run {
                        val candidates = when {
                            rules.folderId != null -> showFolders[rules.folderId].orEmpty().asSequence().mapNotNull(followedArtwork::get)
                            rules.showIds.isNotEmpty() -> rules.showIds.asSequence().mapNotNull(followedArtwork::get)
                            else -> followedArtwork.values.asSequence()
                        }
                        candidates.distinctBy { it.artworkUrl }.take(previewLimit).toList()
                    }
                }
                val accent = state.librarySettings.playlistFolderColors[folder.key]?.let { Color(BrinkFolderColors.palette[it]) }
                BrinkPlaylistFolderCard(folder, state.catalogVersion, coverReader, smartCovers, tileModifier, accent) {
                    feedback(BrinkHaptic.Press)
                    onOpen(folder.key)
                }
            }
        }
    }
}

/**
 * The cover previews each playlist card last showed (at most 8 per card, no rich bodies). Every card read its own
 * covers after the page appeared, so opening Playlists rebuilt each tile once its covers arrived; reopening it now
 * draws them in the first frame.
 */
private class BrinkPlaylistCoverMemory(val catalogVersion: Long) {
    val covers = object : LinkedHashMap<String, Pair<List<String>, List<Episode>>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<List<String>, List<Episode>>>?) = size > 48
    }
}

/**
 * The cards composed in one frame read their covers in one catalog read. Each card used to read its own, so on an
 * open after the app had been in the background the covers arrived over several frames and the grid was rebuilt
 * once per card while the page slid in.
 */
private class BrinkPlaylistCoverReader(private val model: BrinkViewModel, private val scope: CoroutineScope) {
    private var pending: LinkedHashMap<List<String>, CompletableDeferred<List<Episode>>>? = null

    suspend fun read(ids: List<String>): List<Episode> {
        val batch = pending ?: LinkedHashMap<List<String>, CompletableDeferred<List<Episode>>>().also { created ->
            pending = created
            // In the grid's scope, so a card that scrolls away does not cancel the others' read.
            scope.launch {
                try {
                    yield() // Let the other cards composed in this frame join.
                    pending = null
                    val covers = model.readCatalog { app, check -> created.keys.map { batchedPreviews(app, it, check).toList() } }
                    created.values.zip(covers).forEach { (request, read) -> request.complete(read) }
                } catch (failure: Throwable) {
                    created.values.forEach { it.completeExceptionally(failure) }
                    if (failure is CancellationException) throw failure
                }
            }
        }
        return batch.getOrPut(ids) { CompletableDeferred() }.await()
    }
}

private fun playlistCoverMemory(catalogVersion: Long): BrinkPlaylistCoverMemory {
    val key = BrinkPageMemory.key("playlist-covers")
    return BrinkPageMemory.get<BrinkPlaylistCoverMemory>(key)?.takeIf { it.catalogVersion == catalogVersion }
        ?: BrinkPageMemory.remember(key, BrinkPlaylistCoverMemory(catalogVersion))
}

@Composable
private fun BrinkPlaylistFolderCard(folder: PlaylistFolder, catalogVersion: Long, coverReader: BrinkPlaylistCoverReader,
    smartCovers: List<BrinkFolderCover>, modifier: Modifier, accent: Color?, onOpen: () -> Unit) {
    val device = rememberBrinkDeviceProfile()
    val ids = remember(folder.episodeIds, device.constrained) { folder.episodeIds.orEmpty().take(if (device.constrained) 1 else 8) }
    val remembered = remember(folder.key, ids, catalogVersion) {
        playlistCoverMemory(catalogVersion).covers[folder.key]?.takeIf { it.first == ids }?.second
    }
    val artwork by produceState(remembered ?: emptyList(), ids, catalogVersion) {
        if (ids.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        if (remembered != null) return@produceState
        try {
            value = coverReader.read(ids)
            playlistCoverMemory(catalogVersion).covers[folder.key] = ids to value
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the existing preview during a catalog change. */ }
    }
    val artworkFor = LocalBrinkEpisodeArtwork.current
    val covers = remember(artwork, device.constrained, artworkFor) {
        artwork.asSequence().map { BrinkFolderCover(it.artwork, artworkFor(it, BrinkArtworkSurface.Lists)) }
            .filter { it.artworkUrl.isNotBlank() || it.artwork != R.drawable.brink_podcast_placeholder && it.artwork != 0 }
            .distinctBy { it.artworkUrl.ifBlank { it.artwork.toString() } }
            .take(if (device.constrained) 1 else 3).toList()
    }
    val count = folder.episodeIds?.size
    BrinkFolderTile(
        title = folder.title,
        subtitle = if (count == null) stringResource(R.string.brink_playlist_smart)
            else pluralStringResource(R.plurals.brink_queue_episodes, count, count),
        previews = if (folder.smartRules == null) covers else smartCovers,
        constrained = device.constrained,
        modifier = modifier,
        accent = accent,
        onOpen = onOpen,
    )
}
