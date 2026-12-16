package club.cred.brink

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onKeyEvent
import android.view.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

internal fun brinkMenuKey(code: Int, shift: Boolean): Boolean =
    code == KeyEvent.KEYCODE_MENU || (shift && code == KeyEvent.KEYCODE_F10)

internal fun Modifier.brinkMenuKey(onMenu: () -> Unit): Modifier = onKeyEvent { input ->
    val event = input.nativeKeyEvent
    if (!brinkMenuKey(event.keyCode, event.isShiftPressed) || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
        false
    } else {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onMenu()
        true
    }
}

/**
 * Keyboard Menu, Shift+F10 and secondary pointer clicks for rows whose actions otherwise sit behind
 * a long press or an overflow button. Touch input is untouched, and the press is consumed so the row's own
 * click and long-press handlers don't also run.
 */
internal fun Modifier.brinkContextClick(enabled: Boolean = true, onContextClick: (() -> Unit)?): Modifier =
    if (!enabled || onContextClick == null) this else brinkMenuKey(onContextClick).pointerInput(onContextClick) {
        awaitEachGesture {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                onContextClick()
            }
        }
    }
