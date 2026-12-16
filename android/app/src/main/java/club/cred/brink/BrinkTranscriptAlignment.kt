package club.cred.brink

import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A Studio proof describes the catalog recording, never the listener's byte offsets. */
internal data class BrinkAudioProof(val bytes: Long, val parts: List<Part>) {
    data class Part(val offset: Long, val length: Long, val end: Double, val digest: String, val locator: String = "")
    fun valid(seconds: Double): Boolean {
        if (bytes !in 1..MAX_BYTES || parts.size !in 1..256 || !seconds.isFinite()) return false
        var cursor = parts.first().offset
        if (cursor !in 0..(8L * 1024 * 1024 + 4096)) return false
        var start = 0.0
        for (part in parts) {
            if (part.offset != cursor || part.length !in 1..12_000_000L || !part.end.isFinite() ||
                part.end <= start || part.end - start > 300 || !digest.matches(part.digest) ||
                (part.locator.isNotEmpty() && !hint.matches(part.locator))) return false
            start = part.end
            cursor += part.length
        }
        return cursor <= bytes && abs(start - seconds) < .01
    }
    companion object {
        const val MAX_BYTES = 640_000_000L
        private val digest = Regex("[0-9a-f]{64}")
        private val hint = Regex("[0-9a-f]{24}")
    }
}

/** Open a contiguous, local-only snapshot at a byte offset. No upstream network fallback. */
internal fun interface BrinkProofAudio {
    fun open(offset: Long): InputStream
}

internal data class BrinkVerifiedSpan(val start: Double, val end: Double, val shift: Double)

/**
 * PlaybackFrames.PartIndex. Keep just three seconds of frame positions and one candidate per part.
 * A locator selects bytes to hash, never authorizes timestamps. Advance only over newly committed
 * complete frames, so a long stream doesn't require an in-memory frame table or repeated prefix scans.
 */
internal class BrinkTranscriptAlignment(private val proof: BrinkAudioProof) {
    private val hash = MessageDigest.getInstance("SHA-256")
    private val scratch = ByteArray(64 * 1024)
    private val digest = ByteArray(32)
    private val frame = ByteArray(2048)
    private val recent = IntArray(256)
    private val positions = LongArray(256)
    private var frames = 0
    private var step = 0.0
    var offset = 0L
        private set

    private class Candidate(val part: BrinkAudioProof.Part, val start: Double) {
        val first = part.locator.take(8).toLongOrNull(16)?.toInt()
        val middle = part.locator.drop(8).take(8).toLongOrNull(16)?.toInt()
        val last = part.locator.takeLast(8).toLongOrNull(16)?.toInt()
        var index = -1
        var position = 0L
        var checked = false
        var verified = false
    }
    private val candidates = proof.parts.mapIndexed { i, part -> Candidate(part, proof.parts.getOrNull(i - 1)?.end ?: 0.0) }
    private val wanted = candidates.filter { it.last != null }.groupBy { it.last!! }

    private fun matches(input: InputStream, part: BrinkAudioProof.Part, check: () -> Unit): Boolean {
        hash.reset()
        var remaining = part.length
        while (remaining > 0) {
            check()
            val n = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
            if (n <= 0) return false
            hash.update(scratch, 0, n)
            remaining -= n
        }
        return digestMatches(part)
    }

    // Check frame count and byte length together, including variable bitrate and the linked short tail.
    private fun matchesFrames(input: InputStream, part: BrinkAudioProof.Part, count: Int, check: () -> Unit): Boolean {
        val data = DataInputStream(input.buffered(64 * 1024))
        hash.reset()
        var remaining = part.length
        repeat(count) { i ->
            if (i % 256 == 0) check()
            if (remaining < 4) return false
            data.readFully(frame, 0, 4)
            val length = frameLength()
            if (length > remaining) return false
            data.readFully(frame, 4, length - 4)
            hash.update(frame, 0, length)
            remaining -= length
        }
        return remaining == 0L && digestMatches(part)
    }

    private fun digestMatches(part: BrinkAudioProof.Part): Boolean {
        hash.digest(digest, 0, digest.size)
        return digest.indices.all { i ->
            (digest[i].toInt() and 255) == part.digest[2*i].digitToInt(16) * 16 + part.digest[2*i+1].digitToInt(16)
        }
    }

