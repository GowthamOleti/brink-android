package club.cred.brink

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import club.cred.brink.thirdparty.PocketCastsAudioChain
import club.cred.brink.thirdparty.PocketCastsSilenceProcessor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlin.time.Duration.Companion.microseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class PocketCastsSilenceProcessorTest {
    private val rate = 16_000
    private data class Result(val inputFrames: Int, val outputFrames: Int, val skippedFrames: Long)

    private fun processor() = PocketCastsSilenceProcessor(416000.microseconds, 291000.microseconds, 250) { }
    private fun signal(channels: Int = 1, parts: List<Pair<Int, Int>>): ShortArray {
        val frames = parts.sumOf { it.first * rate / 1000 }
        val data = ShortArray(frames * channels)
        var cursor = 0
        for ((milliseconds, amplitude) in parts) repeat(milliseconds * rate / 1000) {
            // Only the last channel carries speech; silent channels cannot cause speech removal.
            data[cursor * channels + channels - 1] = (sin(cursor * 2.0 * Math.PI * 220 / rate) * amplitude).toInt().toShort()
            cursor++
        }
        return data
    }
    private fun run(data: ShortArray, channels: Int = 1, chunkFrames: Int = 257, processor: PocketCastsSilenceProcessor = processor()): Result {
        processor.enabled = true
        processor.configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
        processor.flush()
        var offset = 0
        var outputBytes = 0
        while (offset < data.size) {
            val samples = minOf(data.size - offset, chunkFrames * channels)
            val input = ByteBuffer.allocateDirect(samples * 2).order(ByteOrder.nativeOrder())
            repeat(samples) { input.putShort(data[offset + it]) }
            input.flip()
            while (input.hasRemaining()) {
                val before = input.position()
                processor.queueInput(input)
                val output = processor.output
                val bytes = output.remaining()
                outputBytes += bytes
                output.position(output.limit())
                assertTrue("PCM processor must consume input or emit output", input.position() != before || bytes > 0)
            }
            offset += samples
        }
        processor.queueEndOfStream()
        val tail = processor.output
        outputBytes += tail.remaining()
        tail.position(tail.limit())
        assertTrue(processor.isEnded)
        val result = Result(data.size / channels, outputBytes / (channels * 2), processor.skippedFrames)
        assertTrue("Skipped frame count cannot be negative", result.skippedFrames >= 0)
        assertEquals("Every source frame is output or deliberately skipped", result.inputFrames.toLong(), result.outputFrames + result.skippedFrames)
        return result
    }

    @Test fun continuousSpeechAndShortPausesRemainIntact() {
        val speech = run(signal(parts = listOf(1000 to 10_000)))
        assertEquals(0L, speech.skippedFrames)
        val shortPause = run(signal(parts = listOf(1000 to 10_000, 200 to 0, 1000 to 10_000)))
        assertEquals(0L, shortPause.skippedFrames)
    }
    @Test fun longSilenceIsTrimmedWithoutDuplicatingThresholdLengthPauses() {
        val longPause = run(signal(parts = listOf(1000 to 10_000, 2000 to 0, 1000 to 10_000)))
        assertTrue(longPause.skippedFrames > rate)
        // Upstream padding on both ends exceeded the detection window. Pin conservation here.
        run(signal(parts = listOf(1000 to 10_000, 420 to 0, 1000 to 10_000)))
    }
    @Test fun silenceAtStreamBoundariesIsIncludedInTheFrameLedger() {
        run(signal(parts = listOf(2000 to 0, 1000 to 10_000)))
        run(signal(parts = listOf(1000 to 10_000, 2000 to 0)))
        run(signal(parts = listOf(2000 to 0)))
    }
    @Test fun quietMasterSpeechBelowTheUpstreamFixedThresholdIsPreserved() {
        val result = run(signal(parts = listOf(4000 to 40)))
        assertEquals(0L, result.skippedFrames)
    }
    @Test fun speechInEitherStereoChannelIsKept() {
        val data = signal(channels = 2, parts = listOf(2000 to 10000))
        assertEquals(0L, run(data, channels = 2).skippedFrames)
        for (index in data.indices step 2) { data[index] = data[index + 1]; data[index + 1] = 0 }
        assertEquals(0L, run(data, channels = 2).skippedFrames)
    }
    @Test fun seekFlushClearsPriorSkippedFramesAndQuietSpeechHistory() {
        val processor = processor()
        assertTrue(run(signal(parts = listOf(1000 to 10000, 2000 to 0)), processor = processor).skippedFrames > 0)
        val afterSeek = run(signal(parts = listOf(2000 to 40)), processor = processor)
        assertEquals(0L, afterSeek.skippedFrames)
    }
    @Test fun outputAccountingDoesNotDependOnDecoderChunkBoundaries() {
        val data = signal(parts = listOf(1000 to 10000, 2000 to 0, 1000 to 10000))
        val small = run(data, chunkFrames = 127)
        val large = run(data, chunkFrames = 4096)
        assertEquals(small.outputFrames, large.outputFrames)
        assertEquals(small.skippedFrames, large.skippedFrames)
    }
    @Test fun oneCustomTrimProcessorSharesTheSonicClockAndHonoursOff() {
        val chain = PocketCastsAudioChain()
        assertEquals(4, chain.audioProcessors.size)
        assertFalse(chain.applySkipSilenceEnabled(true))
        chain.trimMode = BrinkTrimMode.Mild
        assertTrue(chain.applySkipSilenceEnabled(true))
        assertFalse(chain.applySkipSilenceEnabled(false))
        chain.applyPlaybackParameters(PlaybackParameters(1.5f))
        assertEquals(1_500_000L, chain.getMediaDuration(1_000_000L))
    }
}
