package club.cred.brink

import androidx.media3.exoplayer.DefaultLoadControl

/** Start speech promptly, then accumulate a stable buffer without retaining minutes of audio. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun brinkPlaybackLoadControl(constrained: Boolean = false): DefaultLoadControl = DefaultLoadControl.Builder()
    .setTargetBufferBytes((if (constrained) 2 else 4) * 1024 * 1024)
    .setBufferDurationsMsForStreaming(15_000, 30_000, 250, 2_000)
    .setBufferDurationsMsForLocalPlayback(1_000, 10_000, 100, 1_000)
    .build()
