package club.cred.brink

import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View

/** A gap-free rise/fall envelope. Never turn amplitude steps into repeated full-strength taps. */
internal class BrinkSweepHaptics(private val view: View) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31)
        view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else view.context.getSystemService(Vibrator::class.java)
    private var playingUntil = 0L
    private var currentAmplitude = 0

    fun play(amplitude: Int) {
        if (!view.isAttachedToWindow || !view.isHapticFeedbackEnabled ||
            Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
        val motor = vibrator ?: return
        if (!motor.hasVibrator()) return
        // An on/off motor cannot render continuous intensity; do not substitute taps.
        if (!motor.hasAmplitudeControl()) return
        val target = amplitude.coerceIn(1, 100)
        val start = if (SystemClock.uptimeMillis() < playingUntil) currentAmplitude else 0
        // Replace a short look-ahead envelope before its tail, starting from the previous
        // level rather than zero. A halted drag cannot leave a long scheduled vibration.
        val amplitudes = intArrayOf(start, (start * 2 + target) / 3, (start + target * 2) / 3,
            target, target, target, target / 2, target / 4, 0)
        val timings = LongArray(amplitudes.size) { if (it == 0) 0 else 8 }
        val effect = VibrationEffect.createWaveform(timings, amplitudes, -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) motor.vibrate(effect, VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build())
            else motor.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
            playingUntil = SystemClock.uptimeMillis() + 64
            currentAmplitude = target
        }
    }

    fun stop() {
        if (SystemClock.uptimeMillis() < playingUntil) vibrator?.cancel()
        playingUntil = 0
        currentAmplitude = 0
    }
}
