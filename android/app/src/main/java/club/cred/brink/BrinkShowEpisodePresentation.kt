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
    val error: String?, val more: () -> Unit, val retry: () -> Unit, val previewAt: (Int) -> Episode?,
) {
    val total: Int get() = index?.count ?: 0
    val rowCount: Int get() = index?.rowCount(visibleCount) ?: 0
    val hasMore: Boolean get() = visibleCount < total
}

/** The list keeps its stable keys while only nearby pages hold decoded previews. */
@Composable
internal fun rememberBrinkShowEpisodes(show: Show, filter: String, state: BrinkState, model: BrinkViewModel,
    listState: LazyListState, firstEpisodeRow: Int, includeArchived: Boolean = false, includeGroupHeaders: Boolean = true): BrinkShowEpisodePresentation {
    val context = LocalContext.current
    val legacyOrder = state.showPreferences[show.id]?.sortOrder ?: BrinkShowSortOrder.Newest
    val epoch = BrinkStorage.restoreEpoch()
    var refresh by remember(show.id) { mutableIntStateOf(0) }
    var settingsError by remember(show.id, epoch) { mutableStateOf<String?>(null) }
    val display by key(show.id, epoch) { produceState<BrinkShowDisplaySettings?>(null, legacyOrder, state.showDisplayVersion, refresh) {
        settingsError = null
        try {
            value = withContext(Dispatchers.IO) { BrinkShowDisplayStore.effective(context, show.id, legacyOrder).settings }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { settingsError = "Episode display settings could not load." }
    } }
    val grouping = display?.grouping
    val archived = if (filter == "Completed" || includeArchived && filter == "Episodes") emptySet() else state.archived
    val completed = if (filter == "Episodes" || filter == "Completed" || filter == "In progress" ||
        grouping == BrinkShowEpisodeGrouping.Unplayed) state.completed else emptySet()
    val liked = if (filter == "Liked" || grouping == BrinkShowEpisodeGrouping.Liked) state.liked else emptySet()
    val downloads = if (grouping == BrinkShowEpisodeGrouping.Downloaded) state.downloads else emptyMap()
    val resumes = if (filter == "In progress") state.resumes else emptyMap()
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
        (filter != "In progress" || inProgress != null)
    val membership = remember(completed, archived, liked, downloaded, inProgress, membershipReady) {
        if (membershipReady) BrinkShowEpisodeQueryContext(completed, archived, liked, inProgress.orEmpty(), downloaded.orEmpty()) else null
    }
    var visibleLimit by rememberSaveable(show.id, filter) {
        mutableIntStateOf(BrinkEpisodePaging.PAGE_SIZE)
    }
    var index by remember(show.id, epoch, filter, display) { mutableStateOf<BrinkShowEpisodeQueries.BrowseIndex?>(null) }
    var error by remember(show.id, epoch, filter, display) { mutableStateOf<String?>(null) }
    LaunchedEffect(show.id, state.catalogVersion, state.restoring, epoch, filter, display, membership, refresh) {
        val settings = display ?: return@LaunchedEffect
        val members = membership ?: return@LaunchedEffect
        error = null
        try {
            val query = BrinkShowEpisodeQuery(filter, settings, UUID.randomUUID().toString())
            index = model.indexShowEpisodes(show.id, query, members)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Episodes could not load. Try again." }
    }
    val total = index?.count ?: 0
    val visible = minOf(visibleLimit, total)
    val pageSize = BrinkEpisodePaging.PAGE_SIZE
    val loadedPages = remember(index) { mutableStateMapOf<Int, List<Episode>>() }
    var pageError by remember(index) { mutableStateOf<String?>(null) }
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
            val through = (last + 6).coerceIn(first.coerceAtMost(visible - 1), visible - 1) / pageSize
            at to through
        }.collectLatest { (first, last) ->
            val keep = maxOf(0, first - 1)..maxOf(first, last)
            loadedPages.keys.toList().filterNot { it in keep }.forEach(loadedPages::remove)
            pageError = null
            try {
                for (page in first..last) if (page !in loadedPages) {
                    val start = page * pageSize
                    loadedPages[page] = model.showEpisodePreviews(show.id, active, start, minOf(visible, start + pageSize))
                }
                // Returning upward should hydrate the adjacent newer page before its first row enters.
                if (first > 0 && first - 1 !in loadedPages) {
                    loadedPages[first - 1] = model.showEpisodePreviews(show.id, active, (first - 1) * pageSize, first * pageSize)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (active.generation == BrinkStorage.playbackRevision().library) pageError = "Episodes could not load. Try again."
            }
        }
    }
    return BrinkShowEpisodePresentation(index, visible, index == null && settingsError == null && error == null,
        settingsError ?: error ?: pageError,
        more = { visibleLimit = BrinkEpisodePaging.next(visibleLimit, total) },
        retry = { refresh++ },
        previewAt = { loadedPages[it / pageSize]?.getOrNull(it % pageSize) })
}
