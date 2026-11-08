package club.cred.brink

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

internal enum class BrinkHaptic { Press, Selection, Confirm, Reject, ToggleOn, ToggleOff, DragStart, DragEnd, Reorder, SliderTick }
internal val LocalBrinkFeedback = staticCompositionLocalOf<(BrinkHaptic) -> Unit> { {} }

/** Platform effects respect Android's system haptic preference; never bypass it with vibration. */
internal fun View.brinkFeedback(event: BrinkHaptic) {
    val effect = when (event) {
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
    performHapticFeedback(effect)
}
