package club.cred.brink

internal data class BrinkQueueDuration(val id: String, val showId: String, val durationMs: Long)
internal data class BrinkQueueListeningEstimate(val remainingMs: Long = 0L, val knownEpisodes: Int = 0)

internal object BrinkQueueListeningTime {
    fun duration(seconds: Long): Long = seconds.coerceIn(0L, Long.MAX_VALUE / 1_000L) * 1_000L

    /** A real listening budget always uses playback speed, independent of the player's display preference. */
    fun fitting(rows: List<BrinkQueueDuration>, minutes: Int, resumes: Map<String, ListeningEntry>,
        completed: Set<String>, globalSpeed: Float, showPreferences: Map<String, BrinkShowPreferences>): List<String> =
        rows.mapNotNull { row ->
            val time = remaining(row, resumes, completed, globalSpeed, showPreferences, adjust = true)
            row.id.takeIf { time != null && time in 1L..minutes * 60_000L }
        }

    fun estimate(rows: List<BrinkQueueDuration>, resumes: Map<String, ListeningEntry>, completed: Set<String>,
        globalSpeed: Float, showPreferences: Map<String, BrinkShowPreferences>, adjust: Boolean): BrinkQueueListeningEstimate {
        var total = 0L
        var known = 0
        for (row in rows) {
            val remaining = remaining(row, resumes, completed, globalSpeed, showPreferences, adjust) ?: continue
            total += remaining.coerceAtMost(Long.MAX_VALUE - total)
            known++
        }
        return BrinkQueueListeningEstimate(total, known)
    }

    /** [adjust] is the "Adjust remaining time" setting, so queue totals agree with the player's remaining time. */
    fun remaining(row: BrinkQueueDuration, resumes: Map<String, ListeningEntry>, completed: Set<String>,
        globalSpeed: Float, showPreferences: Map<String, BrinkShowPreferences>, adjust: Boolean): Long? {
        if (row.durationMs <= 0) return null
        val show = showPreferences[row.showId]
        val speed = if (show?.customPlayback == true) show.speed else globalSpeed
        val position = if (row.id in completed) 0L else resumes[row.id]?.positionMs ?: 0L
        return BrinkPlaybackTimeDisplay.remaining(position, row.durationMs, speed, adjust)
    }
}
