package club.cred.brink.wear

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.*
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol

@Composable
internal fun BrinkWatchBrowseScreen(state: BrinkPhoneBrowseUi?, saved: List<BrinkWatchEpisode>, phoneTransfer: Boolean,
    onFolder: (String) -> Unit, onPage: (Int) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    ListScreen {
        item { ListHeader { Text("Phone library") } }
        if (state == null || state.loading) item { Text("Loading from phone…", textAlign = TextAlign.Center) }
        else if (state.error.isNotEmpty()) {
            item { Text(state.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
            item { FilledTonalButton(onClick = { onPage(state.request?.offset ?: 0) }, modifier = Modifier.fillMaxWidth(), label = { Text("Try again") }) }
        } else {
            val page = state.page
            if (page?.entries.isNullOrEmpty()) item { Text("No episodes in this window. Add podcasts on your phone, or open the next window.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
            page?.entries?.forEach { entry -> item {
                val episode = entry.episode
                if (episode == null) FilledTonalButton(onClick = { onFolder(entry.folderId) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) })
                else {
                    val existing = saved.firstOrNull { it.id == episode.id }
                    FilledTonalButton(onClick = { onEpisode(episode) }, modifier = Modifier.fillMaxWidth(),
                        enabled = existing != null || (episode.downloadable || phoneTransfer) && saved.size < BrinkWatchStoragePolicy.MAX_EPISODES,
                        label = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text(if (existing != null) "Saved · ${BrinkWatchFormat.saved(existing)}" else if (!episode.downloadable && !phoneTransfer) "Available on phone" else if (saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES) "Watch storage limit reached" else if (!episode.downloadable) "Copy phone download" else "Save to watch · ${episode.showTitle}", maxLines = 2, overflow = TextOverflow.Ellipsis) })
                }
            } }
            if ((page?.request?.offset ?: 0) > 0) item {
                FilledTonalButton(onClick = { onPage((requireNotNull(page).request.offset - BrinkWearProtocol.BROWSE_PAGE_SIZE).coerceAtLeast(0)) },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Previous page") })
            }
            if (page != null && page.nextOffset >= 0) item {
                FilledTonalButton(onClick = { onPage(page.nextOffset) }, modifier = Modifier.fillMaxWidth(), label = { Text("Next page") })
            }
        }
    }
}
