package club.cred.brink

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Same 512-sample spectrum, octave spacing and attack/release as BrinkVoiceGlowSignal on iOS. */
internal class BrinkVoiceSignal {
    val samples = FloatArray(512)
    private val imaginary = FloatArray(512)
    private val cosine = FloatArray(256) { cos(PI * it / 256).toFloat() }
    private val sine = FloatArray(256) { sin(PI * it / 256).toFloat() }
    private val window = FloatArray(512) { (.5 - .5 * cos(PI * it / 256)).toFloat() }
    private val peaks = FloatArray(8) { .25f }
    val bands = FloatArray(8)
    private var peak = .05f
    private var envelope = 0f

    /** Consumes samples in place. A missing frame releases the glow just like silence. */
    fun advance(available: Boolean): Float {
        var sum = 0f
        if (available) for (sample in samples) sum += sample * sample
        val rms = sqrt(sum / samples.size)
        peak = maxOf(rms, peak * .997f, .02f)
        val level = rms / peak
        envelope += (level - envelope) * if (level > envelope) .55f else .12f
        if (rms > 0f) spectrum()
        for (band in bands.indices) {
            val lower = 1 shl band
            var magnitude = 0f
            if (rms > 0f) for (i in lower until lower * 2) {
                magnitude += sqrt(samples[i] * samples[i] + imaginary[i] * imaginary[i])
            }
            val mean = magnitude / (lower * 256)
            val energy = if (mean <= .0001f) 0f else (1f + log10(mean) / 4f).coerceAtMost(1f)
            peaks[band] = maxOf(energy, peaks[band] * .997f, .125f)
            val value = energy / peaks[band]
            bands[band] += (value - bands[band]) * if (value > bands[band]) .5f else .18f
        }
        return if (envelope < .04f) 0f else envelope
    }

    // In-place radix-2 FFT. All working storage belongs to this strip, never the audio callback.
    private fun spectrum() {
        imaginary.fill(0f)
        for (i in samples.indices) samples[i] *= window[i]
        for (i in samples.indices) {
            val j = Integer.reverse(i) ushr 23
            if (j > i) {
                val temp = samples[i]
                samples[i] = samples[j]
                samples[j] = temp
            }
        }
        var half = 1
        while (half < samples.size) {
            val step = 256 / half
            for (base in samples.indices step half * 2) {
                for (k in 0 until half) {
                    val i = base + k
                    val j = i + half
                    val c = cosine[k * step]
                    val s = sine[k * step]
                    val real = samples[j] * c + imaginary[j] * s
                    val imag = imaginary[j] * c - samples[j] * s
                    samples[j] = samples[i] - real
                    imaginary[j] = imaginary[i] - imag
                    samples[i] += real
                    imaginary[i] += imag
                }
            }
            half *= 2
        }
    }
}
