package club.cred.brink

import android.app.Application
import androidx.media3.common.C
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

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkTrimStrengthTest {
    @Test fun changingPresetsActivatesExactlyOneTrimProcessorAndOffDisablesAll() {
        val chain = PocketCastsAudioChain()
        val trims = chain.audioProcessors.filterIsInstance<PocketCastsSilenceProcessor>()
        assertEquals(3, trims.size)
        for (mode in listOf(BrinkTrimMode.Mild, BrinkTrimMode.Medium, BrinkTrimMode.Maximum)) {
            chain.trimMode = mode
            assertTrue(chain.applySkipSilenceEnabled(true))
            assertEquals(1, trims.count { it.isActive })
        }
        assertFalse(chain.applySkipSilenceEnabled(false))
        assertTrue(trims.none { it.isActive })
    }
    @Test fun shortSilenceIsRetainedByMildAndTrimmedMoreByStrongerPresetsWithoutLosingFrames() {
        val counts = listOf(BrinkTrimMode.Mild, BrinkTrimMode.Medium, BrinkTrimMode.Maximum).map { mode ->
            val chain = PocketCastsAudioChain().apply { trimMode = mode; applySkipSilenceEnabled(true) }
            val trim = chain.audioProcessors.filterIsInstance<PocketCastsSilenceProcessor>().single { it.isActive }
            trim.configure(AudioProcessor.AudioFormat(16_000, 1, C.ENCODING_PCM_16BIT)); trim.flush()
            val total = 12_000 // 200ms speech, 350ms silence, 200ms speech.
            var cursor = 0
            var outputFrames = 0L
            while (cursor < total) {
                val frames = minOf(257, total - cursor)
                val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
                repeat(frames) {
                    val frame = cursor + it
                    val speech = frame < 3_200 || frame >= 8_800
                    input.putShort(if (speech) (sin(frame * 2.0 * Math.PI * 220 / 16_000) * 3_000).toInt().toShort() else 0)
                }
                input.flip()
                var iterations = 0
                while (input.hasRemaining()) {
                    assertTrue("PCM processor must make bounded progress", ++iterations < 100)
                    trim.queueInput(input)
                    outputFrames += trim.output.remaining() / 2
                }
                cursor += frames
            }
            trim.queueEndOfStream(); outputFrames += trim.output.remaining() / 2
            assertEquals(total.toLong(), outputFrames + trim.skippedFrames)
            trim.skippedFrames.also { trim.reset() }
        }
        assertEquals(0L, counts[0])
        assertTrue(counts[1] > counts[0])
        assertTrue(counts[2] > counts[1])
    }
}
