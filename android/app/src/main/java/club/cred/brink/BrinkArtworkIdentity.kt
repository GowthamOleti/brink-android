package club.cred.brink

import java.net.URI

/** Size variants of the same cover should not add a redundant second image to the player header. */
internal object BrinkArtworkIdentity {
    private val sizeSegment = Regex("/\\d+x\\d+bb(?:-\\d+)?\\.", RegexOption.IGNORE_CASE)
    private val sizeQueryParams = setOf("w", "h", "width", "height", "size")

    fun same(episode: Episode, show: Show?): Boolean {
        if (show == null) return true
        if (episode.artworkUrl.isBlank()) return episode.artwork == show.artwork
        if (show.artworkUrl.isBlank()) return false
        return normalized(episode.artworkUrl) == normalized(show.artworkUrl)
    }
    private fun normalized(raw: String): String = runCatching {
        val uri = URI(raw)
        val path = uri.path.orEmpty().replace(sizeSegment, "/size.")
        val query = uri.rawQuery.orEmpty().split('&').filter { part ->
            part.substringBefore('=').lowercase() !in sizeQueryParams
        }.filter { it.isNotEmpty() }.sorted().joinToString("&")
        "${uri.host?.lowercase()}$path?$query"
    }.getOrDefault(raw)
}
