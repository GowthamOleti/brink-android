package club.cred.brink

import android.app.DownloadManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal data class BrinkShowEpisodePresentation(
    val index: BrinkShowEpisodeQueries.BrowseIndex?, val visibleCount: Int, val loading: Boolean,
    @androidx.annotation.StringRes val error: Int?, val more: () -> Unit, val retry: () -> Unit, val previewAt: (Int) -> Episode?,
) {
    val total: Int get() = index?.count ?: 0
    val rowCount: Int get() = index?.rowCount(visibleCount) ?: 0
    val hasMore: Boolean get() = visibleCount < total
}

private class ShowWindow(
    val key: String,
    val display: BrinkShowDisplaySettings,
    val index: BrinkShowEpisodeQueries.BrowseIndex,
    val previews: BrinkShowPreviewWindow,
)

/** The list keeps its stable keys while only nearby pages hold decoded previews. */
@Composable
internal fun rememberBrinkShowEpisodes(show: Show, filter: BrinkShowFilter, state: BrinkState, model: BrinkViewModel,
    listState: LazyListState, firstEpisodeRow: Int, includeArchived: Boolean = false, includeGroupHeaders: Boolean = true,
    season: Int? = null): BrinkShowEpisodePresentation {
    val context = LocalContext.current
    val legacyOrder = state.showPreferences[show.id]?.sortOrder ?: BrinkShowSortOrder.Newest
    val epoch = BrinkStorage.restoreEpoch()
    var refresh by remember(show.id) { mutableIntStateOf(0) }
    var settingsError by remember(show.id, epoch) { mutableStateOf<Int?>(null) }
    val memoryKey = remember(show.id, epoch, filter, includeArchived, season) { BrinkPageMemory.key("show:${show.id}:${filter.key}:$includeArchived:${season ?: 0}") }
    val memory = remember(memoryKey) { BrinkShowPageMemory.get(memoryKey) }
    val display by key(show.id, epoch) { produceState(memory?.display, legacyOrder, state.showDisplayVersion, refresh) {
        settingsError = null
        try {
            value = withContext(Dispatchers.IO) { BrinkShowDisplayStore.effective(context, show.id, legacyOrder).settings }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { settingsError = R.string.brink_ui2_episode_display_failed }
    } }
    val grouping = display?.grouping
    val archived = if (filter == BrinkShowFilter.Completed || includeArchived && filter == BrinkShowFilter.Episodes) emptySet() else state.archived
    val completed = if (filter == BrinkShowFilter.Episodes || filter == BrinkShowFilter.Completed || filter == BrinkShowFilter.InProgress ||
        grouping == BrinkShowEpisodeGrouping.Unplayed) state.completed else emptySet()
    val liked = if (filter == BrinkShowFilter.Liked || grouping == BrinkShowEpisodeGrouping.Liked) state.liked else emptySet()
    val downloads = if (grouping == BrinkShowEpisodeGrouping.Downloaded) state.downloads else emptyMap()
    val resumes = if (filter == BrinkShowFilter.InProgress) state.resumes else emptyMap()
    val downloaded by key(grouping) { produceState<Set<String>?>(null, downloads) {
        value = if (downloads.isEmpty()) emptySet() else withContext(Dispatchers.Default) {
            downloads.asSequence().filter { it.value.status == DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet()
        }
    } }
    val inProgress by key(filter) { produceState<Set<String>?>(null, resumes) {
        value = if (resumes.isEmpty()) emptySet() else withContext(Dispatchers.Default) {
            resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet()
        }
    } }
    val membershipReady = (grouping != BrinkShowEpisodeGrouping.Downloaded || downloaded != null) &&
        (filter != BrinkShowFilter.InProgress || inProgress != null)
    val membership = remember(completed, archived, liked, downloaded, inProgress, membershipReady) {
        if (membershipReady) BrinkShowEpisodeQueryContext(completed, archived, liked, inProgress.orEmpty(), downloaded.orEmpty()) else null
    }
    var visibleLimit by rememberSaveable(show.id, filter, season) {
        mutableIntStateOf(BrinkEpisodePaging.PAGE_SIZE)
    }
    // Keep the last committed rows until the next filter has real cards to lay out. The key
    // travels with its index so leaving during a query cannot cache rows under another filter.
    val pageSize = BrinkEpisodePaging.PAGE_SIZE
    var shown by remember(show.id, epoch) {
        mutableStateOf(memory?.let { ShowWindow(memoryKey, it.display, it.index, BrinkShowPreviewWindow(it.previews)) })
    }
    var error by remember(memoryKey, display) { mutableStateOf<Int?>(null) }
    LaunchedEffect(memoryKey, state.catalogVersion, state.restoring, display, membership, refresh) {
        val settings = display ?: return@LaunchedEffect
        val members = membership ?: return@LaunchedEffect
        error = null
        try {
            val query = BrinkShowEpisodeQuery(filter.key, settings, UUID.randomUUID().toString(), season)
            val next = model.indexShowEpisodes(show.id, query, members)
            val old = shown
            val changing = old != null && (old.key != memoryKey || old.display != settings)
            val first = if (changing && next.count > 0)
                model.showEpisodePreviews(show.id, next, 0, minOf(pageSize, next.count)) else null
            val previews = BrinkShowPreviewWindow(old?.previews?.retained().orEmpty())
            if (first != null) previews.pages[0] = previews.reuse(first)
            shown = ShowWindow(memoryKey, settings, next, previews)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = R.string.brink_ui2_episodes_failed }
    }
    val committed = shown
    DisposableEffect(committed) {
        onDispose {
            if (committed != null && epoch == BrinkStorage.restoreEpoch()) {
                BrinkShowPageMemory.put(committed.key, BrinkShowPageMemory.Page(
                    committed.display, committed.index, committed.previews.retained()))
            }
        }
    }
    val activeWindow = committed?.takeIf { error == null || it.key == memoryKey && it.display == display }
    val index = activeWindow?.index
    val total = index?.count ?: 0
    val visible = minOf(visibleLimit, total)
    val window = activeWindow?.previews ?: remember { BrinkShowPreviewWindow() }
    val loadedPages = window.pages
    var pageError by remember(index) { mutableStateOf<Int?>(null) }
    LaunchedEffect(index, visible, listState, firstEpisodeRow, refresh) {
        val active = index ?: return@LaunchedEffect
        if (visible == 0) return@LaunchedEffect
        snapshotFlow {
            val items = listState.layoutInfo.visibleItemsInfo
            val firstRow = (items.firstOrNull()?.index ?: firstEpisodeRow) - firstEpisodeRow
            val lastRow = (items.lastOrNull()?.index ?: firstEpisodeRow) - firstEpisodeRow
            val first = if (includeGroupHeaders) active.episodePosition(firstRow) else firstRow.coerceIn(0, active.count)
            val last = if (includeGroupHeaders) active.episodePosition(lastRow) else lastRow.coerceIn(0, active.count)
            val at = first.coerceAtMost(visible - 1) / pageSize
            // Half a page of look-ahead: a fling must not outrun the next page's decode.
            val through = (last + pageSize / 2).coerceIn(first.coerceAtMost(visible - 1), visible - 1) / pageSize
            at to through
        }.collectLatest { (first, last) ->
            val keep = maxOf(0, first - 1)..maxOf(first, last)
            loadedPages.keys.toList().filterNot { it in keep }.forEach(loadedPages::remove)
            pageError = null
            try {
                for (page in first..last) if (page !in loadedPages) {
                    val start = page * pageSize
                    loadedPages[page] = window.reuse(model.showEpisodePreviews(show.id, active, start, minOf(visible, start + pageSize)))
                }
                window.carried = emptyMap()
                // Returning upward should hydrate the adjacent newer page before its first row enters.
                if (first > 0 && first - 1 !in loadedPages) {
                    loadedPages[first - 1] = window.reuse(model.showEpisodePreviews(show.id, active, (first - 1) * pageSize, first * pageSize))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (active.generation == BrinkStorage.playbackRevision().library) pageError = R.string.brink_ui2_episodes_failed
            }
        }
    }
    return BrinkShowEpisodePresentation(index, visible, index == null && settingsError == null && error == null,
        settingsError ?: error ?: pageError,
        more = { visibleLimit = BrinkEpisodePaging.next(visibleLimit, total) },
        retry = { refresh++ },
        previewAt = { position -> loadedPages[position / pageSize]?.getOrNull(position % pageSize)
            ?: index?.takeIf { position in 0 until it.count }?.let { window.carried[it.idAt(position)] } })
}

/** The last few show pages' episode order and on-screen previews, so Back to a show restores its scroll. */
internal object BrinkShowPageMemory {
    class Page(val display: BrinkShowDisplaySettings, val index: BrinkShowEpisodeQueries.BrowseIndex, val previews: Map<String, Episode>)
    private val pages = android.util.LruCache<String, Page>(3)
    fun get(key: String): Page? = pages.get(key)
    fun put(key: String, page: Page) { pages.put(key, page) }
    fun clear() = pages.evictAll()
}

/** Decoded previews near the viewport, plus the previous index's previews until this index's pages load. */
@Stable
internal class BrinkShowPreviewWindow(carried: Map<String, Episode> = emptyMap()) {
    val pages = mutableStateMapOf<Int, List<Episode>>()
    var carried by mutableStateOf(carried)

    /** Previews worth carrying into the next index: what this window still carries (its own load may
     * have been interrupted), overridden by what it loaded. Carried previews clear once a load completes. */
    fun retained(): Map<String, Episode> {
        if (pages.isEmpty()) return carried
        val byId = HashMap<String, Episode>(carried)
        pages.values.forEach { page -> page.forEach { byId[it.id] = it } }
        return byId
    }

    /** Keep the carried instance of an unchanged preview, so its row can skip recomposition. */
    fun reuse(page: List<Episode>): List<Episode> {
        val previous = carried
        if (previous.isEmpty()) return page
        return page.map { fresh -> previous[fresh.id]?.takeIf { it == fresh } ?: fresh }
    }
}

/** One season of a show and how many episodes it has; the season chip's picker. */
internal data class BrinkShowSeason(val number: Int, val count: Int)

/** Seasons from the show's lightweight browse keys, read off the main thread; empty for an unseasoned feed. */
@Composable
internal fun rememberBrinkShowSeasons(showId: String, catalogVersion: Long, model: BrinkViewModel): List<BrinkShowSeason> {
    val seasons by produceState(emptyList<BrinkShowSeason>(), showId, catalogVersion) {
        try {
            value = model.readCatalog { app, check ->
                if (!BrinkCatalogStore.containsShow(app, showId)) emptyList() else {
                    val counts = HashMap<Int, Int>()
                    BrinkCatalogStore.browseKeys(app, showId, check).forEach { key ->
                        key.seasonNumber?.takeIf { it > 0 }?.let { counts[it] = (counts[it] ?: 0) + 1 }
                    }
                    counts.entries.sortedBy { it.key }.map { BrinkShowSeason(it.key, it.value) }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Keep the last seasons. */ }
    }
    return seasons
}
