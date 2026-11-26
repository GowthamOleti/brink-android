package club.cred.brink

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

/**
 * What this phone's vibrator renders well, measured once per process.
 *
 * `rich` motors (typically LRAs with a vendor effect HAL) play Android's haptic constants crisply.
 * Elsewhere the platform falls back to stock patterns: a tick waits ~125 ms before a 30 ms buzz, and
 * texture ticks, gesture ends and toggle-off are silent. Those phones get Brink's own short pulses.
 */
internal data class BrinkHapticMotor(val present: Boolean, val amplitudeControl: Boolean, val rich: Boolean) {
    companion object {
        @Volatile private var cached: BrinkHapticMotor? = null
        @Volatile private var cachedVibrator: Vibrator? = null

        fun vibrator(context: Context): Vibrator? = cachedVibrator ?: run {
            val app = context.applicationContext ?: context
            val found = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
                else app.getSystemService(Vibrator::class.java)
            found.also { cachedVibrator = it }
        }

        /** Capability queries are binder calls before Android 12; never repeat them per touch or frame. */
        fun of(context: Context): BrinkHapticMotor = cached ?: measure(vibrator(context)).also { cached = it }

        private fun measure(motor: Vibrator?): BrinkHapticMotor {
            if (motor == null || !runCatching { motor.hasVibrator() }.getOrDefault(false)) return BrinkHapticMotor(false, false, false)
            val amplitude = runCatching { motor.hasAmplitudeControl() }.getOrDefault(false)
            var rich = false
            if (Build.VERSION.SDK_INT >= 30) rich = runCatching {
                motor.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_TICK) ||
                    motor.areAllEffectsSupported(VibrationEffect.EFFECT_CLICK, VibrationEffect.EFFECT_TICK) ==
                        Vibrator.VIBRATION_EFFECT_SUPPORT_YES
            }.getOrDefault(false)
            return BrinkHapticMotor(true, amplitude, rich)
        }

        internal fun overrideForTests(motor: BrinkHapticMotor?) { cached = motor }
    }
}

/** Brink's own pulses for vibrators whose platform effects are late, buzzy or silent. Pure; unit tested. */
internal object BrinkBasicHaptics {
    internal class Pulse(val timings: LongArray, val amplitudes: IntArray, val gapMs: Long, val priority: Boolean)

    /**
     * Short single pulses read as crisp taps; long ones read as buzz. Motors without amplitude control
     * (ERM) need a little more on-time to spin up and are rate-limited harder so ticks never smear.
     */
    fun pulse(event: BrinkHaptic, amplitudeControl: Boolean): Pulse {
        val tick = if (amplitudeControl) 70L else 90L
        fun one(onMs: Long, ermMs: Long, strength: Float, gapMs: Long, priority: Boolean = false): Pulse {
            val level = if (amplitudeControl) (255 * strength).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
            return Pulse(longArrayOf(0, if (amplitudeControl) onMs else ermMs), intArrayOf(0, level), gapMs, priority)
        }
        return when (event) {
            BrinkHaptic.Press -> one(16, 20, .55f, 50)
            BrinkHaptic.Selection -> one(12, 16, .4f, tick)
            BrinkHaptic.Confirm -> one(24, 30, .8f, 0, priority = true)
            BrinkHaptic.Reject -> {
                val level = if (amplitudeControl) 180 else VibrationEffect.DEFAULT_AMPLITUDE
                val on = if (amplitudeControl) 16L else 20L
                Pulse(longArrayOf(0, on, 70, on), intArrayOf(0, level, 0, level), 0, priority = true)
            }
            BrinkHaptic.ToggleOn -> one(20, 24, .7f, 50)
            BrinkHaptic.ToggleOff -> one(12, 16, .45f, 50)
            BrinkHaptic.DragStart -> one(28, 36, .8f, 0, priority = true)
            BrinkHaptic.DragEnd -> one(14, 16, .5f, 50)
            BrinkHaptic.Reorder -> one(12, 16, .45f, tick)
            BrinkHaptic.SliderTick -> one(10, 16, .35f, tick)
        }
    }
}

/** Routes every Brink haptic to the platform on rich motors and to Brink's pulses elsewhere. */
internal object BrinkHapticEngine {
    private var lastPulseAt = Long.MIN_VALUE / 2

    /** One background thread for continuous envelopes so frequent sends never block the UI thread. */
    val handler: Handler by lazy { Handler(HandlerThread("brink-haptics").apply { start() }.looper) }

    fun systemAllows(view: View): Boolean = view.isHapticFeedbackEnabled &&
        Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    fun vibrate(motor: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) motor.vibrate(effect, VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build())
        // Before 13, touch intensity and battery saver apply to the sonification usage.
        else motor.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
    }

    /** Main thread. The app-level toggle is checked by the caller. */
    fun perform(view: View, event: BrinkHaptic) {
        val motor = BrinkHapticMotor.of(view.context)
        if (!motor.present) return
        if (motor.rich) { view.performHapticFeedback(platformConstant(event)); return }
        if (!systemAllows(view)) return
        val pulse = BrinkBasicHaptics.pulse(event, motor.amplitudeControl)
        val now = SystemClock.uptimeMillis()
        if (!pulse.priority && now - lastPulseAt < pulse.gapMs) return
        lastPulseAt = now
        val vibrator = BrinkHapticMotor.vibrator(view.context) ?: return
        runCatching { vibrate(vibrator, VibrationEffect.createWaveform(pulse.timings, pulse.amplitudes, -1)) }
    }

    internal fun platformConstant(event: BrinkHaptic): Int = brinkPlatformHaptic(event)
}

/** Seek ticks: SEEK_TICK_STEPS per track width plus every chapter boundary, independent of episode length. */
internal const val SEEK_TICK_STEPS = 40

internal fun brinkSeekTickStep(fraction: Float, chapterBreaks: List<Float>): Long {
    val value = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val bucket = (value * SEEK_TICK_STEPS).toLong().coerceAtMost(SEEK_TICK_STEPS.toLong())
    val chapter = chapterBreaks.count { it <= value }.toLong()
    return chapter * (SEEK_TICK_STEPS + 1) + bucket
}

/** Material component haptics on basic motors, mapped to the closest Brink pulse. */
internal fun brinkHapticFor(type: HapticFeedbackType): BrinkHaptic = when (type) {
    HapticFeedbackType.LongPress -> BrinkHaptic.DragStart
    HapticFeedbackType.TextHandleMove, HapticFeedbackType.SegmentFrequentTick -> BrinkHaptic.SliderTick
    HapticFeedbackType.SegmentTick -> BrinkHaptic.Selection
    HapticFeedbackType.Confirm -> BrinkHaptic.Confirm
    HapticFeedbackType.Reject -> BrinkHaptic.Reject
    HapticFeedbackType.ToggleOn -> BrinkHaptic.ToggleOn
    HapticFeedbackType.ToggleOff -> BrinkHaptic.ToggleOff
    HapticFeedbackType.GestureEnd -> BrinkHaptic.DragEnd
    HapticFeedbackType.GestureThresholdActivate -> BrinkHaptic.Reorder
    else -> BrinkHaptic.Press
}
