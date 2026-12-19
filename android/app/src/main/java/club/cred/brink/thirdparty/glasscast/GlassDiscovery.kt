// SPDX-License-Identifier: GPL-3.0-only
// GlassCast by anixitea and contributors, aeb3df2. Modified for Brink 2026-12-17.
// See assets/licenses/glasscast/NOTICE.txt for provenance and changes.
package club.cred.brink.thirdparty.glasscast

private val DiscoverGenres = listOf(
    1303 to "Comedy", 1489 to "News", 1324 to "Society", 1318 to "Technology",
    1304 to "Education", 1320 to "Fiction", 1488 to "True Crime", 1310 to "Music",
    1545 to "Sports", 1512 to "Health", 1321 to "Business", 1533 to "Science",
    1301 to "Arts", 1314 to "Religion", 1487 to "History", 1309 to "TV & Film",
    1305 to "Kids & Family", 1502 to "Leisure", 1511 to "Government"
)

private val SubCategoryHints = mapOf(
    "documentary" to 1324, "personal journals" to 1324, "relationships" to 1324,
    "philosophy" to 1324, "places & travel" to 1324, "film" to 1309, "tv" to 1309,
    "commentary" to 1489, "politics" to 1489, "daily news" to 1489
)

internal fun genreFor(category: String): Int? {
    val c = category.lowercase()
    DiscoverGenres.firstOrNull { (_, label) -> c.contains(label.lowercase()) }?.let { return it.first }
    return SubCategoryHints.entries.firstOrNull { c.contains(it.key) }?.value
}

internal object GlassDiscovery {
    data class Feed(val url: String, val title: String, val categories: List<String>, val lastPlayedAt: Long)

    fun genres(feeds: List<Feed>, round: Int, now: Long): List<Int> {
        val scores = mutableMapOf<Int, Double>()
        feeds.forEach { feed ->
            val weight = if (now - feed.lastPlayedAt < 14L * 86_400_000) 3.0 else 1.0
            feed.categories
                .mapNotNull { genreFor(it) }
                .distinct()
                .forEach { id -> scores[id] = (scores[id] ?: 0.0) + weight }
        }

        val ranked = scores.entries.sortedByDescending { it.value }.map { it.key }
        // Round 0 is your three strongest genres. Each refresh rotates in one more
        // from further down the list, so a refresh brings a genuinely new shelf.
        val wildcard = if (round > 0 && ranked.size > 3) ranked[3 + (round - 1) % (ranked.size - 3)] else null
        return (ranked.take(3) + listOfNotNull(wildcard))
            .ifEmpty { listOf(1303, 1489) } // nothing known yet: two broad starting points

    }

    fun <T> dealt(rows: List<T>, round: Int, seed: Int): List<T> =
        if (round == 0) rows.take(15) else rows.shuffled(kotlin.random.Random(round * 7919 + seed)).take(15)
}
