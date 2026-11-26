package club.cred.brink

import androidx.media3.exoplayer.DefaultLoadControl

/**
 * Start speech promptly, then buffer in long bursts so the cellular radio can idle between refills (a
 * 15–30 s window kept it awake for a whole episode). The byte target still bounds memory: loading stops
 * at 2 MB (constrained) or 4 MB however long the duration window, about 2–4 minutes of 128 kbps speech.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun brinkPlaybackLoadControl(constrained: Boolean = false): DefaultLoadControl = DefaultLoadControl.Builder()
    .setTargetBufferBytes((if (constrained) 2 else 4) * 1024 * 1024)
    .setBufferDurationsMsForStreaming(STREAMING_MIN_BUFFER_MS, STREAMING_MAX_BUFFER_MS, 250, 2_000)
    .setBufferDurationsMsForLocalPlayback(1_000, 10_000, 100, 1_000)
    .build()

internal const val STREAMING_MIN_BUFFER_MS = 60_000
internal const val STREAMING_MAX_BUFFER_MS = 180_000

/**
 * Wake mode for the playing item. Streams hold a Wi-Fi lock so screen-off Wi-Fi power save can't stall
 * them; downloaded copies need only the CPU wake lock. Unknown items stream until their source opens.
 */
internal class BrinkPlaybackSourceKinds {
    private val local = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Loader thread. Queue-sized in practice; the bound only guards very long sessions. */
    fun record(episodeId: String, isLocal: Boolean) {
        if (local.size >= 64 && !local.containsKey(episodeId)) local.clear()
        local[episodeId] = isLocal
    }

    fun wakeMode(mediaId: String?): Int =
        if (mediaId != null && local[mediaId] == true) androidx.media3.common.C.WAKE_MODE_LOCAL
        else androidx.media3.common.C.WAKE_MODE_NETWORK
}
