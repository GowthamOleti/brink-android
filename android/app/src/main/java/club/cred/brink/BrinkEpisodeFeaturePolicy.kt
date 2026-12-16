package club.cred.brink

/** Completion and archive membership remain independent, including auto-archived played items. */
internal object BrinkShowEpisodeFilter {
    fun includes(filter: String, id: String, completed: Set<String>, archived: Set<String>, liked: Set<String>,
        resumePositionMs: Long = 0): Boolean = when (filter) {
        "Completed" -> id in completed
        "Archived" -> id in archived
        "In progress" -> id !in archived && id !in completed && resumePositionMs > 0
        "Liked" -> id !in archived && id in liked
        "All episodes" -> true
        else -> id !in completed && id !in archived
    }
}

/** Availability reflects publisher declarations or matching loaded data, never network probes.
 * Declared sources stay available after offline failures so the same action can retry. */
internal object BrinkPlayerFeatureAvailability {
    fun transcript(episode: Episode, state: BrinkState): Boolean =
        episode.transcriptUrls.any { it.isNotBlank() } ||
            (state.transcriptEpisodeId == episode.id && state.transcript.isNotEmpty())

    fun chapters(episode: Episode, state: BrinkState): Boolean =
        episode.chaptersUrl.isNotBlank() || hasPlayerChapters(episode, state)
}
