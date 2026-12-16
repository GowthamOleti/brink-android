package club.cred.brink

import androidx.media3.common.PlaybackException

/** Explicit bookmark/transcript positions take priority over the default replay-from-zero rule. */
internal object BrinkPlaybackActionPolicy {
    /** A loaded place within 5 s of the real end of an item longer than a minute restarts 30 s before the end; null keeps it. */
    fun clampResume(positionMs: Long, durationMs: Long): Long? =
        if (durationMs > 60_000 && positionMs > durationMs - 5_000) (durationMs - 30_000).coerceAtLeast(0) else null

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

    @androidx.annotation.StringRes
    fun errorMessage(code: Int): Int = when (code) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            R.string.brink_ui2_playback_error_network
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> R.string.brink_ui2_playback_error_http
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> R.string.brink_ui2_playback_error_missing
        else -> R.string.brink_ui2_playback_error_generic
    }
}
