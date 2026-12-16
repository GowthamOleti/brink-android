package club.cred.brink

import android.content.Context
import java.util.Locale

internal object BrinkPlaylistComposerPolicy {
    val defaultRules = BrinkSmartRules(status = BrinkSmartStatus.Unfinished)

    // Sort, limit and playlist length arrange or cap entries; a rule must first describe which episodes to collect.
    fun createsSmartPlaylist(rules: BrinkSmartRules): Boolean =
        rules.copy(sort = defaultRules.sort, resultLimit = null, playlistMinutes = null) != defaultRules
}

internal object BrinkPlaylistGenres {
    fun key(name: String): String = name.trim().lowercase(Locale.ROOT)

    private fun labels(show: Show): List<String> = show.genres.ifEmpty { listOf(show.category) }
        .mapNotNull(BrinkShowGenres::label).distinctBy(::key)

    fun matches(show: Show, selected: Set<String>): Boolean =
        selected.isEmpty() || labels(show).any { genre -> selected.any { key(it) == key(genre) } }

    /** Rank by distinct followed shows, with stable tie-breaking across devices. */
    fun available(shows: List<Show>): List<String> {
        val counts = HashMap<String, Int>()
        val names = HashMap<String, String>()
        shows.forEach { show ->
            for (genre in labels(show)) {
                val key = key(genre)
                counts.merge(key, 1, Int::plus)
                names.merge(key, genre) { a, b -> minOf(a, b) }
            }
        }
        return counts.keys.sortedWith(compareByDescending<String> { counts[it] }.thenBy { it }).map(names::getValue)
    }

    fun fromShows(shows: List<Show>): (String) -> Set<String> {
        val keys by lazy { shows.associate { it.id to labels(it).mapTo(HashSet(), ::key) } }
        return { keys[it].orEmpty() }
    }

    /** Invoked only for genre rules. The catalog header is enough for each show. */
    fun fromCatalog(context: Context): (String) -> Set<String> {
        val keys = HashMap<String, Set<String>>()
        return { id -> keys.getOrPut(id) {
            val show = runCatching { BrinkCatalogCodec.show(BrinkCatalogStore.header(context, id), emptyList()) }.getOrNull()
            show?.let { labels(it).mapTo(HashSet(), ::key) }.orEmpty()
        } }
    }
}
