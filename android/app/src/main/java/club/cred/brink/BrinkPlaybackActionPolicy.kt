package club.cred.brink

import androidx.media3.common.PlaybackException

/** Explicit bookmark/transcript positions take priority over the default replay-from-zero rule. */
internal object BrinkPlaybackActionPolicy {
    /** A pending/buffering play is still a play intent; Pause must not restart its source. */
    fun shouldPause(playing: Boolean, playWhenReady: Boolean, failed: Boolean, ended: Boolean = false): Boolean =
        !failed && !ended && (playing || playWhenReady)

    /** A failed source or an explicit start should keep its playhead, not replay or rewind. */
    fun shouldApplyResumePolicy(explicitStart: Boolean, failed: Boolean): Boolean = !explicitStart && !failed

    fun requestedPosition(explicitMs: Long?, replaying: Boolean): Long? =
        explicitMs?.coerceAtLeast(0) ?: if (replaying) 0L else null

    /**
     * Playing another episode keeps a half-played one at the top of Up Next, as Pocket Casts does, instead of dropping
     * it from the queue. One only just started, or with under a minute left, is let go as before.
     */
    fun keepsInterrupted(positionMs: Long, durationMs: Long, completed: Boolean): Boolean =
        !completed && positionMs >= INTERRUPTED_MIN_MS && (durationMs <= 0 || durationMs - positionMs >= INTERRUPTED_REMAINING_MS)
    const val INTERRUPTED_MIN_MS = 30_000L
    const val INTERRUPTED_REMAINING_MS = 60_000L

    fun retryPosition(nativeMs: Long, lastKnownMs: Long): Long =
        if (nativeMs >= 0) nativeMs else lastKnownMs.coerceAtLeast(0)

    fun errorMessage(code: Int): String = when (code) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Audio could not load. Check your connection, then retry."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "The publisher could not provide this audio. Try again in a moment."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "This audio file is unavailable. Retry to use the available download or stream."
        else -> "Audio could not play. Retry to continue from your current position."
    }
}
