@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.content.ClipData
import android.content.ClipDescription
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Commute
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.WbSunny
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
import androidx.compose.ui.layout.layout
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

/** iPhone's six suggested playlists, in its order; the genre suggestion sits third and is built from follows. */
private enum class SmartPlaylistTemplate(val title: Int, val caption: Int, val icon: ImageVector, val template: BrinkSmartPlaylistDefaults.Template) {
    UnderAnHour(R.string.brink_p15_suggest_under_hour, R.string.brink_p15_caption_commute, Icons.Default.Commute,
        BrinkSmartPlaylistDefaults.Template.UnderAnHour),
    OverAnHour(R.string.brink_p15_suggest_over_hour, R.string.brink_p15_caption_long_drive, Icons.Default.DirectionsCar,
        BrinkSmartPlaylistDefaults.Template.OverAnHour),
    NewReleases(R.string.brink_collection_new_releases, R.string.brink_p15_caption_last_14_days, BrinkSymbols.AutoAwesome,
        BrinkSmartPlaylistDefaults.Template.NewReleases),
    InProgress(R.string.brink_ui_in_progress_c1f88e, R.string.brink_p15_caption_pick_up, BrinkSymbols.PlayCircle,
        BrinkSmartPlaylistDefaults.Template.InProgress),
    Liked(R.string.brink_collection_liked_episodes, R.string.brink_p15_caption_including_played, BrinkSymbols.Favorite,
        BrinkSmartPlaylistDefaults.Template.Liked);
    val rules: BrinkSmartRules get() = template.rules
}

private data class SmartSuggestion(val key: String, val title: String, val caption: String, val icon: ImageVector, val accent: Int, val add: () -> Unit)

@Composable
private fun SmartSuggestionIcon(suggestion: SmartSuggestion) {
    val shape = when (suggestion.accent) {
        0 -> MaterialShapes.Cookie9Sided
        1 -> MaterialShapes.Gem
        2 -> MaterialShapes.Sunny
        3 -> MaterialShapes.Cookie4Sided
        4 -> MaterialShapes.Flower
        else -> MaterialShapes.PuffyDiamond
    }
    BrinkShapedIcon(suggestion.icon, shape, brinkPastelAccent(suggestion.accent), Color.Black, size = 40.dp)
}

internal enum class PlaylistKind { Manual, Smart }

@Composable
private fun BoxScope.PlaylistCreateMenu(onCreate: (PlaylistKind) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    fun choose(kind: PlaylistKind) {
        expanded = false
        feedback(BrinkHaptic.Press)
        onCreate(kind)
    }

    BackHandler(expanded) { expanded = false }
    if (expanded) {
        Spacer(Modifier.matchParentSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
            .clickable(interactionSource = null, indication = null,
                onClickLabel = stringResource(R.string.brink_ui_cancel_19766e)) { expanded = false })
    }
    FloatingActionButtonMenu(
        expanded = expanded,
        modifier = brinkCreateButtonPlacement(),
        button = {
            BrinkCreateFab(
                label = stringResource(if (expanded) R.string.brink_ui_cancel_19766e else R.string.brink_playlist_create),
                expanded = expanded,
                onClick = { feedback(BrinkHaptic.Press); expanded = !expanded },
            )
        },
    ) {
        FloatingActionButtonMenuItem(
            onClick = { choose(PlaylistKind.Manual) },
            icon = { Icon(BrinkSymbols.PlaylistPlay, null) },
            text = { Text(stringResource(R.string.brink_ui_playlist_cd95b4)) },
        )
        FloatingActionButtonMenuItem(
            onClick = { choose(PlaylistKind.Smart) },
            icon = { Icon(BrinkSymbols.AutoAwesome, null) },
            text = { Text(stringResource(R.string.brink_playlist_smart)) },
        )
    }
}

@Composable
private fun FirstPlaylistGuide(largeText: Boolean) {
    Column(
        Modifier.wrapContentWidth().widthIn(max = 640.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
    ) {
        Text(stringResource(R.string.brink_first_playlist), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
                PlaylistTip(Icons.Default.DirectionsCar, R.string.brink_road_trip, R.string.brink_road_trip_tip, largeText)
                PlaylistTip(Icons.Default.WbSunny, R.string.brink_morning_briefing, R.string.brink_morning_briefing_tip, largeText)
                PlaylistTip(BrinkSymbols.Headphones, R.string.brink_weekend_catch_up, R.string.brink_weekend_catch_up_tip, largeText)
            }
        }
    }
}

