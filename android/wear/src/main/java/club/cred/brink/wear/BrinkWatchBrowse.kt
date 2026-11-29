package club.cred.brink.wear

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.*
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol

@Composable
internal fun BrinkWatchBrowseScreen(title: String, state: BrinkPhoneBrowseUi?, saved: List<BrinkWatchEpisode>, phoneTransfer: Boolean,
    onFolder: (String, String) -> Unit, onPage: (Int) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val motion = rememberTransformationSpec()
    key(state?.request?.offset ?: 0) { ListScreen {
        item {
            ListHeader(modifier = Modifier.transformedHeight(this, motion), transformation = SurfaceTransformation(motion)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (state == null || state.loading) item { CircularProgressIndicator() }
        else if (state.error.isNotEmpty()) {
            item { Text(state.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
            item { FilledTonalButton(onClick = { onPage(state.request?.offset ?: 0) }, modifier = Modifier.fillMaxWidth(), label = { Text("Try again") }) }
        } else {
            val page = state.page
            if (page?.entries.isNullOrEmpty()) item {
                Text(if (page != null && page.nextOffset >= 0) "No episodes on this page" else "No episodes found",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
            }
            page?.entries?.forEach { entry -> item {
                val episode = entry.episode
                val modifier = Modifier.fillMaxWidth().transformedHeight(this, motion)
                if (episode == null) FilledTonalButton(onClick = { onFolder(entry.folderId, entry.title) }, modifier = modifier,
                    transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_library) },
                    label = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) })
                else {
                    val existing = saved.firstOrNull { it.id == episode.id }
                    FilledTonalButton(onClick = { onEpisode(episode) }, modifier = modifier,
                        transformation = SurfaceTransformation(motion),
                        icon = { WatchIcon(if (existing == null) R.drawable.ic_download else R.drawable.ic_watch) },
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
    } }
}
