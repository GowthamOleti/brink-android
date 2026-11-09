package club.cred.brink

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.nio.ByteBuffer

/** Clip ranges: bounded to five minutes so exports stay small and quick on entry-level phones. */
internal object BrinkClipPolicy {
    const val MAX_MS = 5 * 60_000L
    const val DEFAULT_MS = 30_000L
    fun initial(positionMs: Long, durationMs: Long): Pair<Long, Long> {
        val start = positionMs.coerceAtLeast(0)
        val end = if (durationMs > 0) (start + DEFAULT_MS).coerceAtMost(durationMs) else start + DEFAULT_MS
        return (if (end - start < 1_000 && durationMs > 0) (durationMs - DEFAULT_MS).coerceAtLeast(0) else start) to end
    }
    fun normalize(startMs: Long, endMs: Long, durationMs: Long): Pair<Long, Long> {
        val limit = if (durationMs > 0) durationMs else Long.MAX_VALUE
        val start = startMs.coerceIn(0, (limit - 1_000).coerceAtLeast(0))
        val end = endMs.coerceIn(start + 1_000, minOf(limit, start + MAX_MS))
        return start to end
    }
}

/**
 * Audio clip export with platform codecs only: decode the selected range, re-encode AAC, mux .m4a.
 * Runs on an IO thread; cancellation is checked per buffer.
 */
internal object BrinkClipExporter {
    private const val TIMEOUT_US = 10_000L
    fun export(context: Context, source: Uri, startMs: Long, endMs: Long, output: File, checkActive: () -> Unit) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null; var encoder: MediaCodec? = null; var muxer: MediaMuxer? = null
        try {
            if (source.scheme == "http" || source.scheme == "https") extractor.setDataSource(source.toString(), emptyMap())
            else extractor.setDataSource(context, source, null)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: error("This episode has no audio track to clip")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val startUs = startMs * 1000; val endUs = endMs * 1000
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decoder = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME)!!).apply { configure(inputFormat, null, null, 0); start() }
            val info = MediaCodec.BufferInfo()
            var inputDone = false; var decodeDone = false; var encodeDone = false
            var muxTrack = -1; var muxStarted = false
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var writtenFrames = 0L
            val pending = ArrayDeque<ByteArray>()
            fun startEncoder() {
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 128_000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                    }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }
            while (!encodeDone) {
                checkActive()
                if (!inputDone) decoder.dequeueInputBuffer(TIMEOUT_US).takeIf { it >= 0 }?.let { index ->
                    val buffer = decoder.getInputBuffer(index)!!
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0 || extractor.sampleTime > endUs) { decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0); extractor.advance() }
                }
                if (!decodeDone) {
                    val out = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) decoder.outputFormat.let { f ->
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else if (out >= 0) {
                        val pcm = decoder.getOutputBuffer(out)!!
                        if (info.size > 0 && info.presentationTimeUs in startUs..endUs) {
                            val bytes = ByteArray(info.size); pcm.position(info.offset); pcm.get(bytes); pending.addLast(bytes)
                        }
                        decoder.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decodeDone = true
                    }
                }
                if (encoder == null && (pending.isNotEmpty() || decodeDone)) startEncoder()
                val codec = encoder ?: continue
                codec.dequeueInputBuffer(TIMEOUT_US).takeIf { it >= 0 }?.let { index ->
                    val buffer = codec.getInputBuffer(index)!!
                    val chunk = pending.removeFirstOrNull()
                    if (chunk != null) {
                        val length = minOf(chunk.size, buffer.capacity())
                        buffer.clear(); buffer.put(chunk, 0, length)
                        if (length < chunk.size) pending.addFirst(chunk.copyOfRange(length, chunk.size))
                        val pts = writtenFrames * 1_000_000L / sampleRate
                        writtenFrames += length / (2 * channels)
                        codec.queueInputBuffer(index, 0, length, pts, 0)
                    } else if (decodeDone) codec.queueInputBuffer(index, 0, 0, writtenFrames * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    else codec.queueInputBuffer(index, 0, 0, 0, 0)
                }
                val encoded = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (encoded == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { muxTrack = muxer!!.addTrack(codec.outputFormat); muxer!!.start(); muxStarted = true }
                else if (encoded >= 0) {
                    val data: ByteBuffer = codec.getOutputBuffer(encoded)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxStarted) { data.position(info.offset); data.limit(info.offset + info.size); muxer!!.writeSampleData(muxTrack, data, info) }
                    codec.releaseOutputBuffer(encoded, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encodeDone = true
                }
            }
            check(muxStarted && writtenFrames > 0) { "The clip contained no audio" }
        } catch (failure: Throwable) { output.delete(); throw failure }
        finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { muxer?.stop() }; runCatching { muxer?.release() }
            extractor.release()
        }
    }
}

/**
 * Pocket Casts video clips: the episode card with a filling progress bar, muxed with the AAC clip into an .mp4 for
 * apps that only accept video. Encoded on the phone at 720 × 720 and 2 frames a second to stay light on low-end devices.
 */
internal object BrinkClipVideo {
    const val SIZE = 720
    private const val FPS = 2
    private const val TIMEOUT_US = 10_000L
    /** Progress bar geometry on the square frame (rows and columns, even-aligned for chroma). */
    const val BAR_TOP = SIZE - 64; const val BAR_HEIGHT = 8; const val BAR_MARGIN = 56

