package club.cred.brink

/**
 * The suggested smart playlists in Playlists (New Releases, In Progress, Liked) and how they stay single.
 *
 * Each suggestion used to be saved under a random ID. A quick second tap before the suggestion row went away, or the
 * same suggestion tapped on two phones, gave two "New Releases" lists, and library sync merges smart playlists by ID,
 * so it kept both. Suggestions now save under a fixed ID per template, which sync merges into one, and a duplicate
 * that is still the untouched default is folded away.
 */
internal object BrinkSmartPlaylistDefaults {
    enum class Template(val key: String, val rules: BrinkSmartRules) {
        NewReleases("new-releases", BrinkSmartRules(releasedWithinDays = 14)),
        InProgress("in-progress", BrinkSmartRules(status = BrinkSmartStatus.InProgress)),
        Liked("liked", BrinkSmartRules(likedOnly = true, includeArchived = true)),
        ;
        val id: String get() = "default-smart-$key"
    }

    private val defaultRules = Template.entries.mapTo(HashSet()) { it.rules }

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
