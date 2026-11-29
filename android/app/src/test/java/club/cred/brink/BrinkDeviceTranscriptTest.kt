package club.cred.brink

import android.app.Application
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDeviceTranscriptTest {
    private fun resample(rate: Int, channels: Int, seconds: Int, blocks: Int, value: (Int, Int) -> Float): List<Short> {
        val frames = rate * seconds
        val out = ArrayList<Short>()
        val resampler = BrinkSpeechResampler(rate, channels)
        val block = frames / blocks
        var start = 0
        while (start < frames) {
            val count = minOf(block, frames - start)
            val base = start
            resampler.push(count, { frame, channel -> value(base + frame, channel) }) { out += it }
            start += count
        }
        return out
    }

    @Test fun resamplesToSixteenKilohertzAcrossBlockBoundaries() {
        val whole = resample(44_100, 2, 3, 1) { frame, _ -> (frame % 1000).toFloat() }
        val split = resample(44_100, 2, 3, 37) { frame, _ -> (frame % 1000).toFloat() }
        assertEquals(whole, split)
        assertTrue(whole.size in (16_000 * 3 - 2)..(16_000 * 3))
    }

    @Test fun downmixesChannelsToTheirAverage() {
        val mono = resample(16_000, 2, 1, 4) { _, channel -> if (channel == 0) 1000f else 3000f }
        assertTrue(mono.all { it == 2000.toShort() })
    }

    @Test fun cutsAtTheQuietestFrameAndKeepsEpisodeOffsets() {
        val chunker = BrinkSpeechChunker(startMs = 60_000)
        val rate = BrinkSpeechChunker.RATE
        val quietAt = rate * 14 // a pause 14 s in
        val chunks = ArrayList<BrinkSpeechChunk>()
        for (i in 0 until rate * 45) {
            val inPause = (i % (rate * 14)) in 0 until rate / 10 && i >= quietAt
            chunker.add(if (inPause) 0 else 8000)?.let(chunks::add)
        }
        chunker.finish()?.let(chunks::add)
        assertEquals(60_000L, chunks.first().startMs)
        assertEquals(60_000L + 14_050, chunks.first().endMs)
        chunks.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        assertEquals(60_000L + 45_000, chunks.last().endMs)
        assertTrue(chunks.all { it.samples.size <= rate * BrinkSpeechChunker.MAX_SECONDS })
    }

    @Test fun dropsATinyTail() {
        val chunker = BrinkSpeechChunker(0)
        repeat(BrinkSpeechChunker.RATE / 4) { assertNull(chunker.add(100)) }
        assertNull(chunker.finish())
    }

    @Test fun checkpointResumesAfterSilentChunksAndIgnoresATornLine() {
        val context = RuntimeEnvironment.getApplication()
        val source = BrinkDeviceTranscriptStore.Source(1234, 99, "en-US")
        BrinkDeviceTranscriptStore.begin(context, "episode", source)
        BrinkDeviceTranscriptStore.append(context, "episode", 0, 15_000, "Hello there")
        BrinkDeviceTranscriptStore.append(context, "episode", 15_000, 30_000, "")
        val progress = BrinkDeviceTranscriptStore.progress(context, "episode", source)!!
        assertEquals(30_000L, progress.resumeMs)
        assertEquals(listOf(TranscriptCue(0, 15_000, "Hello there")), progress.cues)
        assertNull(BrinkDeviceTranscriptStore.progress(context, "episode", source.copy(bytes = 1)))

        val torn = BrinkDeviceTranscriptStore.parseProgress(listOf(
            """{"v":1,"bytes":1,"modified":1,"locale":"en-US"}""", """{"s":0,"e":10,"t":"a"}""", """{"s":10,"e":2"""), null)!!
        assertEquals(10L, torn.resumeMs)
    }

    @Test fun finishedTranscriptReadsBackAndClearsTheCheckpoint() {
        val context = RuntimeEnvironment.getApplication()
        val cues = listOf(TranscriptCue(0, 15_000, "One"), TranscriptCue(15_000, 29_000, "Two"))
        BrinkDeviceTranscriptStore.begin(context, "done", BrinkDeviceTranscriptStore.Source(1, 1, "en-US"))
        BrinkDeviceTranscriptStore.finish(context, "done", cues)
        assertEquals(cues, BrinkDeviceTranscriptStore.read(context, "done"))
        assertNull(BrinkDeviceTranscriptStore.progress(context, "done"))
    }
}
