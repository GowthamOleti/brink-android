package club.cred.brink

/**
 * The suggested smart playlists in Playlists (iPhone's six: Under 1 hour, Over 1 hour, a followed genre, New Releases,
 * In Progress, Liked) and how they stay single.
 *
 * Each suggestion used to be saved under a random ID. A quick second tap before the suggestion row went away, or the
 * same suggestion tapped on two phones, gave two "New Releases" lists, and library sync merges smart playlists by ID,
 * so it kept both. Suggestions now save under a fixed ID per template, which sync merges into one, and a duplicate
 * that is still the untouched default is folded away.
 */
internal object BrinkSmartPlaylistDefaults {
    enum class Template(val key: String, val rules: BrinkSmartRules) {
        // Same ID and rules as the "Under an hour" starter, so a seeded library doesn't offer it twice.
        UnderAnHour("under-an-hour", BrinkPlaylistComposerPolicy.defaultRules.copy(maxDurationSec = 3600)),
        // iPhone's over-an-hour preset starts one second past the hour, so an exact hour belongs to neither.
        OverAnHour("over-an-hour", BrinkPlaylistComposerPolicy.defaultRules.copy(minDurationSec = 3601)),
        NewReleases("new-releases", BrinkSmartRules(releasedWithinDays = 14)),
        InProgress("in-progress", BrinkSmartRules(status = BrinkSmartStatus.InProgress)),
        Liked("liked", BrinkSmartRules(likedOnly = true, includeArchived = true)),
        ;
        val id: String get() = "default-smart-$key"
    }

    private val defaultRules = Template.entries.mapTo(HashSet()) { it.rules }

    fun starters(followedShows: List<Show>, newReleases: String, underAnHour: String): List<BrinkSmartPlaylist> {
        val rules = BrinkPlaylistComposerPolicy.defaultRules
        return buildList {
            add(BrinkSmartPlaylist(Template.NewReleases.id, newReleases, rules.copy(releasedWithinDays = 14)))
            BrinkPlaylistGenres.available(followedShows).firstOrNull()?.let { genre ->
                add(BrinkSmartPlaylist("default-smart-top-genre", genre.take(80), rules.copy(genres = setOf(genre))))
            }
            add(BrinkSmartPlaylist("default-smart-under-an-hour", underAnHour, rules.copy(maxDurationSec = 3600)))
        }
    }

    /** iPhone's catalog example when no followed show names a genre. */
    const val FALLBACK_GENRE = "True Crime"

    /**
     * The genre suggestion: the most followed genre that has no single-genre playlist yet, then the next one. With no
     * genre metadata at all it offers [FALLBACK_GENRE], as iPhone does. Null when every followed genre has one.
     */
    fun genreSuggestion(playlists: List<BrinkSmartPlaylist>, rankedGenres: List<String>): String? {
        val taken = playlists.mapNotNullTo(HashSet()) { playlist ->
            playlist.rules.genres.singleOrNull()?.takeIf { playlist.rules.copy(genres = emptySet()) ==
                BrinkPlaylistComposerPolicy.defaultRules }?.let(BrinkPlaylistGenres::key)
        }
        return rankedGenres.ifEmpty { listOf(FALLBACK_GENRE) }.firstOrNull { BrinkPlaylistGenres.key(it) !in taken }
    }

    fun genrePlaylist(genre: String): BrinkSmartPlaylist = BrinkSmartPlaylist(
        "default-smart-genre-" + BrinkPlaylistGenres.key(genre).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "other" }.take(60),
        genre.trim().take(80), BrinkPlaylistComposerPolicy.defaultRules.copy(genres = setOf(genre.trim().take(BrinkShowGenres.MAX_LENGTH))))

    /** Adds the genre suggestion, or null when an equal playlist exists. */
    fun withGenre(playlists: List<BrinkSmartPlaylist>, genre: String): List<BrinkSmartPlaylist>? {
        val added = genrePlaylist(genre)
        if (playlists.any { it.id == added.id || it.rules == added.rules }) return null
        return playlists + added
    }

    /** The list to save for a suggestion tap, or null when the library already has it (by ID or by its rules). */
    fun withTemplate(playlists: List<BrinkSmartPlaylist>, template: Template, name: String): List<BrinkSmartPlaylist>? {
        if (playlists.any { it.id == template.id || it.rules == template.rules }) return null
        return playlists + BrinkSmartPlaylist(template.id, name.trim(), template.rules)
    }

    /**
     * Drops copies of a suggested playlist that are identical to another (same name, same default rules), or null
     * when there is nothing to drop. A list the listener edited no longer matches, so it is never removed. A copy that
     * something points at ([referenced]: a folder colour or playlist auto-download) is kept too. Of unreferenced
     * copies the fixed template ID wins, then the smallest ID, so two phones running this keep the same one and sync
     * agrees instead of restoring the other.
     */
    fun withoutDuplicateDefaults(playlists: List<BrinkSmartPlaylist>, referenced: (String) -> Boolean): List<BrinkSmartPlaylist>? {
        val drop = HashSet<String>()
        playlists.filter { it.rules in defaultRules }.groupBy { it.name.trim() to it.rules }.values.forEach { group ->
            if (group.size < 2) return@forEach
            val keep = group.filter { referenced(it.id) }.ifEmpty {
                listOf(group.minWith(compareBy<BrinkSmartPlaylist> { !it.id.startsWith("default-smart-") }.thenBy { it.id }))
            }.mapTo(HashSet()) { it.id }
            group.forEach { if (it.id !in keep) drop += it.id }
        }
        return if (drop.isEmpty()) null else playlists.filterNot { it.id in drop }
    }
}
