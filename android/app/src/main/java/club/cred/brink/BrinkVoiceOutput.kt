package club.cred.brink

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/** Only a visible strip holds a window. The playback thread never waits for the renderer. */
internal val brinkVoiceWindow = AtomicReference<BrinkVoiceWindow?>()

internal class BrinkVoiceWindow {
    // The output is buffered ahead of the sound. Read at Media3's playout head, not the write head.
    private val samples = ShortArray(65536)
    @Volatile private var end = 0L
    @Volatile private var start = 0L
    @Volatile var head = 0L
    private var lastHead = 0L

    fun reset() {
        start = Long.MAX_VALUE
        end = 0
        head = 0
    }

    fun append(buffer: ByteBuffer, offset: Int, stride: Int, firstFrame: Long) {
        if (firstFrame != end || start > firstFrame) start = firstFrame
        var frame = firstFrame
        var index = offset
        val reverse = buffer.order() != ByteOrder.LITTLE_ENDIAN
        while (index + stride <= buffer.position()) {
            val left = buffer.getShort(index)
            val right = if (stride >= 4) buffer.getShort(index + 2) else left
            val mixed = if (reverse) java.lang.Short.reverseBytes(left) + java.lang.Short.reverseBytes(right)
                else left + right
            samples[frame.toInt() and samples.lastIndex] = (mixed / 2).toShort()
            frame++
            index += stride
        }
        end = frame
    }

    fun read(target: FloatArray): Boolean {
        val position = head
        val first = position - target.size
        val written = end
        if (position == lastHead || position > written || first < start || written - first > samples.size) return false
        for (i in target.indices) target[i] = samples[(first.toInt() + i) and samples.lastIndex] / 32768f
        lastHead = position
        return true
    }
}

/** Observe only PCM actually accepted by AudioTrack, after silence trimming and playback speed. */
@OptIn(UnstableApi::class)
internal class BrinkVoiceOutputProvider(context: Context) :
    ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val output = super.getAudioOutput(config)
        if (config.encoding != C.ENCODING_PCM_16BIT || config.isOffload || config.isTunneling) return output
        val stride = Integer.bitCount(config.channelMask) * 2
        if (stride == 0) return output
        return object : ForwardingAudioOutput(output) {
            private var frames = 0L
            init { brinkVoiceWindow.get()?.reset() }

            override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                val offset = buffer.position()
                val result = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                if (buffer.position() > offset) {
                    brinkVoiceWindow.get()?.append(buffer, offset, stride, frames)
                    frames += (buffer.position() - offset) / stride
                }
                return result
            }

            override fun getPositionUs(): Long {
                val position = super.getPositionUs()
                brinkVoiceWindow.get()?.head = minOf(frames, position * config.sampleRate / 1_000_000L)
                return position
            }

            override fun flush() {
                super.flush()
                frames = 0
                brinkVoiceWindow.get()?.reset()
            }
        }
    }
}
