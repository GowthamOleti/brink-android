package club.cred.brink

import java.net.URI
import java.util.Locale

/**
 * Whether two feed links name the same podcast. Saved shows were matched by exact feed URL, but Apple's directory,
 * OPML files, share links and the linked library spell one feed differently (http or https, host case, a default
 * port, a trailing slash), so a show could be followed again under a second ID: Lenny's Podcast was followed three
 * times. This key is for comparing only; requests still use the saved URL.
 */
internal object BrinkFeedIdentity {
    fun key(raw: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port == -1 || uri.port == 80 || uri.port == 443) "" else ":${uri.port}"
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return host + port + uri.rawPath.orEmpty().trimEnd('/') + query
    }

    fun same(left: String, right: String): Boolean = key(left)?.let { it == key(right) } == true

    /** The saved show for [feedUrl], preferring a followed copy when a feed was already saved twice. */
    fun find(shows: Iterable<Show>, feedUrl: String, followed: Set<String> = emptySet()): Show? {
        val key = key(feedUrl) ?: return null
        // Opening a show runs this on the main thread over the whole library: only links on the same host are parsed.
        val host = key.substringBefore('/').substringBefore('?').substringBefore(':')
        var match: Show? = null
        for (show in shows) {
            if (show.feedUrl != feedUrl && (!show.feedUrl.contains(host, ignoreCase = true) || key(show.feedUrl) != key)) continue
            if (show.id in followed) return show
            if (match == null) match = show
        }
        return match
    }

    /** One feed followed under several show IDs: the copy to keep and the follows to drop. */
    data class DuplicateFollow(val keep: String, val drop: List<String>)

    /**
     * Followed shows that are the same feed. The kept copy is the one with show settings of its own (folder, speed,
     * retention: [customised]) when exactly one has them, else the most complete header (artwork, description, a
     * real title), then the smallest ID. Every input here is synced library data, so two phones pick the same copy and
     * their sync merges agree. A feed with settings on more than one copy is left alone: merging those would
     * silently drop one set of choices.
     */
    fun duplicateFollows(shows: List<Show>, followed: Set<String>, customised: (String) -> Boolean): List<DuplicateFollow> {
        val groups = shows.asSequence().filter { it.id in followed && it.id != "local-files" }
            .groupBy { key(it.feedUrl) }.filterKeys { it != null }.values.filter { group -> group.distinctBy { it.id }.size > 1 }
        return groups.mapNotNull { copies ->
            val group = copies.distinctBy { it.id }
            val own = group.filter { customised(it.id) }
            if (own.size > 1) return@mapNotNull null
            // Only synced, stable data picks the keeper. Artwork, description and title come from each phone's own
            // feed refresh, so two phones could briefly disagree, each drop the other's keeper, have sync restore
            // both and fold again, republishing until their headers converged. The kept copy is refreshed after the
            // merge, so an artwork-less keeper fills in.
            val keep = own.singleOrNull() ?: group.minBy { it.id }
            DuplicateFollow(keep.id, group.map { it.id }.filter { it != keep.id }.sorted())
        }
    }

    /** Feed key → show ID for a batch of lookups, a followed copy winning over an unfollowed one. */
    fun ids(shows: Iterable<Show>, followed: Set<String> = emptySet()): MutableMap<String, String> {
        val ids = HashMap<String, String>()
        for (show in shows) {
            val key = key(show.feedUrl) ?: continue
            val previous = ids[key]
            if (previous == null || (previous !in followed && show.id in followed)) ids[key] = show.id
        }
        return ids
    }
}
