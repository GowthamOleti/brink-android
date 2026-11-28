package club.cred.brink

import androidx.media3.exoplayer.DefaultLoadControl

/** Start speech promptly, then fetch in bursts with idle gaps; the byte target bounds memory.
 * A 15-30 s window refetched every ~15 s at 1x (and almost continuously at 2x, where the speed-scaled
 * minimum met the maximum), so the cellular/Wi-Fi radio never dropped back to idle while streaming. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun brinkPlaybackLoadControl(constrained: Boolean = false): DefaultLoadControl = DefaultLoadControl.Builder()
    .setTargetBufferBytes((if (constrained) 2 else 4) * 1024 * 1024)
    .setBufferDurationsMsForStreaming(30_000, 120_000, 250, 2_000)
    .setBufferDurationsMsForLocalPlayback(1_000, 10_000, 100, 1_000)
    .build()
