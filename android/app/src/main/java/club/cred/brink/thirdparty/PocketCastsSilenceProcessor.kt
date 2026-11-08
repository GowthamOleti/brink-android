/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android at
 * 154161cf16c31208406043d6fcf6c0188cb13bc8, by the Pocket Casts contributors.
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. https://mozilla.org/MPL/2.0/
 * Modifications copyright (c) 2026 Gowtham Oleti.
 * Exact adapted source is bundled under assets/licenses/pocketcasts/sources.
 */
package club.cred.brink.thirdparty

import android.annotation.SuppressLint
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import club.cred.brink.thirdparty.PocketCastsSilenceProcessor.NoiseState.MaybeSilent
import club.cred.brink.thirdparty.PocketCastsSilenceProcessor.NoiseState.Noisy
import club.cred.brink.thirdparty.PocketCastsSilenceProcessor.NoiseState.Silent
import java.nio.ByteBuffer
import kotlin.math.absoluteValue
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * Brink changes: conservative quiet-speech protection derived from Brink iOS
 * BrinkSilenceTrimmer.swift / SilenceTrimLevel.swift; 30-second bounded RMS histogram,
 * voice 95th-percentile minus 32dB, never above upstream's fixed threshold.
 * No allocations, logging, preferences or database work per input buffer.
 * Frame-conservation fixes cap overlapping padding and account for discarded EOF tail.
 *
 * An [audio processor][androidx.media3.common.audio.AudioProcessor] that skips silence in the input stream.
 * Input and output are 16-bit PCM encoded.
 *
 * @param [minimumSilenceDuration] The minimum duration of audio that must be below [silenceThresholdLevel]
 * to classify that part of audio as silent. Supports microseconds resolution.
 *
 * @param [paddingSilenceDuration] The duration of silence by which to extend non-silent sections.
 * The value must not exceed [minimumSilenceDuration]. Supports microseconds resolution.
 *
 * @param [silenceThresholdLevel] The absolute level below which an individual PCM sample is classified as silent.
 */
