package club.cred.brink

import android.os.SystemClock
import android.os.VibrationEffect
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Look-ahead envelope plan for the carousel drag. Pure; unit tested.
 *
 * Rich motors keep the tuned 8 ms steps and 1..100 strength. Other motors that can vary strength get
 * the same curve lifted to 70..210 (cheap motors don't spin up below ~60), 16 ms steps, and fewer
 * re-sends: every send stops and restarts the motor, which reads as choppy before Android 12.
 */
internal class BrinkSweepPlan(private val rich: Boolean) {
    internal class Envelope(val timings: LongArray, val amplitudes: IntArray)

    private var playingUntil = 0L
    private var currentAmplitude = 0
    private var lastSentAt = Long.MIN_VALUE / 2

    /** [intensity] is the carousel's 1..100 drag intensity. Null when the playing envelope already covers it. */
    fun next(intensity: Int, nowMs: Long): Envelope? {
        val level = intensity.coerceIn(1, 100)
        val target = if (rich) level else 70 + 140 * (level - 1) / 99
        val playing = nowMs < playingUntil
        if (!rich && playing && nowMs - lastSentAt < BASIC_RESEND_MS &&
            abs(target - currentAmplitude) < max(8, currentAmplitude / 5)) return null
        val start = if (playing) currentAmplitude else 0
        // Replace a short envelope before its tail, starting from the previous level rather than zero.
        // A halted drag cannot leave a long scheduled vibration.
        val amplitudes = intArrayOf(start, (start * 2 + target) / 3, (start + target * 2) / 3,
            target, target, target, target / 2, target / 4, 0)
        val step = if (rich) 8L else 16L
        val timings = LongArray(amplitudes.size) { if (it == 0) 0 else step }
        playingUntil = nowMs + step * 8
        currentAmplitude = target
        lastSentAt = nowMs
        return Envelope(timings, amplitudes)
    }

    fun isPlaying(nowMs: Long) = nowMs < playingUntil

    fun reset() {
        playingUntil = 0
        currentAmplitude = 0
    }

    companion object { const val BASIC_RESEND_MS = 80L }
}

/** A gap-free rise/fall envelope. Never turn amplitude steps into repeated full-strength taps. */
internal class BrinkSweepHaptics(private val view: View) {
    private val motor = BrinkHapticMotor.of(view.context)
    private val vibrator = BrinkHapticMotor.vibrator(view.context)
    private val plan = BrinkSweepPlan(motor.rich)

    fun play(amplitude: Int) {
        if (!view.isAttachedToWindow || !BrinkHapticEngine.systemAllows(view)) return
        val target = vibrator ?: return
        // An on/off motor cannot render continuous intensity; do not substitute taps.
        if (!motor.present || !motor.amplitudeControl) return
        val envelope = plan.next(amplitude, SystemClock.uptimeMillis()) ?: return
        BrinkHapticEngine.handler.post {
            runCatching { BrinkHapticEngine.vibrate(target, VibrationEffect.createWaveform(envelope.timings, envelope.amplitudes, -1)) }
        }
    }

    fun stop() {
        val target = vibrator
        if (target != null && plan.isPlaying(SystemClock.uptimeMillis())) BrinkHapticEngine.handler.post { target.cancel() }
        plan.reset()
    }
}
