package club.cred.brink

import androidx.compose.ui.graphics.Color
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class BrinkVoiceGlowTest {
    @Test fun followsPlaybackHeadAcrossPartialWritesAndWrap() {
        val window = BrinkVoiceWindow()
        val data = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        for (v in 1..4) data.putShort((4096 * v).toShort()).putShort((4096 * v).toShort())
        data.position(8)
        window.append(data, 0, 4, 65534L)
        assertEquals(8, data.position())
        data.position(16)
        window.append(data, 8, 4, 65536L)
        val samples = FloatArray(2)
        window.head = 65536
        assertTrue(window.read(samples))
        assertArrayEquals(floatArrayOf(.125f, .25f), samples, 0f)
        assertFalse(window.read(samples))
        window.head = 65538
        assertTrue(window.read(samples))
        assertArrayEquals(floatArrayOf(.375f, .5f), samples, 0f)
        window.reset()
        assertFalse(window.read(samples))
    }

    @Test fun tracksSeparateOctavesAndReleasesIntoSilence() {
        for (bin in listOf(6, 24, 96)) {
            val signal = BrinkVoiceSignal()
            assertEquals(0f, signal.advance(true), 0f)
            for (i in signal.samples.indices) signal.samples[i] = .25f * sin(2 * PI * bin * i / 512).toFloat()
            val attack = signal.advance(true)
            assertEquals(.55f, attack, .001f)
            assertEquals(Integer.highestOneBit(bin), 1 shl signal.bands.indices.maxBy { signal.bands[it] })
            assertTrue(signal.advance(false) in .4f.. .54f)
            repeat(30) { signal.advance(false) }
            assertEquals(0f, signal.advance(false), 0f)
        }
    }

    @Test fun darkArtworkKeepsHueAndNeutralFallbackIsWhite() {
        val lifted = brinkVoiceTint(Color(0xff2b0a0a))
        assertEquals(.55f, lifted.red, 1f / 255f) // sRGB channels are rounded to 8 bits.
        assertTrue(lifted.green < lifted.red && lifted.green == lifted.blue)
        assertEquals(Color.White, brinkVoiceTint(Color.Black))
        assertTrue(BrinkExperienceSettings().voiceGlow)
    }
}
