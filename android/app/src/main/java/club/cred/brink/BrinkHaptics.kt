package club.cred.brink

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

internal enum class BrinkHaptic { Press, Selection, Confirm, Reject, ToggleOn, ToggleOff, DragStart, DragEnd, Reorder, SliderTick }
internal val LocalBrinkFeedback = staticCompositionLocalOf<(BrinkHaptic) -> Unit> { {} }

/**
 * Respects Android's system haptic preference on every path. Rich vibrators play the platform
 * constant; other motors get Brink's own short pulses (see [BrinkHapticEngine]).
 */
internal fun View.brinkFeedback(event: BrinkHaptic) = BrinkHapticEngine.perform(this, event)

internal fun brinkPlatformHaptic(event: BrinkHaptic): Int = when (event) {
    BrinkHaptic.Press -> HapticFeedbackConstants.CONTEXT_CLICK
    BrinkHaptic.Selection -> HapticFeedbackConstants.CLOCK_TICK
    BrinkHaptic.Confirm -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
    BrinkHaptic.Reject -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
    BrinkHaptic.ToggleOn -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
    BrinkHaptic.ToggleOff -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CONTEXT_CLICK
    BrinkHaptic.DragStart -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.LONG_PRESS
    BrinkHaptic.DragEnd -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CONTEXT_CLICK
    BrinkHaptic.Reorder -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CLOCK_TICK
    BrinkHaptic.SliderTick -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
}
