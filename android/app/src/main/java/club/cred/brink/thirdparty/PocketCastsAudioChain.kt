/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from ShiftyAudioProcessorChain.kt and ShiftyRenderersFactory.kt,
 * Automattic/pocket-casts-android 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — Pocket Casts contributors.
 * Modifications copyright (c) 2026 Gowtham Oleti.
 * Brink: one conservative Low mode for the existing boolean preference; no tracking taps;
 * standard Media3 renderers, explicit PCM path and source/media-clock accounting.
 * Exact source bundled in assets/licenses/pocketcasts/sources.
 */
package club.cred.brink.thirdparty

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import kotlin.time.Duration.Companion.microseconds

@OptIn(UnstableApi::class)
internal class PocketCastsAudioChain : AudioProcessorChain {
    @Volatile var trimRequested = false
    private val trim = PocketCastsSilenceProcessor(416000.microseconds, 291000.microseconds,
        PocketCastsSilenceProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL) { }
    private val sonic = SonicAudioProcessor()
    private val processors = arrayOf<AudioProcessor>(trim, sonic)
    override fun getAudioProcessors(): Array<AudioProcessor> = processors
    override fun applyPlaybackParameters(parameters: PlaybackParameters): PlaybackParameters {
        sonic.setSpeed(parameters.speed)
        sonic.setPitch(parameters.pitch)
        return parameters
    }
    override fun applySkipSilenceEnabled(enabled: Boolean): Boolean {
        trim.enabled = trimRequested && enabled
        return trim.enabled
    }
    override fun getMediaDuration(playoutDuration: Long): Long = sonic.getMediaDuration(playoutDuration)
    override fun getSkippedOutputFrameCount(): Long = trim.skippedFrames
}

/** Service calls configuration on its main thread and also sets player.skipSilenceEnabled.
 * ExoPlayer owns draining and invoking the chain on its playback thread. */
@OptIn(UnstableApi::class)
class BrinkAudioRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    private val chain = PocketCastsAudioChain()
    private val effects = PocketCastsAudioEffects()
    fun setTrimEnabled(enabled: Boolean) { chain.trimRequested = enabled }
    fun setBoostEnabled(enabled: Boolean) { effects.setEnabled(enabled) }
    fun onAudioSessionIdChanged(audioSessionId: Int) { effects.attach(audioSessionId) }
    fun release() { effects.release() }
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(chain)
            // PCM16 is required by the trimming processor. Float/offloaded playback would bypass it.
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(false)
            .build()
}
