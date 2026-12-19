package club.cred.brink

import kotlin.math.abs

/** Scroll intent, not raw scroll position. This object publishes only mode changes. */
internal class BrinkBottomChromePolicy(private val collapseDistance: Float, private val expandDistance: Float) {
    init { require(collapseDistance.isFinite() && expandDistance.isFinite() && collapseDistance > 0 && expandDistance > 0) }
    var compact: Boolean = false
        private set
    private var debt = 0f

    fun consume(x: Float, y: Float, userInput: Boolean): Boolean? {
        if (!userInput || !x.isFinite() || !y.isFinite() || abs(y) <= abs(x) || abs(y) < .5f) return null
        if ((compact && y < 0) || (!compact && y > 0)) { debt = 0f; return null }
        if ((debt < 0 && y > 0) || (debt > 0 && y < 0)) debt = 0f
        debt += y
        val next = when {
            !compact && debt <= -collapseDistance -> true
            compact && debt >= expandDistance -> false
            else -> return null
        }
        compact = next; debt = 0f
        return next
    }
    fun expand() { compact = false; debt = 0f }
}

/** Distinguish user-origin inertial scrolling from unrelated SideEffect animations. */
internal class BrinkChromeGestureOrigin {
    private var sawVerticalUserInput = false
    private var userFling = false
    fun userScroll(x: Float, y: Float) {
        userFling = false // A fresh pointer gesture revokes the previous inertial lease.
        if (x.isFinite() && y.isFinite() && abs(y) > abs(x) && abs(y) >= .5f) sawVerticalUserInput = true
    }
    fun acceptsConsumed(x: Float, y: Float, userInput: Boolean, sideEffect: Boolean): Boolean {
        if (userInput) { userScroll(x, y); return true }
        return sideEffect && userFling
    }
    fun preFling(x: Float, y: Float) {
        userFling = sawVerticalUserInput && x.isFinite() && y.isFinite() && abs(y) > abs(x) && abs(y) >= .5f
        sawVerticalUserInput = false
    }
    fun reset() { sawVerticalUserInput = false; userFling = false }
}

internal fun brinkBottomChromeTravel(expandedHeight: Float, compactHeight: Float): Float =
    if (expandedHeight.isFinite() && compactHeight.isFinite()) (expandedHeight - compactHeight).coerceAtLeast(0f) else 0f

// Move the player aside before it descends. The toolbar contracts sooner to make room for it.
// Each position is a function of the same spring, so reversing a drag retraces the same path.
internal fun brinkChromeSideProgress(progress: Float): Float = progress * (2f - progress)

internal fun brinkChromeTabFraction(progress: Float, besidePlayer: Boolean = true): Float {
    // The freestanding bar can use the whole spring. With a player beside it, ease most
    // of the way in before the player descends, without a hard stop halfway through.
    val t = progress.coerceIn(0f, 1f)
    val remaining = 1f - t
    if (!besidePlayer) return remaining
    val cube = remaining * remaining * remaining
    return cube * cube * (1f + 6f * t)
}

internal fun brinkChromeTabCenter(expanded: Float, diameter: Float, fraction: Float): Float =
    diameter / 2f + (expanded - diameter / 2f) * fraction

internal fun brinkChromePlayerBottom(expanded: Float, collapsed: Float, progress: Float): Float =
    expanded - progress * progress * progress * brinkBottomChromeTravel(expanded, collapsed)

// Scaffold can release the inline player row a frame after the spring settles.
// Offset against the same measured inset used for padding, even on a quick reversal.
internal fun brinkCreateButtonDrop(progress: Float, inlinePlayer: Boolean, measuredChrome: Float,
    tabHeight: Float, playerHeight: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    val descent = t * t * t
    if (!inlinePlayer) return descent * tabHeight
    val reserved = (measuredChrome - tabHeight).coerceIn(0f, playerHeight)
    return reserved - (1f - descent) * playerHeight
}
