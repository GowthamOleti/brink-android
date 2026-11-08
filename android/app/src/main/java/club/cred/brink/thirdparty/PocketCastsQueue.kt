/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/
 * Adapted from Automattic/pocket-casts-android, revision 154161cf16c31208406043d6fcf6c0188cb13bc8,
 * modules/features/player/src/main/java/au/com/shiftyjelly/pocketcasts/player/view/UpNextTouchCallback.kt.
 * Brink adaptation: Compose drag-handle events, density-independent bounded auto-scroll policy,
 * no swipe deletion, no draggable Now Playing/header rows. Modifications (c) 2026 Gowtham Oleti.
 */
package club.cred.brink.thirdparty

import kotlin.math.abs
import kotlin.math.sign

internal object PocketCastsQueueScroll {
    /** Upstream 5–15dp/frame ramp over 2.4s, retaining its minimum initial scroll speed. */
    fun amount(itemSize: Float, outside: Float, elapsedMs: Long, density: Float): Float {
        if (outside == 0f || itemSize <= 0 || density <= 0) return 0f
        val time = elapsedMs.coerceIn(1000, 2400) / 2400f
        val intended = outside.coerceIn(-itemSize, itemSize) / itemSize * 15f * density * time
        return abs(intended).coerceIn(5f * density, 15f * density) * sign(outside)
    }
}