@Composable
private fun PlaylistTip(icon: ImageVector, title: Int, detail: Int, largeText: Boolean) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        if (!largeText) Icon(icon, null)
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            if (largeText) Icon(icon, null)
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Columns from the width: two on phones, up to six on tablets and desktop windows; one at the largest text sizes. */
private class BrinkPlaylistColumns(private val minCell: androidx.compose.ui.unit.Dp, private val least: Int) : GridCells {
    override fun androidx.compose.ui.unit.Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = ((availableSize + spacing) / (minCell.roundToPx() + spacing)).coerceIn(least, 6)
        val usable = (availableSize - spacing * (count - 1)).coerceAtLeast(0)
        return List(count) { usable / count + if (it < usable % count) 1 else 0 }
    }
    override fun equals(other: Any?) = other is BrinkPlaylistColumns && other.minCell == minCell && other.least == least
    override fun hashCode() = minCell.hashCode() * 31 + least
}

@Composable
internal fun BrinkPlaylistGrid(
    state: BrinkState,
    model: BrinkViewModel,
    writable: Boolean,
    onBack: (() -> Unit)?,
    onCreate: (PlaylistKind) -> Unit,
    onOpen: (String) -> Unit,
    onProfile: (() -> Unit)? = null,
    onEdit: (String) -> Unit = onOpen,
) {
    val paywall = LocalBrinkPlusPaywall.current
    val smartAllowed = rememberBrinkPlusUnlocked()
    var search by rememberSaveable { mutableStateOf("") }
    val playlistLayout by model.playlistLayout.collectAsStateWithLifecycle()
    val sort = playlistLayout.sort
    var sortMenu by remember { mutableStateOf(false) }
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
    // Rules that read listening state (liked, played, archived, followed) went stale in the memo after a new like:
    // iPhone's Liked playlist read "0 episodes". The witness folds that state into the memo key.
    val listeningWitness = remember(state.liked, state.completed, state.archived, state.followed, state.folders) {
        java.util.Objects.hash(state.liked, state.completed, state.archived, state.followed, state.folders).toLong()
    }
    val smartVersion = state.catalogVersion * 1_000_003L + listeningWitness
    val smartTop by produceState(
        BrinkPageMemory.get<Pair<Pair<Long, Map<String, BrinkSmartRules>>, Map<String, List<Episode>>>>(smartCoverMemory)
            ?.takeIf { it.first == (smartVersion to smartRules) }?.second ?: emptyMap(),
        smartRules, state.catalogVersion, state.followed, state.folders, state.completed, state.liked, state.archived, constrainedDevice, smartAllowed,
    ) {
        if (smartRules.isEmpty()) { value = emptyMap(); return@produceState }
        if (!smartAllowed) {
            try {
                value = model.readCatalog { app, check ->
                    val stored = BrinkSmartPlaylistMembershipStore(app)
                    smartRules.keys.associateWith { id ->
                        batchedPreviews(app, stored.read(id).orEmpty().take(if (constrainedDevice) 1 else 8), check).toList()
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { value = emptyMap() }
            return@produceState
        }
        val key = smartVersion to smartRules
        BrinkPageMemory.get<Pair<Pair<Long, Map<String, BrinkSmartRules>>, Map<String, List<Episode>>>>(smartCoverMemory)
            ?.takeIf { it.first == key }?.let { value = it.second; return@produceState }
        try {
            val context = BrinkSmartPlaylistContext(state.followed, state.folders, state.completed,
                state.resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet(),
                state.downloads.asSequence().filter { it.value.status == android.app.DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet(),
                state.liked, System.currentTimeMillis(), state.archived, BrinkPlaylistGenres.fromShows(state.shows))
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
        SmartPlaylistTemplate.entries.filterNot { template ->
            state.smartPlaylists.any { it.id == template.template.id || it.rules == template.rules }
        }
    }
    val rankedGenres = remember(state.shows, state.followed) {
        BrinkPlaylistGenres.available(state.shows.filter { it.id in state.followed })
    }
    val genre = remember(state.smartPlaylists, rankedGenres) {
        BrinkSmartPlaylistDefaults.genreSuggestion(state.smartPlaylists, rankedGenres)
    }
    val suggestionCaptions = templates.associateWith { stringResource(it.caption) }
    val suggestionTitles = templates.associateWith { stringResource(it.title) }
    val genreCaption = stringResource(if (rankedGenres.isEmpty()) R.string.brink_p15_caption_follow_to_fill else R.string.brink_p15_caption_from_follows)
    val suggestions = buildList {
        templates.forEach { template ->
            val name = suggestionTitles.getValue(template)
            add(SmartSuggestion(template.name, name, suggestionCaptions.getValue(template), template.icon, template.ordinal) {
                model.addSmartPlaylistTemplate(template.template, name)
            })
            if (template == SmartPlaylistTemplate.OverAnHour) genre?.let { add(SmartSuggestion("genre", it, genreCaption,
                Icons.Default.Category, 5) { model.addSmartPlaylistGenre(it) }) }
        }
        if (SmartPlaylistTemplate.OverAnHour !in templates) genre?.let { named ->
            add(minOf(size, if (SmartPlaylistTemplate.UnderAnHour in templates) 1 else 0),
                SmartSuggestion("genre", named, genreCaption, Icons.Default.Category, 5) { model.addSmartPlaylistGenre(named) })
        }
    }
    // "N episodes · 3h total": one streaming pass sums each manual playlist's lengths; no episodes are kept.
    val totalsMemory = BrinkPageMemory.key("playlist-grid-totals")
    val totalsKey = state.catalogVersion to state.playlists.map { it.id to it.episodeIds.size }
    val totals by produceState(BrinkPageMemory.get<Pair<Any, Map<String, Long>>>(totalsMemory)?.takeIf { it.first == totalsKey }?.second
        ?: emptyMap(), totalsKey, readable) {
        if (!readable || state.playlists.isEmpty()) return@produceState
        BrinkPageMemory.get<Pair<Any, Map<String, Long>>>(totalsMemory)?.takeIf { it.first == totalsKey }?.let { value = it.second; return@produceState }
        try {
            value = model.readCatalog { app, check ->
                state.playlists.associate { playlist ->
                    "manual:${playlist.id}" to batchedPreviews(app, playlist.episodeIds, check).sumOf { it.durationSeconds.coerceAtLeast(0) }
                }
            }
            BrinkPageMemory.remember(totalsMemory, totalsKey to value)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Counts alone while the catalog settles. */ }
    }
    var reordering by rememberSaveable { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var deletingAll by rememberSaveable { mutableStateOf(false) }
    var deleteRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var downloadRequest by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    val feedback = LocalBrinkFeedback.current
    val constrained = rememberBrinkDeviceProfile().constrained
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
    // Touch and hold opens a card's menu; dragging cards needs Reorder playlists (menu or card menu). Accessibility
    // move actions stay available without it.
    val dragEnabled = canReorder && reordering
    LaunchedEffect(canReorder) { if (!canReorder) reordering = false }
    val reorder: (String, String) -> Boolean = { source, target ->
        val moved = if (canReorder) BrinkPlaylistOrder.move(keys, source, target) else keys
        if (moved == keys) false else {
            model.savePlaylistLayout(playlistLayout.copy(sort = PlaylistGridSort.Manual, order = moved))
            feedback(BrinkHaptic.Reorder)
            true
        }
    }
    val latestReorder by rememberUpdatedState(reorder)
    val latestEnabled by rememberUpdatedState(dragEnabled)
    // The episodes a card's Play last and Download act on: the playlist's first 100 as its page lists them.
    suspend fun folderEpisodes(folder: PlaylistFolder): List<String> {
        folder.episodeIds?.let { ids ->
            val hidden = !playlistLayout.view(folder.key).showArchived
            return ids.asSequence().filter { !hidden || it !in state.archived }.take(100).toList()
        }
        val rules = folder.smartRules ?: return emptyList()
        val context = BrinkSmartPlaylistContext(state.followed, state.folders, state.completed,
            state.resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet(),
            state.downloads.asSequence().filter { it.value.status == android.app.DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet(),
            state.liked, System.currentTimeMillis(), state.archived, BrinkPlaylistGenres.fromShows(state.shows))
        return model.readCatalog { app, check ->
            if (!BrinkPlusAccess.unlocked.value) return@readCatalog BrinkSmartPlaylistMembershipStore(app).read(folder.key.removePrefix("smart:")).orEmpty().take(100)
            BrinkSmartPlaylistEngine.evaluate(smartPlaylistCandidates(app, rules, context.liked, check), rules, context,
                rules.resultLimit ?: BrinkSmartPlaylistEngine.MAX_RESULTS, check).ids.take(100)
        }
    }
    fun withEpisodes(folder: PlaylistFolder, action: (List<String>) -> Unit) {
        coverScope.launch {
            try { action(folderEpisodes(folder)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The catalog changed under the read; the card stays as it was. */ }
        }
    }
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
    LaunchedEffect(dragging, dragEnabled, bottomInset, edge) {
        if (dragging == null || !dragEnabled) return@LaunchedEffect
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
        val title = stringResource(R.string.brink_ui_playlists_dcd0a4)
        val actions: @Composable () -> Unit = {
            BrinkIconActionGroup(
                buildList {
                    add(BrinkIconAction(BrinkSymbols.Sort, stringResource(R.string.brink_playlist_sort), readable && !empty) {
                        sortMenu = true
                    })
                    if (onProfile != null) add(BrinkIconAction(BrinkSymbols.Person, stringResource(R.string.brink_ui_profile_d696a3)) {
                        onProfile()
                    })
                    add(BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_ui_more_actions_f8d46c), readable && !empty) {
                        sortMenu = false
                        moreMenu = true
                    })
                },
            ) {
                BrinkMoreMenu(moreMenu, { moreMenu = false }) {
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_reorder_playlists)) },
                        leadingIcon = { Icon(BrinkSymbols.Reorder, null) }, enabled = canReorder,
                        onClick = { moreMenu = false; feedback(BrinkHaptic.Selection); reordering = true })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_delete_all_playlists)) },
                        leadingIcon = { Icon(BrinkSymbols.Delete, null) }, enabled = writable,
                        onClick = { moreMenu = false; deletingAll = true })
                }
                // Anchor both menus to the connected group.
                BrinkMoreMenu(sortMenu, { sortMenu = false }) {
                    PlaylistGridSort.entries.forEachIndexed { index, option ->
                        BrinkMenuChoice(index, PlaylistGridSort.entries.size, option == sort, text = { Text(stringResource(option.label)) },
                            onClick = {
                                feedback(BrinkHaptic.Selection)
                                sortMenu = false
                                model.savePlaylistLayout(playlistLayout.copy(sort = option))
                            })
                    }
                }
            }
        }
        if (onBack != null) {
            BrinkCollectionTopBar(title, onBack) { actions() }
        } else {
            BrinkPageHeader(title, Modifier.padding(top = LocalBrinkPageTopInset.current)
                .padding(horizontal = BrinkSpacing.space200).heightIn(min = 56.dp),
                inlineActionsMinWidth = 344.dp, actions = actions)
        }
    }) { scroll, barHeight ->
        val largeText = LocalDensity.current.fontScale >= 1.5f
        val columns = remember(largeText) { if (largeText) BrinkPlaylistColumns(300.dp, 1) else BrinkPlaylistColumns(150.dp, 2) }
        val showGuide = readable && empty && query.isEmpty()
        val showAdd = writable && !reordering && dragging == null
        val padding = brinkPageContentPadding(horizontal = BrinkSpacing.space200,
            additionalBottom = if (showAdd) BrinkCreateButtonClearance else BrinkSpacing.space0)
        LazyVerticalGrid(
            columns = columns,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxSize().then(scroll)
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
            if (!showGuide) item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                BrinkPageSearchField(search, stringResource(R.string.brink_playlist_search)) { search = it.take(120) }
            }
            if (reordering && canReorder) item(key = "reorder", span = { GridItemSpan(maxLineSpan) }) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
                    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100,
                        top = BrinkSpacing.space100, bottom = BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                        Icon(Icons.Default.SwapVert, null)
                        Text(stringResource(R.string.brink_p15_reorder_hint), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { feedback(BrinkHaptic.Confirm); reordering = false }, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_p15_reorder_done))
                        }
                    }
                }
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
                        stringResource(R.string.brink_empty_search_support), icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                    }
                }
                showGuide -> item(key = "first-playlist", span = { GridItemSpan(maxLineSpan) }) {
                    FirstPlaylistGuide(largeText)
                }
            }
            if (readable && query.isEmpty() && !reordering && suggestions.isNotEmpty()) item(key = "smart-suggestions", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space150),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                ) {
                    Text(stringResource(R.string.brink_playlist_suggestions), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleSmallEmphasized)
                    if (empty) {
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                            suggestions.forEach { suggestion ->
                                ListItem(
                                    onClick = { if (writable && brinkPlusAllows(paywall, BrinkPlusFeature.SmartPlaylists)) { feedback(BrinkHaptic.Confirm); suggestion.add() } },
                                    leadingContent = { SmartSuggestionIcon(suggestion) }, enabled = writable,
                                    trailingContent = { Icon(BrinkSymbols.Add, null) },
                                    supportingContent = { Text(suggestion.caption) },
                                    content = { Text(suggestion.title) },
                                )
                            }
                        }
                    } else {
                        // Extend the viewport across both grid gutters, keeping the first and last pills inset.
                        LazyRow(
                            modifier = Modifier.layout { measurable, constraints ->
                                val gutter = BrinkSpacing.space200.roundToPx()
                                val row = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + 2 * gutter))
                                layout(constraints.maxWidth, row.height) { row.place(-gutter, 0) }
                            },
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                        ) {
                            items(suggestions.size, key = { suggestions[it].key }) { index ->
                                val suggestion = suggestions[index]
                                val (fill, ink) = brinkPastelPair(suggestion.accent)
                                Surface(onClick = { if (brinkPlusAllows(paywall, BrinkPlusFeature.SmartPlaylists)) { feedback(BrinkHaptic.Confirm); suggestion.add() } }, enabled = writable,
                                    shape = MaterialTheme.shapes.extraLarge, color = fill, contentColor = ink,
                                    modifier = Modifier.widthIn(max = 240.dp)) {
                                    Row(Modifier.padding(start = BrinkSpacing.space150, end = BrinkSpacing.space200,
                                        top = BrinkSpacing.space125, bottom = BrinkSpacing.space125),
                                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space125), verticalAlignment = Alignment.CenterVertically) {
                                        SmartSuggestionIcon(suggestion)
                                        Column {
                                            Text(suggestion.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                            Text(suggestion.caption, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                                                color = ink.copy(alpha = .76f),
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (readable) items(folders, key = { it.key }, contentType = { "playlist-folder" }) { folder ->
                val announceContext = androidx.compose.ui.platform.LocalContext.current
                val announceResources = androidx.compose.ui.platform.LocalResources.current
                val moveEarlier = stringResource(R.string.brink_ui_move_earlier_736612)
                val moveLater = stringResource(R.string.brink_ui_move_later_d6e856)
                val index = if (canReorder) positions.getValue(folder.key) else -1
                val prior = if (index > 0) keys[index - 1] else null
                val next = if (index >= 0) keys.getOrNull(index + 1) else null
                DisposableEffect(folder.key) { onDispose { cardBounds.remove(folder.key) } }
                val moveModifier = if (!canReorder) Modifier else Modifier
                    .semantics {
                        customActions = buildList {
                            fun moved(done: Boolean, to: Int): Boolean { if (done) BrinkAssistiveTiming.announce(announceContext,
                                announceResources.getQuantityString(R.plurals.brink_p12_moved_to_position, keys.size, to, keys.size)); return done }
                            if (prior != null) add(CustomAccessibilityAction(moveEarlier) { moved(latestReorder(folder.key, prior), index) })
                            if (next != null) add(CustomAccessibilityAction(moveLater) { moved(latestReorder(folder.key, next), index + 2) })
                        }
                    }
                    .then(if (!dragEnabled) Modifier else Modifier.dragAndDropSource { _: Offset ->
                        if (!latestEnabled || dragging != null) null else {
                            dragging = folder.key
                            feedback(BrinkHaptic.DragStart)
                            DragAndDropTransferData(
                                ClipData(ClipDescription("Brink playlist", arrayOf(PLAYLIST_DRAG_TYPE)), ClipData.Item(folder.key)),
                                localState = folder.key,
                            )
                        }
                    })
                val tileModifier = Modifier.brinkAnimateGridItem(this)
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
                val actions: (@Composable (() -> Unit) -> Unit)? = if (!writable || reordering) null else { dismiss ->
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) },
                        leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) },
                        onClick = { dismiss(); feedback(BrinkHaptic.Selection)
                            withEpisodes(folder) { ids -> if (ids.isNotEmpty()) model.bulkEpisodes(ids, BrinkBulkAction.PlayLast) } })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_download_d6eafe)) },
                        leadingIcon = { Icon(BrinkSymbols.Download, null) },
                        onClick = { dismiss()
                            withEpisodes(folder) { ids -> downloadRequest = folder.title to ids.filter { it !in state.downloads } } })
                    BrinkMoreItem(text = { Text(stringResource(if (folder.smartRules != null) R.string.brink_playlist_edit_rules
                        else R.string.brink_ui_rename_playlist_b89f2c)) },
                        leadingIcon = { Icon(BrinkSymbols.Edit, null) }, onClick = { dismiss(); onEdit(folder.key) })
                    if (canReorder) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_reorder_playlists)) },
                        leadingIcon = { Icon(BrinkSymbols.Reorder, null) },
                        onClick = { dismiss(); feedback(BrinkHaptic.Selection); reordering = true })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                        leadingIcon = { Icon(BrinkSymbols.Delete, null) }, onClick = { dismiss(); deleteRequest = folder.key })
                }
                BrinkPlaylistFolderCard(folder, state.catalogVersion, coverReader, smartCovers, tileModifier, accent,
                    totals[folder.key], actions) {
                    feedback(BrinkHaptic.Press)
                    onOpen(folder.key)
                }
            }
        }
        if (showAdd) PlaylistCreateMenu(onCreate)
    }
    downloadRequest?.let { (title, ids) ->
        BrinkAlertDialog(onDismissRequest = { downloadRequest = null },
            title = { Text(if (ids.isEmpty()) title else pluralStringResource(R.plurals.brink_p15_download_n_title, ids.size, ids.size)) },
            text = { Text(stringResource(if (ids.isEmpty()) R.string.brink_p15_nothing_to_download else R.string.brink_p15_download_n_body)) },
            confirmButton = {
                if (ids.isEmpty()) TextButton(shapes = ButtonDefaults.shapes(), onClick = { downloadRequest = null }) { Text(stringResource(R.string.brink_p15_reorder_done)) }
                else TextButton(shapes = ButtonDefaults.shapes(), enabled = writable, onClick = {
                    feedback(BrinkHaptic.Confirm); downloadRequest = null
                    model.bulkEpisodes(ids, BrinkBulkAction.Download)
                }) { Text(stringResource(R.string.brink_p15_download_all)) }
            },
            dismissButton = if (ids.isEmpty()) null else ({ TextButton(shapes = ButtonDefaults.shapes(), onClick = { downloadRequest = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } }))
    }
    deleteRequest?.let { key ->
        val name = folders.firstOrNull { it.key == key }?.title
            ?: state.smartPlaylists.firstOrNull { "smart:${it.id}" == key }?.name ?: state.playlists.firstOrNull { "manual:${it.id}" == key }?.name.orEmpty()
        BrinkAlertDialog(onDismissRequest = { deleteRequest = null }, title = { Text(stringResource(R.string.brink_label_delete, name)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = writable, onClick = {
                feedback(BrinkHaptic.Confirm); deleteRequest = null
                if (key.startsWith("smart:")) model.deleteSmartPlaylist(key.removePrefix("smart:")) else model.deletePlaylist(key.removePrefix("manual:"))
            }) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { deleteRequest = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    if (deletingAll) BrinkAlertDialog(onDismissRequest = { deletingAll = false },
        title = { Text(stringResource(R.string.brink_p15_delete_all_playlists_title)) },
        text = { Text(stringResource(R.string.brink_p15_delete_all_playlists_body)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = writable, onClick = {
            feedback(BrinkHaptic.Confirm); deletingAll = false; reordering = false
            model.deleteAllPlaylists()
        }) { Text(stringResource(R.string.brink_p15_delete_all_playlists)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { deletingAll = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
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
    smartCovers: List<BrinkFolderCover>, modifier: Modifier, accent: Color?, totalSeconds: Long?,
    actions: (@Composable (() -> Unit) -> Unit)?, onOpen: () -> Unit) {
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
    val episodes = count?.let { pluralStringResource(R.plurals.brink_queue_episodes, it, it) }
    BrinkFolderTile(
        title = folder.title,
        subtitle = when {
            episodes == null -> stringResource(R.string.brink_playlist_smart)
            totalSeconds == null || totalSeconds <= 0 -> episodes
            else -> "$episodes · " + stringResource(R.string.brink_p15_total, brinkDuration(totalSeconds * 1000))
        },
        previews = if (folder.smartRules == null) covers else smartCovers,
        constrained = device.constrained,
        modifier = modifier,
        accent = accent,
        actions = actions,
        onOpen = onOpen,
    )
}
