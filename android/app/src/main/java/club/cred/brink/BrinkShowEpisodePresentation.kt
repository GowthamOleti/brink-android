package club.cred.brink

import android.app.DownloadManager
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BrinkShowEpisodePresentation(
    val pages: List<BrinkShowEpisodePage>, val episodes: List<Episode>, val total: Int,
    val loading: Boolean, val hasMore: Boolean, val error: String?,
    val display: BrinkShowDisplaySettings?, val more: () -> Unit, val retry: () -> Unit,
)

/** Visible preview pages only; sort scans and publisher/catalogue IO never run in composition. */
@Composable
internal fun rememberBrinkShowEpisodes(show: Show, filter: String, state: BrinkState, model: BrinkViewModel,
    includeArchived: Boolean = false): BrinkShowEpisodePresentation {
    val context = LocalContext.current
    val legacyOrder = state.showPreferences[show.id]?.sortOrder ?: BrinkShowSortOrder.Newest
    var settingsError by remember(show.id) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val displayKey = Triple(show.id, legacyOrder, state.showDisplayVersion)
    val displayRead by produceState<Pair<Triple<String, BrinkShowSortOrder, Long>, BrinkShowDisplaySettings>?>(null, displayKey, refresh) {
        value = null; settingsError = null
        try { value = displayKey to withContext(Dispatchers.IO) { BrinkShowDisplayStore.effective(context, show.id, legacyOrder).settings } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { settingsError = "Episode display settings could not load." }
    }
    val display = displayRead?.takeIf { it.first == displayKey }?.second
    val downloaded = remember(state.downloads) { state.downloads.filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys.toSet() }
    val inProgress = remember(state.resumes) { state.resumes.filterValues { it.positionMs > 0 }.keys.toSet() }
    // Show archived: the Episodes list keeps archived episodes alongside unplayed ones (Pocket Casts "Show archived").
    val archivedForFilter = if (includeArchived && filter == "Episodes") emptySet() else state.archived
    val membership = remember(state.completed, archivedForFilter, state.liked, downloaded, inProgress) {
        BrinkShowEpisodeQueryContext(state.completed, archivedForFilter, state.liked, inProgress, downloaded)
    }
    // Structure = what decides row order and paging. Membership/catalogue/refresh changes keep the
    // structure, so the loaded pages stay visible and are rebuilt off-screen instead of collapsing
    // the list back to page one whenever an episode is liked, completed or finishes downloading.
    val structure = remember(show.id, filter, display) { UUID.randomUUID().toString() }
    val token = remember(structure, show.episodes, membership, refresh) { UUID.randomUUID().toString() }
    var requestedPages by rememberSaveable(show.id, filter, display?.sort?.name, display?.grouping?.name) { mutableIntStateOf(1) }
    var loadedStructure by remember { mutableStateOf("") }
    var loadedToken by remember { mutableStateOf("") }
    var pages by remember { mutableStateOf(emptyList<BrinkShowEpisodePage>()) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var staleRetries by remember(show.id) { mutableIntStateOf(0) }
    LaunchedEffect(token, requestedPages, display) {
        val settings = display ?: return@LaunchedEffect
        if (loadedStructure != structure) { pages = emptyList(); loadedStructure = structure; loadedToken = token; requestedPages = 1 }
        // Same structure, new token: requery as many pages as are shown, then swap them in at once.
        val swap = loadedToken != token
        error = null; working = true
        try {
            var loaded = if (swap) emptyList() else pages
            val target = if (swap) maxOf(requestedPages, pages.size) else requestedPages
            while (loaded.size < target) {
                val cursor = loaded.lastOrNull()?.nextCursor
                if (loaded.isNotEmpty() && cursor == null) break
                val page = model.showEpisodePage(show.id, BrinkShowEpisodeQuery(filter, settings, token), cursor, membership)
                loaded = loaded + page
                if (!swap) pages = loaded
            }
            if (swap) { pages = loaded; loadedToken = token }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (failure is IllegalArgumentException && failure.message.orEmpty().contains("catalogue changed") && staleRetries == 0) {
                staleRetries++; requestedPages = 1; refresh++
            } else error = "Episodes changed or could not load. Try again."
        } finally { working = false }
    }
    val visible = if (loadedStructure == structure) pages else emptyList()
    val episodes = remember(visible) { visible.flatMap { it.episodes } }
    val loading = display == null && settingsError == null || working || loadedStructure != structure && settingsError == null
    val hasMore = visible.lastOrNull()?.nextCursor != null
    return BrinkShowEpisodePresentation(visible, episodes, visible.lastOrNull()?.matchingCount ?: 0, loading, hasMore,
        settingsError ?: error, display,
        more = { if (!loading && error == null && hasMore) requestedPages++ },
        retry = { staleRetries = 0; requestedPages = 1; refresh++ })
}
