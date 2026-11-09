package club.cred.brink

/**
 * Playback checkpoints rewrite progress every couple of seconds. While an episode plays, the only
 * change is usually that episode's own resume/history entry, which the UI already draws from the
 * live playback clock. Publishing it would replace large list/map state and recompose every screen
 * reading history or resumes, so the ViewModel holds it until playback pauses or moves on.
 */
internal object BrinkProgressDeferral {
    fun onlyPlayingEntryMoved(shownHistory: List<ListeningEntry>, shownResumes: Map<String, ListeningEntry>,
        shownCompleted: Set<String>, next: ListeningSnapshot, playingId: String): Boolean {
        if (next.completed != shownCompleted) return false
        // A first entry for the episode (newly started) must appear in history/in-progress lists now.
        if (playingId !in shownResumes || playingId !in next.resumes) return false
        // It must already lead history, so recency order is unchanged by holding it back.
        if (shownHistory.firstOrNull()?.episodeId != playingId || next.history.firstOrNull()?.episodeId != playingId) return false
        if (next.resumes.size != shownResumes.size) return false
        for ((id, entry) in next.resumes) if (id != playingId && shownResumes[id] != entry) return false
        return next.history.filter { it.episodeId != playingId } == shownHistory.filter { it.episodeId != playingId }
    }
}