    fun advance(audio: BrinkProofAudio, available: Long, complete: Boolean, check: () -> Unit): List<BrinkVerifiedSpan> {
        require(available in offset..BrinkAudioProof.MAX_BYTES)
        val last = proof.parts.last()
        // Fast path for identical downloads, including older catalogs without frame hints.
        if (complete && offset == 0L && available == proof.bytes && available - last.offset - last.length <= 4096 &&
            audio.open(proof.parts.first().offset).use { input -> proof.parts.all { matches(input, it, check) } }) {
            return listOf(BrinkVerifiedSpan(0.0, last.end, 0.0))
        }
        if (wanted.isEmpty() || available < 10) return emptyList()
        if (offset == 0L) {
            audio.open(0).use { DataInputStream(it).readFully(frame, 0, 10) }
            if (byte(0) == 73 && byte(1) == 68 && byte(2) == 51) {
                var size = 0L
                for (i in 6..9) { require(byte(i) < 128); size = size * 128 + byte(i) }
                val base = size + 10 + if (byte(3) == 4 && byte(5) and 16 != 0) 10 else 0
                require(base <= 8 * 1024 * 1024)
                if (base >= available) return emptyList()
                offset = base
            }
        }
        DataInputStream(audio.open(offset).buffered(64 * 1024)).use { input ->
            while (available - offset >= 4) {
                if (frames % 256 == 0) check()
                input.readFully(frame, 0, 4)
                if (complete && available - offset == 128L && byte(0) == 84 && byte(1) == 65 && byte(2) == 71) break
                require(frames < 800_000)
                val length = frameLength()
                if (available - offset < length) break
                input.readFully(frame, 4, length - 4)
                locate(length)
                offset += length
                frames++
            }
        }
        if (frames == 0) return emptyList()
        val spans = ArrayList<BrinkVerifiedSpan>()
        var lastFrame = 0
        var lastByte = 0L
        for (candidate in candidates) {
            val part = candidate.part
            val duration = part.end - candidate.start
            if (part === last && part.locator.isEmpty() && duration <= 3.1) {
                if (spans.lastOrNull()?.end != candidate.start) continue
                candidate.index = lastFrame
                candidate.position = lastByte
            }
            if (candidate.index < 0) continue
            val count = (duration / step).roundToInt()
            if (count <= 0 || abs(count * step - duration) >= .001 || candidate.index + count > frames ||
                candidate.position + part.length > offset) continue
            if (!candidate.checked) {
                candidate.verified = audio.open(candidate.position).use { matchesFrames(it, part, count, check) }
                candidate.checked = true
            }
            if (!candidate.verified) continue
            if (candidate.index < lastFrame || candidate.position < lastByte) return emptyList()
            val previous = spans.lastOrNull()
            if (previous?.end == candidate.start && lastFrame == candidate.index && lastByte == candidate.position) {
                spans[spans.lastIndex] = previous.copy(end = part.end)
            } else spans += BrinkVerifiedSpan(candidate.start, part.end, candidate.index * step - candidate.start)
            lastFrame = candidate.index + count
            lastByte = candidate.position + part.length
        }
        return spans
    }

    private fun byte(i: Int) = frame[i].toInt() and 255
    private fun frameLength(): Int {
        val a = byte(1)
        val b = byte(2)
        val version = (a shr 3) and 3
        val rate = b shr 4
        val sample = (b shr 2) and 3
        require(byte(0) == 255 && a and 224 == 224 && version != 1 &&
            (a shr 1) and 3 == 1 && rate in 1..14 && sample != 3)
        val hz = rates[sample] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        val interval = (if (version == 3) 1152.0 else 576.0) / hz
        require(step == 0.0 || step == interval)
        step = interval
        return (if (version == 3) 144000 * high[rate] else 72000 * low[rate]) / hz + ((b shr 1) and 1)
    }

    private fun locate(length: Int) {
        hash.reset()
        hash.update(frame, 0, length)
        hash.digest(digest, 0, digest.size)
        var key = 0
        for (i in 0..3) key = (key shl 8) or (digest[i].toInt() and 255)
        val stride = ceil(1.5 / step).toInt()
        val first = frames - 2 * stride
        if (first >= 0) wanted[key]?.forEach { candidate ->
            if (candidate.index != -2 && recent[first and 255] == candidate.first && recent[(frames - stride) and 255] == candidate.middle) {
                candidate.index = if (candidate.index == -1) first else -2 // ambiguous, including repeated silence
                candidate.position = positions[first and 255]
            }
        }
        recent[frames and 255] = key
        positions[frames and 255] = offset
    }

    companion object {
        private val rates = intArrayOf(44100, 48000, 32000)
        private val high = intArrayOf(0,32,40,48,56,64,80,96,112,128,160,192,224,256,320)
        private val low = intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160)
    }
}
