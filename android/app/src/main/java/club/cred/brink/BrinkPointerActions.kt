package club.cred.brink

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Mouse and trackpad secondary click (right-click, two-finger click) for rows whose actions otherwise sit behind
 * a long press or an overflow button. Touch input is untouched, and the press is consumed so the row's own
 * click and long-press handlers don't also run.
 */
internal fun Modifier.brinkContextClick(enabled: Boolean = true, onContextClick: (() -> Unit)?): Modifier =
    if (!enabled || onContextClick == null) this else pointerInput(onContextClick) {
        awaitEachGesture {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                onContextClick()
            }
        }
    }
