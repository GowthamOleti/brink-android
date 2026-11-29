package club.cred.brink

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable
import java.io.File
import java.nio.ByteOrder
import kotlin.math.floor

/** 16 kHz mono PCM16 slice of an episode. [startMs] is the slice's offset into the episode. */
internal class BrinkSpeechChunk(val startMs: Long, val samples: ShortArray) {
    val endMs: Long get() = startMs + samples.size * 1000L / BrinkSpeechChunker.RATE
}

/** Downmixes interleaved PCM and resamples it to 16 kHz by linear interpolation, carrying phase across blocks. */
internal class BrinkSpeechResampler(private val inputRate: Int, private val channels: Int) {
    private val step = inputRate.toDouble() / BrinkSpeechChunker.RATE
    private var position = 0.0 // next output sample, in input frames relative to the current block start
    private var last = 0f
    private var started = false

    init { require(inputRate > 0 && channels > 0) { "Invalid PCM format" } }

    /** [mono] receives each 16 kHz sample in order. [frames] counts interleaved frames in [read]. */
    fun push(frames: Int, read: (frame: Int, channel: Int) -> Float, mono: (Short) -> Unit) {
        if (frames <= 0) return
        fun frame(index: Int): Float {
            var sum = 0f
            for (channel in 0 until channels) sum += read(index, channel)
            return sum / channels
        }
        if (!started) { last = frame(0); started = true; position = 0.0 }
        while (position < frames - 1) {
            val index = floor(position).toInt()
            val fraction = (position - index).toFloat()
            val a = if (index < 0) last else frame(index)
            val b = frame(index + 1)
            mono(clamp(a + (b - a) * fraction))
            position += step
        }
        position -= frames
        last = frame(frames - 1)
    }

    private fun clamp(value: Float): Short = value.coerceIn(-32768f, 32767f).toInt().toShort()
}

/**
 * Cuts the 16 kHz stream into recognition requests. Each cut lands on the quietest 100 ms frame between
 * [MIN_SECONDS] and [MAX_SECONDS], so words are rarely split. Holds at most one request of samples.
 */
internal class BrinkSpeechChunker(startMs: Long) {
    companion object {
        const val RATE = 16_000
        const val MIN_SECONDS = 10
        const val MAX_SECONDS = 20
        private const val FRAME = RATE / 10
        /** A tail shorter than this is not worth a request (the recognizer rejects tiny inputs). */
        private const val MIN_TAIL = RATE / 2
    }
    private val buffer = ShortArray(RATE * MAX_SECONDS)
    private var size = 0
    private var offsetSamples = startMs * RATE / 1000

    /** Appends one sample; returns a finished chunk when the buffer filled. */
    fun add(sample: Short): BrinkSpeechChunk? {
        buffer[size++] = sample
        return if (size == buffer.size) cut() else null
    }

    fun finish(): BrinkSpeechChunk? {
        if (size < MIN_TAIL) { size = 0; return null }
        return emit(size)
    }

    private fun cut(): BrinkSpeechChunk {
        var best = buffer.size
        var bestEnergy = Long.MAX_VALUE
        var frameStart = RATE * MIN_SECONDS
        while (frameStart + FRAME <= buffer.size) {
            var energy = 0L
            for (i in frameStart until frameStart + FRAME) { val v = buffer[i].toLong(); energy += v * v }
            if (energy < bestEnergy) { bestEnergy = energy; best = frameStart + FRAME / 2 }
            frameStart += FRAME
        }
        return emit(best)
    }

    private fun emit(count: Int): BrinkSpeechChunk {
        val chunk = BrinkSpeechChunk(offsetSamples * 1000 / RATE, buffer.copyOf(count))
        offsetSamples += count
        System.arraycopy(buffer, count, buffer, 0, size - count)
        size -= count
        return chunk
    }
}

/**
 * Pull-based decoder for a downloaded episode: each [next] decodes only until one chunk is ready, so memory stays
 * at one chunk plus codec buffers regardless of episode length. Resumes at [startMs] for checkpointed jobs.
 */
internal class BrinkSpeechChunkReader(file: File, private val startMs: Long) : Closeable {
    private val extractor = MediaExtractor()
    private val decoder: MediaCodec
    private val chunker = BrinkSpeechChunker(startMs)
    private val info = MediaCodec.BufferInfo()
    private val pending = ArrayDeque<BrinkSpeechChunk>()
    private var resampler: BrinkSpeechResampler? = null
    private var channels = 1
    private var rate = 0
    private var float = false
    private var inputDone = false
    private var outputDone = false
    private var finished = false
    private val startUs = startMs * 1000
    /** Episode length from the container, or 0 when unknown. */
    val durationMs: Long

    init {
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("This download has no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0
            if (startMs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder.configure(format, null, null, 0)
            decoder.start()
        } catch (failure: Exception) { extractor.release(); throw failure }
    }

    /** Blocking. Returns null at the end of the audio. Call from an IO thread and check cancellation via [active]. */
    fun next(active: () -> Unit): BrinkSpeechChunk? {
        while (true) {
            pending.removeFirstOrNull()?.let { return it }
            if (finished) return null
            active()
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val input = decoder.getInputBuffer(index)!!
                    val read = extractor.readSampleData(input, 0)
                    if (read < 0) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                    } else {
                        decoder.queueInputBuffer(index, 0, read, extractor.sampleTime, 0); extractor.advance()
                    }
                }
            }
            if (outputDone) { finished = true; chunker.finish()?.let(pending::addLast); continue }
            val index = decoder.dequeueOutputBuffer(info, 10_000)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> configure(decoder.outputFormat)
                index >= 0 -> {
                    drain(index)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
    }

    private fun configure(format: MediaFormat) {
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        float = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        resampler = BrinkSpeechResampler(rate, channels)
    }

    private fun drain(index: Int) {
        try {
            if (info.size <= 0) return
            if (resampler == null) configure(decoder.outputFormat)
            val output = decoder.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            output.position(info.offset); output.limit(info.offset + info.size)
            val bytesPerFrame = channels * if (float) 4 else 2
            var frames = info.size / bytesPerFrame
            var skip = 0
            // After a seek, discard audio before the checkpoint so resumed timing stays exact.
            if (info.presentationTimeUs < startUs) {
                skip = ((startUs - info.presentationTimeUs) * rate / 1_000_000).toInt().coerceAtMost(frames)
                frames -= skip
            }
            if (frames <= 0) return
            val shorts = if (float) null else output.asShortBuffer()
            val floats = if (float) output.asFloatBuffer() else null
            val baseSample = skip * channels // views start at info.offset
            resampler!!.push(frames, { frame, channel ->
                val at = baseSample + frame * channels + channel
                if (floats != null) floats.get(at) * 32767f else shorts!!.get(at).toFloat()
            }) { sample -> chunker.add(sample)?.let(pending::addLast) }
        } finally { decoder.releaseOutputBuffer(index, false) }
    }

    override fun close() {
        runCatching { decoder.stop() }; runCatching { decoder.release() }; extractor.release()
    }
}
