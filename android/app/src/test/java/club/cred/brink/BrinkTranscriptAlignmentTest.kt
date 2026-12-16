package club.cred.brink

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import kotlin.math.ceil
import org.junit.Assert.*
import org.junit.Test

/** MPEG-1 layer III, 48 kHz, variable bitrate. Frame payloads are deterministic, not decoded. */
internal object StudioRecording {
    const val step = .024
    fun frames(seed: Int, n: Int = 180) = List(n) { index ->
        val high = index % 2 == 0
        ByteArray(if (high) 384 else 288) { (seed + index * 7 + it).toByte() }.apply {
            this[0] = -1
            this[1] = 0xfb.toByte()
            this[2] = (if (high) 0x94 else 0x74).toByte()
            this[3] = 0
        }
    }
    fun bytes(frames: List<ByteArray>) = java.io.ByteArrayOutputStream().apply { frames.forEach(::write) }.toByteArray()
    fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    fun proof(vararg parts: List<ByteArray>): BrinkAudioProof {
        var offset = 0L
        var count = 0
        val stride = ceil(1.5 / step).toInt()
        val rows = parts.map { frames ->
            val data = bytes(frames)
            count += frames.size
            val locator = if (frames.size <= stride * 2) "" else
                listOf(0, stride, stride * 2).joinToString("") { digest(frames[it]).take(8) }
            BrinkAudioProof.Part(offset, data.size.toLong(), count * step, digest(data), locator).also { offset += data.size }
        }
        return BrinkAudioProof(offset, rows)
    }
}

class BrinkTranscriptAlignmentTest {
    private val a = StudioRecording.frames(1)
    private val b = StudioRecording.frames(42)
    private val tail = StudioRecording.frames(12, 34)
    private fun verify(proof: BrinkAudioProof, data: ByteArray) =
        BrinkTranscriptAlignment(proof).advance({ data.inputStream(it.toInt(), data.size - it.toInt()) }, data.size.toLong(), true) {}

    @Test fun exactProofWorksWithoutHintsAndSameLengthReplacementFails() {
        val proof = StudioRecording.proof(a)
        val legacy = proof.copy(parts = proof.parts.map { it.copy(locator = "") })
        val data = StudioRecording.bytes(a)
        assertEquals(0.0, verify(legacy, data).single().shift, 0.0)
        data[data.lastIndex]++
        assertTrue(verify(legacy, data).isEmpty())
        assertTrue(verify(proof, data).isEmpty()) // all three locator hashes still match
    }

    @Test fun insertedAudioAndId3ShiftOnlyTheAffectedSectionAndJoinShortTail() {
        val proof = StudioRecording.proof(a, b, tail)
        val tag = byteArrayOf(73,68,51,4,0,0,0,0,0,2,1,2)
        val data = tag + StudioRecording.bytes(a + StudioRecording.frames(73, 50) + b + tail)
        val spans = verify(proof, data)
        assertEquals(2, spans.size)
        assertEquals(0.0, spans[0].shift, .00001)
        assertEquals(1.2, spans[1].shift, .00001)
        assertEquals(proof.parts.last().end, spans[1].end, .00001)
        val cues = listOf(TranscriptCue(1, 100, "a"), TranscriptCue(4200, 4400, "edit"), TranscriptCue(4600, 4900, "b"))
        assertEquals(listOf(1L, 0L, 5800L), BrinkCloudTranscripts.present(cues, spans).cues.map { it.startMs })
    }

    @Test fun removedAudioShiftsLaterSpeechAndAmbiguousOrReorderedAudioIsRejected() {
        val proof = StudioRecording.proof(a, b)
        val spans = verify(proof, StudioRecording.bytes(b))
        assertEquals(-4.32, spans.single().shift, .00001)
        assertTrue(verify(proof, StudioRecording.bytes(b + a)).isEmpty())
        assertTrue(verify(StudioRecording.proof(a), StudioRecording.bytes(a + a)).isEmpty())
    }

    @Test fun progressiveVerificationReusesPrefixAndRetriesPartialFrames() {
        val index = BrinkTranscriptAlignment(StudioRecording.proof(a, b))
        val data = StudioRecording.bytes(a + b)
        val starts = mutableListOf<Long>()
        var available = StudioRecording.bytes(a).size + 7
        val source = BrinkProofAudio {
            starts += it
            ByteArrayInputStream(data, it.toInt(), available - it.toInt())
        }
        assertEquals(4.32, index.advance(source, available.toLong(), false) {}.single().end, .00001)
        starts.clear()
        available = data.size
        assertEquals(8.64, index.advance(source, available.toLong(), true) {}.single().end, .00001)
        assertTrue(starts.all { it >= data.size / 2 })
    }

    @Test fun hourLongStreamUsesFixedSizeReadsWithoutRetainingAudioOrRereadingThePrefix() {
        // A virtual 57.6 MB MP3. Repeated silence must never produce a unique locator.
        val frame = a.first()
        val size = 150_000L * frame.size
        var totalRead = 0L
        var largestRead = 0
        val source = BrinkProofAudio { start ->
            object : java.io.InputStream() {
                var position = start
                override fun read(): Int = error("expected buffered reads")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (position >= size) return -1
                    largestRead = maxOf(largestRead, length)
                    val count = minOf(length.toLong(), size - position).toInt()
                    var written = 0
                    while (written < count) {
                        val at = (position % frame.size).toInt()
                        val n = minOf(frame.size - at, count - written)
                        frame.copyInto(buffer, offset + written, at, at + n)
                        written += n
                        position += n
                    }
                    totalRead += count
                    return count
                }
            }
        }
        val proof = StudioRecording.proof(List(180) { frame })
        val index = BrinkTranscriptAlignment(proof)
        for (piece in 1..60) {
            assertTrue(index.advance(source, size / 60 * piece, piece == 60) {}.isEmpty())
        }
        assertEquals(size, index.offset)
        assertTrue(largestRead <= 65536)
        assertTrue(totalRead <= size + 60 * 65536)
    }

    @Test fun inconsistentFrameCountNeverAuthorizesAShift() {
        val proof = StudioRecording.proof(a)
        val changed = proof.copy(parts = listOf(proof.parts.single().copy(end = 179 * StudioRecording.step)))
        assertTrue(verify(changed, StudioRecording.bytes(tail + a)).isEmpty())
    }

    @Test fun boundedReadsCancellationAndMalformedProofs() {
        val proof = StudioRecording.proof(a, b)
        assertTrue(proof.valid(8.64))
        assertFalse(proof.valid(9.0))
        assertFalse(proof.copy(parts = proof.parts.reversed()).valid(8.64))
        assertFalse(proof.copy(bytes = Long.MAX_VALUE).valid(8.64))
        val data = StudioRecording.bytes(a + b)
        val audio = BrinkProofAudio { object : ByteArrayInputStream(data, it.toInt(), data.size - it.toInt()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                assertTrue(len <= 65536)
                return super.read(b, off, len)
            }
        } }
        val index = BrinkTranscriptAlignment(proof)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            index.advance(audio, data.size.toLong(), true) { throw kotlinx.coroutines.CancellationException() }
        }
        assertEquals(1, index.advance(audio, data.size.toLong(), true) {}.size)
    }
}
