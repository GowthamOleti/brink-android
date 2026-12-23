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

    // This only exposes the action. The repository checks stored credentials before any request.
    fun canRequestStudio(episode: Episode, plus: Boolean, cloud: Boolean): Boolean =
        plus && cloud && BrinkCloudTranscripts.requestable(episode, BrinkShowListLink.blocksSharing(episode.feedUrl))

    fun chapters(episode: Episode, state: BrinkState): Boolean =
        episode.chaptersUrl.isNotBlank() || hasPlayerChapters(episode, state)
}

/** A cached copy can be prepared offline. Retry a miss when Studio becomes reachable. */
internal data class BrinkTranscriptPreparation(val enabled: Boolean, val cloudReachable: Boolean) {
    companion object {
        fun resolve(plus: Boolean, settings: BrinkTranscriptSettings, online: Boolean?, metered: Boolean?) =
            BrinkTranscriptPreparation(plus && settings.prepareDuringPlayback,
                plus && settings.cloud && online != false && (!settings.wifiOnly || metered == false))
    }
}

/** Remember attempts across pause/resume without retaining the episode or its transcript. */
internal class BrinkTranscriptPreparationGate {
    private var episodeId: String? = null
    private var triedCloud = false

    fun begin(playingId: String?, access: BrinkTranscriptPreparation): Boolean {
        if (!access.enabled) episodeId = null
        if (!access.cloudReachable) triedCloud = false
        if (playingId == null || !access.enabled) return false
        if (playingId == episodeId && (!access.cloudReachable || triedCloud)) return false
        episodeId = playingId
        triedCloud = access.cloudReachable
        return true
    }
}
