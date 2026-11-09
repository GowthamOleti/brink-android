package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase

/** Short labels sized for a round watch face. */
object BrinkWatchFormat {
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600; val m = total % 3600 / 60; val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun duration(ms: Long): String {
        if (ms <= 0) return ""
        val minutes = ((ms + 59_999) / 60_000).coerceAtLeast(1)
        return if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min".replace(" 0 min", "") else "$minutes min"
    }

    fun phase(phase: BrinkRemotePhase): String = when (phase) {
        BrinkRemotePhase.Empty -> "Nothing playing"
        BrinkRemotePhase.Paused -> "Paused on phone"
        BrinkRemotePhase.Playing -> "Playing on phone"
        BrinkRemotePhase.Buffering -> "Loading on phone…"
        BrinkRemotePhase.Error -> "Playback stopped"
        BrinkRemotePhase.Restoring -> "Phone is restoring"
    }

    fun saved(entry: BrinkWatchEpisode): String = when (entry.state) {
        BrinkWatchDownloadState.Ready -> listOf(if (entry.completed) "Played" else if (entry.positionMs > 0) "${clock(entry.positionMs)} in" else "Ready",
            duration(entry.durationMs)).filter { it.isNotEmpty() }.joinToString(" · ")
        BrinkWatchDownloadState.Downloading -> if (entry.totalBytes > 0) "Saving ${(entry.progress * 100).toInt()}%" else "Saving…"
        BrinkWatchDownloadState.Queued -> entry.failure.ifEmpty { "Waiting to save" }
        BrinkWatchDownloadState.Failed -> entry.failure.ifEmpty { "Could not save" }
    }

    fun queued(episode: BrinkRemoteEpisode, saved: BrinkWatchEpisode?): String = when {
        saved != null -> saved(saved)
        !episode.downloadable -> listOf(duration(episode.durationMs), "Phone only").filter { it.isNotEmpty() }.joinToString(" · ")
        else -> listOf(duration(episode.durationMs), "Tap to save").filter { it.isNotEmpty() }.joinToString(" · ")
    }
}