@OptIn(UnstableApi::class)
class PocketCastsSilenceProcessor(
    private val minimumSilenceDuration: Duration,
    private val paddingSilenceDuration: Duration,
    private val silenceThresholdLevel: Short,
    private var onSkippedListener: SkippedListener,
) : BaseAudioProcessor() {
    private var bytesPerFrame: Int = 0
    private var speechThreshold: QuietSpeechThreshold? = null
    private var effectiveThreshold: Short = silenceThresholdLevel

    /**
     * Sets whether to skip silence in the input. May be changed only after draining data
     * through the processor. The value returned by this or [isActive] may change, and the processor
     * must be [flushed][flush] before queueing more data.
     */
    var enabled = false

    /**
     * Buffers audio data that may be classified as silence while in [NoiseState.MaybeSilent]. If
     * the input becomes noisy before the buffer has filled, it will be output. Otherwise, the buffer
     * contents will be dropped and the state will transition to [NoiseState.Silent].
     */
    private var maybeSilenceBuffer = Util.EMPTY_BYTE_ARRAY
    private var maybeSilenceBufferSize = 0

    /**
     * Stores the latest part of the input while silent. It will be output as padding if the next
     * input is noisy.
     */
    private var paddingBuffer = Util.EMPTY_BYTE_ARRAY
    private var paddingBufferSize = 0

    private var state = Noisy
    private var hasOutputNoise = false

    /**
     * The total number of frames of input audio that were skipped due to being classified as
     * silence since the last call to [flush].
     */
    var skippedFrames = 0L
        private set

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return if (enabled) inputAudioFormat else AudioFormat.NOT_SET
    }

    /* Suppressing the warning as calling super breaks trim silence functionality. */
    @SuppressLint("MissingSuperCall")
    override fun isActive(): Boolean = enabled

    override fun queueInput(inputBuffer: ByteBuffer) {
        speechThreshold?.let { threshold ->
            threshold.observe(inputBuffer)
            effectiveThreshold = minOf(silenceThresholdLevel, threshold.threshold)
        }
        while (inputBuffer.hasRemaining() && !hasPendingOutput()) {
            when (state) {
                Noisy -> processNoisy(inputBuffer)
                MaybeSilent -> processMaybeSilent(inputBuffer)
                Silent -> processSilent(inputBuffer)
            }
        }
    }

    override fun onQueueEndOfStream() {
        if (maybeSilenceBufferSize > 0) {
            output(maybeSilenceBuffer, maybeSilenceBufferSize)
        }
        // Pending tail padding is intentionally discarded at EOF; include it in the
        // source-frame ledger even when speech preceded the final pause.
        if (state == Silent && bytesPerFrame > 0) skippedFrames += paddingBufferSize / bytesPerFrame
        hasOutputNoise = false
        maybeSilenceBuffer = Util.EMPTY_BYTE_ARRAY
        maybeSilenceBufferSize = 0
        paddingBuffer = Util.EMPTY_BYTE_ARRAY
        paddingBufferSize = 0
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        super.onFlush(streamMetadata)
        if (enabled) {
            onSkippedListener.onSkippedFrames(skippedFrames.frameCountToDuration())

            bytesPerFrame = inputAudioFormat.bytesPerFrame
            val maybeSilenceBufferSize = minimumSilenceDuration.toFrameCount() * bytesPerFrame
            if (maybeSilenceBuffer.size != maybeSilenceBufferSize) {
                maybeSilenceBuffer = ByteArray(maybeSilenceBufferSize)
            }
            // The upstream low/medium padding exceeds half the detection window.
            // Cap each edge so a threshold-length pause cannot duplicate input frames.
            paddingBufferSize = min(paddingSilenceDuration.toFrameCount(), maybeSilenceBufferSize / bytesPerFrame / 2) * bytesPerFrame
            if (paddingBuffer.size != paddingBufferSize) {
                paddingBuffer = ByteArray(paddingBufferSize)
            }
        }
        speechThreshold = if (enabled) QuietSpeechThreshold(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
        effectiveThreshold = silenceThresholdLevel
        state = Noisy
        skippedFrames = 0
        maybeSilenceBufferSize = 0
        hasOutputNoise = false
    }

    override fun onReset() {
        enabled = false
        speechThreshold = null
        hasOutputNoise = false
        maybeSilenceBuffer = Util.EMPTY_BYTE_ARRAY
        maybeSilenceBufferSize = 0
        paddingBuffer = Util.EMPTY_BYTE_ARRAY
        paddingBufferSize = 0
    }

    /**
     * Incrementally processes new input from [inputBuffer] while in noisy state, updating the state if needed.
     */
    private fun processNoisy(inputBuffer: ByteBuffer) {
        val limit = inputBuffer.limit()

        // Check if there's any noise within the maybe silence buffer duration
        inputBuffer.limit(min(limit, inputBuffer.position() + maybeSilenceBuffer.size))
        val noiseLimit = findNoiseLimit(inputBuffer)
        if (noiseLimit == inputBuffer.position()) {
            state = MaybeSilent
        } else {
            inputBuffer.limit(noiseLimit)
            output(inputBuffer)
        }

        // Restore the limit
        inputBuffer.limit(limit)
    }

    /**
     * Incrementally processes new input from [inputBuffer] while in maybe silent state, updating the state if needed.
     */
    private fun processMaybeSilent(inputBuffer: ByteBuffer) {
        val limit = inputBuffer.limit()
        val noisePosition = findNoisePosition(inputBuffer)
        val maybeSilenceInputSize = noisePosition - inputBuffer.position()
        val maybeSilenceBufferRemaining = maybeSilenceBuffer.size - maybeSilenceBufferSize
        if (noisePosition < limit && maybeSilenceInputSize < maybeSilenceBufferRemaining) {
            // The maybe silence buffer isn't full, so output it and switch back to the noisy state.
            output(maybeSilenceBuffer, maybeSilenceBufferSize)
            maybeSilenceBufferSize = 0
            state = Noisy
        } else {
            // Fill as much of the maybe silence buffer as possible.
            val bytesToWrite = min(maybeSilenceInputSize, maybeSilenceBufferRemaining)
            inputBuffer.limit(inputBuffer.position() + bytesToWrite)
            inputBuffer[maybeSilenceBuffer, maybeSilenceBufferSize, bytesToWrite]
            maybeSilenceBufferSize += bytesToWrite
            if (maybeSilenceBufferSize == maybeSilenceBuffer.size) {
                // We've reached a period of silence, so skip it, taking in to account padding for both
                // the noisy to silent transition and any future silent to noisy transition.
                if (hasOutputNoise) {
                    output(maybeSilenceBuffer, paddingBufferSize)
                    skippedFrames += (maybeSilenceBufferSize - paddingBufferSize * 2) / bytesPerFrame
                } else {
                    skippedFrames += (maybeSilenceBufferSize - paddingBufferSize) / bytesPerFrame
                }
                updatePaddingBuffer(inputBuffer, maybeSilenceBuffer, maybeSilenceBufferSize)
                maybeSilenceBufferSize = 0
                state = Silent
            }

            // Restore the limit.
            inputBuffer.limit(limit)
        }
    }

    /**
     * Incrementally processes new input from [inputBuffer] while in silent state, updating the state if needed.
     */
    private fun processSilent(inputBuffer: ByteBuffer) {
        val limit = inputBuffer.limit()
        val noisyPosition = findNoisePosition(inputBuffer)
        inputBuffer.limit(noisyPosition)
        skippedFrames += inputBuffer.remaining() / bytesPerFrame
        updatePaddingBuffer(inputBuffer, paddingBuffer, paddingBufferSize)
        if (noisyPosition < limit) {
            // Output the padding, which may include previous input as well as new input, then transition
            // back to the noisy state.
            output(paddingBuffer, paddingBufferSize)
            state = Noisy

            // Restore the limit.
            inputBuffer.limit(limit)
        }
    }

    /**
     * Copies [size] elements from [data] to populate a new output buffer from the processor.
     */
    private fun output(data: ByteArray, size: Int) {
        replaceOutputBuffer(size).put(data, 0, size).flip()
        if (size > 0) {
            hasOutputNoise = true
        }
    }

    /**
     * Copies remaining bytes from [data] to populate a new output buffer from the processor.
     */
    private fun output(data: ByteBuffer) {
        val size = data.remaining()
        replaceOutputBuffer(size).put(data).flip()
        if (size > 0) {
            hasOutputNoise = true
        }
    }

    /**
     * Fills [paddingBuffer] using data from [input], plus any additional buffered data
     * at the end of [buffer] (up to its [size]) required to fill it, advancing the input
     * position.
     */
    private fun updatePaddingBuffer(input: ByteBuffer, buffer: ByteArray, size: Int) {
        val fromInputSize = min(input.remaining(), paddingBufferSize)
        val fromBufferSize = paddingBufferSize - fromInputSize
        buffer.copyInto(
            destination = paddingBuffer,
            destinationOffset = 0,
            startIndex = size - fromBufferSize,
            endIndex = size,
        )
        input.position(input.limit() - fromInputSize)
        input.get(paddingBuffer, fromBufferSize, fromInputSize)
    }

    /**
     * Returns the number of input frames corresponding to microseconds of audio.
     */
    private fun Duration.toFrameCount() = (inWholeMicroseconds * inputAudioFormat.sampleRate / C.MICROS_PER_SECOND).toInt()

    /**
     * Returns the duration of input frames.
     */
    private fun Long.frameCountToDuration() = (this * C.MICROS_PER_SECOND / inputAudioFormat.sampleRate).microseconds

    /**
     * Returns the earliest byte position in [position, limit) of [buffer] that contains a frame
     * classified as a noisy frame, or the limit of the buffer if no such frame exists.
     */
    private fun findNoisePosition(buffer: ByteBuffer): Int {
        // The input is in ByteOrder.nativeOrder(), which is little endian on Android.
        for (i in buffer.position()..<buffer.limit() step 2) {
            if (buffer.getShort(i).toInt().absoluteValue > effectiveThreshold) {
                // Round to the start of the frame.
                return bytesPerFrame * (i / bytesPerFrame)
            }
        }
        return buffer.limit()
    }

    /**
     * Returns the earliest byte position in [position, limit) of [buffer] such that all frames
     * from the byte position to the limit are classified as silent.
     */
    private fun findNoiseLimit(buffer: ByteBuffer): Int {
        // The input is in ByteOrder.nativeOrder(), which is little endian on Android.
        for (i in (buffer.limit() - 2) downTo buffer.position() step 2) {
            if (buffer.getShort(i).toInt().absoluteValue > effectiveThreshold) {
                // Return the start of the next frame.
                return bytesPerFrame * (i / bytesPerFrame) + bytesPerFrame
            }
        }
        return buffer.position()
    }

    fun interface SkippedListener {
        fun onSkippedFrames(duration: Duration)
    }

    private enum class NoiseState {
        Noisy,
        MaybeSilent,
        Silent,
    }

    companion object {
        const val DEFAULT_SILENCE_THRESHOLD_LEVEL: Short = 250
    }
}

