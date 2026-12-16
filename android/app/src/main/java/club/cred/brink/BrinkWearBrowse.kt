package club.cred.brink

import android.content.Context
import club.cred.brink.wear.protocol.*

/** Reuses the on-device, bounded car library tree. No feed refresh, artwork, body text or account. */
internal object BrinkWearBrowseReader {
    private val branches = setOf("upnext", "releases", "podcasts", "playlists", "library", "folder", "show", "manual", "smart", "downloads", "liked", "history", "continue", "files", "search")
    fun page(context: Context, request: BrinkWearBrowseRequest): BrinkWearBrowsePage = BrinkStorage.transaction(context) {
        if (BrinkStorage.restoring) return@transaction BrinkWearBrowsePage(request, emptyList(), error = context.getString(R.string.brink_ui2_wear_library_restoring))
        require(request.parentId == BrinkAutoBrowseRepository.ROOT || BrinkAutoBrowseRepository.parse(request.parentId)?.kind in branches)
        val rows = BrinkAutoBrowseRepository(context).children(request.parentId, includePlayed = true)
        val window = rows.drop(request.offset).take(BrinkWearProtocol.BROWSE_PAGE_SIZE)
        val entries = window.mapNotNull { item ->
            if (item.mediaMetadata.isBrowsable == true) {
                if (item.mediaId.length > BrinkWearProtocol.MAX_BROWSE_NODE) null
                else BrinkWearBrowseEntry(item.mediaId, item.mediaMetadata.title?.toString().orEmpty())
            } else {
                val id = BrinkAutoBrowseRepository.parse(item.mediaId)?.takeIf { it.kind == "episode" }?.id ?: return@mapNotNull null
                if (id.length > BrinkWearProtocol.MAX_ID || id.any(Char::isISOControl)) return@mapNotNull null
                BrinkCatalogStore.preview(context, id)?.let { BrinkWearBrowseEntry(episode = BrinkWearRemoteMapping.episode(it)) }
            }
        }
        val next = (request.offset + window.size).takeIf { it < rows.size && it > request.offset } ?: -1
        BrinkWearBrowsePage(request, entries, next)
    }
}
