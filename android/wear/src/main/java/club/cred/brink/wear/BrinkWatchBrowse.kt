package club.cred.brink.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.CircularProgressIndicator
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol

@Composable
internal fun BrinkWatchBrowseScreen(title: String, state: BrinkPhoneBrowseUi?, saved: List<BrinkWatchEpisode>, phoneTransfer: Boolean,
    onFolder: (String, String) -> Unit, onPage: (Int) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val page = state?.page?.takeIf { !state.loading && state.error.isEmpty() }
    // The next page is the natural main action at the end of a long listing.
    val edge: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = page?.takeIf { it.nextOffset >= 0 }?.let { ready ->
        { WatchEdgeButton(stringResource(R.string.brink_watch_next_page)) { onPage(ready.nextOffset) } }
    }
    key(state?.request?.offset ?: 0) { ListScreen(edgeButton = edge) {
        WatchHeader(title)
        if (state == null || state.loading) item { CircularProgressIndicator() }
        else if (state.error.isNotEmpty()) {
            watchNote(state.error)
            item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again), scope = this) { onPage(state.request?.offset ?: 0) } }
        } else {
            if (page?.entries.isNullOrEmpty()) watchNote(if (page != null && page.nextOffset >= 0) "No episodes on this page" else "No episodes found")
            page?.entries?.forEach { entry -> item {
                val episode = entry.episode
                if (episode == null) WatchCatalogRow(entry.title, icon = R.drawable.ic_library, scope = this) { onFolder(entry.folderId, entry.title) }
                else {
                    val existing = saved.firstOrNull { it.id == episode.id }
                    WatchCatalogRow(episode.title,
                        if (existing != null) "Saved · ${BrinkWatchFormat.saved(existing)}" else if (!episode.downloadable && !phoneTransfer) "Available on phone" else if (saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES) "Watch storage limit reached" else if (!episode.downloadable) "Copy phone download" else "Save to watch · ${episode.showTitle}",
                        if (existing == null) R.drawable.ic_download else R.drawable.ic_watch, this,
                        enabled = existing != null || (episode.downloadable || phoneTransfer) && saved.size < BrinkWatchStoragePolicy.MAX_EPISODES,
                        detailLines = 2) { onEpisode(episode) }
                }
            } }
            if ((page?.request?.offset ?: 0) > 0) item {
                WatchCatalogRow(stringResource(R.string.brink_watch_previous_page), scope = this) {
                    onPage((requireNotNull(page).request.offset - BrinkWearProtocol.BROWSE_PAGE_SIZE).coerceAtLeast(0))
                }
            }
        }
    } }
}