/** Conservative subset of iOS's quiet-master protection. No room-tone gate is raised above
 * the voice-relative threshold: noisy recordings may retain more silence rather than cut speech.
 * 1152-frame RMS units, 121 fixed dB bins, and a fixed-capacity frame-timestamped ring. */
internal class QuietSpeechThreshold(private val sampleRate: Int, private val channels: Int) {
    private val bins = IntArray(121)
    private val levels = ByteArray(8192)
    private val arrivals = LongArray(8192)
    private var head = 0
    private var count = 0
    private var frames = 0L
    private var samplesInUnit = 0
    private var squares = 0.0
    var threshold: Short = 1
        private set

    fun observe(buffer: ByteBuffer) {
        var index = buffer.position()
        val unitSamples = 1152 * channels
        while (index + 1 < buffer.limit()) {
            val sample = buffer.getShort(index).toDouble()
            squares += sample * sample
            samplesInUnit++
            if (samplesInUnit == unitSamples) {
                frames += 1152
                add(kotlin.math.sqrt(squares / samplesInUnit) / 32768.0)
                samplesInUnit = 0
                squares = 0.0
            }
            index += 2
        }
    }

    private fun add(rms: Double) {
        val oldestFrame = frames - sampleRate.toLong() * 30
        while (count > 0) {
            val oldest = (head - count + levels.size) % levels.size
            if (arrivals[oldest] >= oldestFrame) break
            bins[levels[oldest].toInt()]--
            count--
        }
        val db = if (rms > 0) (20 * kotlin.math.log10(rms)).coerceIn(-120.0, 0.0) else -120.0
        val bin = kotlin.math.round(db + 120).toInt()
        if (count == levels.size) bins[levels[head].toInt()]-- else count++
        levels[head] = bin.toByte()
        arrivals[head] = frames
        bins[bin]++
        head = (head + 1) % levels.size
        val target = kotlin.math.ceil(count * .95).toInt().coerceAtLeast(1)
        var seen = 0
        for (candidate in bins.indices) {
            seen += bins[candidate]
            if (seen >= target) {
                val voiceDB = candidate - 120
                threshold = (32768 * Math.pow(10.0, (voiceDB - 32) / 20.0)).toInt().coerceIn(1, 250).toShort()
                break
            }
        }
    }
}
