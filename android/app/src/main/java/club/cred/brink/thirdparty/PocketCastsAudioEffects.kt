/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from ShiftyCustomAudio.kt, Automattic/pocket-casts-android
 * 154161cf16c31208406043d6fcf6c0188cb13bc8, Pocket Casts contributors.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/
 * Modifications copyright (c) 2026 Gowtham Oleti.
 * Brink: session replacement/disposal, clamped hardware EQ range, injectable failure tests.
 * Native Android boost is not an emulation of Brink iOS's Audio Unit graph.
 * Exact source bundled in assets/licenses/pocketcasts/sources.
 */
package club.cred.brink.thirdparty

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

internal class PocketCastsAudioEffects(private val backend: Backend = AndroidBackend) {
    interface Effect {
        fun setEnabled(enabled: Boolean)
        fun release()
    }
    interface Backend {
        fun enhancer(sessionId: Int): Effect
        fun equalizer(sessionId: Int): Effect
    }
    private var enabled = false
    private var sessionId = 0
    private var effect: Effect? = null

    fun setEnabled(value: Boolean) {
        enabled = value
        runCatching { effect?.setEnabled(value) }.onFailure { releaseSession() }
    }

    fun attach(id: Int) {
        if (id == sessionId && effect != null) return
        releaseSession()
        if (id <= 0) return
        sessionId = id
        effect = create { backend.enhancer(id) } ?: create { backend.equalizer(id) }
    }

    private fun create(factory: () -> Effect): Effect? {
        var candidate: Effect? = null
        return try {
            candidate = factory()
            candidate.setEnabled(enabled)
            candidate
        } catch (_: Exception) {
            runCatching { candidate?.release() }
            null
        }
    }

    private fun releaseSession() {
        runCatching { effect?.release() }
        effect = null
        sessionId = 0
    }
    fun release() { releaseSession() }

    internal companion object {
        const val TARGET_GAIN_MB = 1000
        fun bandGain(centerHz: Int, minimum: Short, maximum: Short): Short {
            val gain = when (centerHz) {
                in 0..<100 -> -500
                in 100..<250 -> 0
                in 250..<1000 -> 1000
                in 1000..<2000 -> 1200
                in 2000..<10000 -> 800
                else -> 0
            }
            return gain.coerceIn(minimum.toInt(), maximum.toInt()).toShort()
        }
    }

    private object AndroidBackend : Backend {
        override fun enhancer(sessionId: Int): Effect {
            val native = LoudnessEnhancer(sessionId)
            try { native.setTargetGain(TARGET_GAIN_MB) }
            catch (failure: Exception) { native.release(); throw failure }
            return object : Effect {
                override fun setEnabled(enabled: Boolean) { native.enabled = enabled }
                override fun release() = native.release()
            }
        }
        override fun equalizer(sessionId: Int): Effect {
            val native = Equalizer(0, sessionId)
            try {
                val range = native.bandLevelRange
                repeat(native.numberOfBands.toInt()) { band ->
                    val index = band.toShort()
                    native.setBandLevel(index, bandGain(native.getCenterFreq(index) / 1000, range[0], range[1]))
                }
            } catch (failure: Exception) { native.release(); throw failure }
            return object : Effect {
                override fun setEnabled(enabled: Boolean) { native.enabled = enabled }
                override fun release() = native.release()
            }
        }
    }
}