    class Planes(val y: ByteArray, val u: ByteArray, val v: ByteArray)
    /** ARGB → planar YUV 4:2:0, BT.601 limited range. Pure, so it is unit-tested. */
    fun yuv(pixels: IntArray, width: Int, height: Int): Planes {
        require(width % 2 == 0 && height % 2 == 0 && pixels.size == width * height)
        val y = ByteArray(width * height); val u = ByteArray(width * height / 4); val v = ByteArray(width * height / 4)
        for (row in 0 until height) for (col in 0 until width) {
            val c = pixels[row * width + col]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            y[row * width + col] = ((((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(16, 235)).toByte()
            if (row % 2 == 0 && col % 2 == 0) {
                val index = (row / 2) * (width / 2) + col / 2
                u[index] = ((((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(16, 240)).toByte()
                v[index] = ((((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(16, 240)).toByte()
            }
        }
        return Planes(y, u, v)
    }
    fun frameCount(durationMs: Long): Int = ((durationMs.coerceIn(1, 10 * 60_000L) * FPS + 999) / 1000).toInt().coerceIn(1, 5 * 60 * FPS + FPS)
    /** Filled bar width in pixels for [frame] of [frames]. */
    fun filled(frame: Int, frames: Int): Int = if (frames <= 1) SIZE - 2 * BAR_MARGIN
        else ((SIZE - 2 * BAR_MARGIN).toLong() * frame / (frames - 1)).toInt()

    /** Draws the grey bar track onto a square [card] and returns its pixels for [yuv]. */
    fun base(card: Bitmap): IntArray {
        val frame = Bitmap.createScaledBitmap(card, SIZE, SIZE, true).copy(Bitmap.Config.ARGB_8888, true)
        android.graphics.Canvas(frame).drawRect(BAR_MARGIN.toFloat(), BAR_TOP.toFloat(), (SIZE - BAR_MARGIN).toFloat(), (BAR_TOP + BAR_HEIGHT).toFloat(),
            android.graphics.Paint().apply { color = 0xFF4A4A4A.toInt() })
        return IntArray(SIZE * SIZE).also { frame.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE); frame.recycle() }
    }

    private fun write(plane: android.media.Image.Plane, data: ByteArray, width: Int, height: Int) {
        val buffer = plane.buffer; val rowStride = plane.rowStride; val pixelStride = plane.pixelStride
        for (row in 0 until height) {
            if (pixelStride == 1) { buffer.position(row * rowStride); buffer.put(data, row * width, width) }
            else for (col in 0 until width) buffer.put(row * rowStride + col * pixelStride, data[row * width + col])
        }
    }

    fun export(planes: Planes, audio: File, durationMs: Long, output: File, checkActive: () -> Unit) {
        val audioSource = MediaExtractor()
        var encoder: MediaCodec? = null; var muxer: MediaMuxer? = null
        try {
            audioSource.setDataSource(audio.path)
            val audioTrackIndex = (0 until audioSource.trackCount).first { audioSource.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            audioSource.selectTrack(audioTrackIndex)
            val audioFormat = audioSource.getTrackFormat(audioTrackIndex)
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also { encoder = it }
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, SIZE, SIZE).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 600_000); setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val frames = frameCount(durationMs)
            val info = MediaCodec.BufferInfo()
            var frame = 0; var inputDone = false; var outputDone = false
            var videoTrack = -1; var audioTrack = -1; var started = false
            while (!outputDone) {
                checkActive()
                if (!inputDone) codec.dequeueInputBuffer(TIMEOUT_US).takeIf { it >= 0 }?.let { index ->
                    if (frame >= frames) { codec.queueInputBuffer(index, 0, 0, frame * 1_000_000L / FPS, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else {
                        val image = codec.getInputImage(index) ?: error("This phone can't make video clips. Share audio instead.")
                        val planesOut = image.planes
                        write(planesOut[0], planes.y, SIZE, SIZE); write(planesOut[1], planes.u, SIZE / 2, SIZE / 2); write(planesOut[2], planes.v, SIZE / 2, SIZE / 2)
                        val y = planesOut[0]; val fill = filled(frame, frames)
                        for (row in BAR_TOP until BAR_TOP + BAR_HEIGHT) for (col in BAR_MARGIN until BAR_MARGIN + fill)
                            y.buffer.put(row * y.rowStride + col * y.pixelStride, 235.toByte())
                        codec.queueInputBuffer(index, 0, SIZE * SIZE * 3 / 2, frame * 1_000_000L / FPS, 0)
                        frame++
                    }
                }
                val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = mux.addTrack(codec.outputFormat); audioTrack = mux.addTrack(audioFormat); mux.start(); started = true
                } else if (out >= 0) {
                    val data = codec.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) { data.position(info.offset); data.limit(info.offset + info.size); mux.writeSampleData(videoTrack, data, info) }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            check(started) { "The video clip could not be made" }
            val sample = ByteBuffer.allocate(if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(4096, 1 shl 20) else 256 * 1024)
            val audioInfo = MediaCodec.BufferInfo()
            while (true) {
                checkActive()
                val size = audioSource.readSampleData(sample, 0)
                if (size < 0) break
                audioInfo.set(0, size, audioSource.sampleTime, if (audioSource.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mux.writeSampleData(audioTrack, sample, audioInfo)
                audioSource.advance()
            }
        } catch (failure: Throwable) { output.delete(); throw failure }
        finally {
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { muxer?.stop() }; runCatching { muxer?.release() }
            audioSource.release()
        }
    }
}

/** QR codes for share links, encoded with ZXing and drawn black on white. */
internal object BrinkQrCodes {
    fun bitmap(text: String, size: Int = 720): Bitmap {
        require(text.isNotBlank() && text.length <= 2_000) { "Nothing to encode" }
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix.get(index % matrix.width, index / matrix.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }
}
