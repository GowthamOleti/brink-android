package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt

/** Pure rules for a list section that keeps its loading height after its answer comes back smaller. */
internal object BrinkHeldSectionPolicy {
    /**
     * The section's height: its [naturalPx] plus the part of the space it no longer needs (up to [tallestPx], the
     * tallest it was while loading) that is still held. [hold] runs from 1 (all held) to 0 (given up); a spring that
     * overshoots never makes the section shorter than its content or taller than it was.
     */
    fun height(naturalPx: Int, tallestPx: Int, hold: Float, released: Boolean): Int {
        if (released) return naturalPx
        val extra = (tallestPx - naturalPx).coerceAtLeast(0)
        return naturalPx + (extra * hold.coerceIn(0f, 1f)).roundToInt()
    }

    /**
     * Whether the held space may go now, and how. While the answer is pending nothing goes. Once it is in, space
     * that is not on screen (the section was scrolled away or never placed) goes at once, which moves nothing the
     * listener can see. Space on screen stays until the listener scrolls, then shrinks with the motion scheme. An
     * [empty] section (no shows came back) waits until it is off screen: its lazy item goes when the space does, and
     * the filter chips above it with it, which no animation of the space could smooth.
     */
    fun release(pending: Boolean, onScreen: Boolean, scrolling: Boolean, empty: Boolean): Release = when {
        pending -> Release.Keep
        !onScreen -> Release.Now
        scrolling && !empty -> Release.Animate
        else -> Release.Keep
    }

    enum class Release { Keep, Now, Animate }
}

/**
 * The space a list section held while its answer loaded. Create one per query and filter (a new search starts
 * again), mark it [seenPending] while loading, and lay the section out with [BrinkHeldSection].
 */
@Stable
internal class BrinkHeldSectionState {
    /** The section's tallest natural height while it was pending, in px. Read and written in layout only. */
    internal var tallestPx = 0
    /** Set once the answer was on its way; a section that never waited holds nothing. */
    var seenPending = false
        private set
    /** Whether the answer is still on its way. Set by the screen on every composition. */
    var pending = false
        set(value) { field = value; if (value) seenPending = true }
    internal var onScreen = false
    private val hold = Animatable(1f)
    var released by mutableStateOf(false)
        private set

    /** True while the section still keeps space for content that is no longer there. */
    val holding: Boolean get() = seenPending && !released

    /** The section's content height at its last layout, in px. */
    private var naturalPx = 0

    internal fun heightPx(naturalPx: Int): Int {
        this.naturalPx = naturalPx
        if (pending) tallestPx = maxOf(tallestPx, naturalPx)
        return BrinkHeldSectionPolicy.height(naturalPx, tallestPx, hold.value, released || !seenPending)
    }

    /** Call when the listener starts scrolling, or when [pending] or the section's place may have changed. */
    suspend fun update(scrolling: Boolean, spec: AnimationSpec<Float>) {
        if (released || !seenPending) return
        when (BrinkHeldSectionPolicy.release(pending, onScreen, scrolling, empty = naturalPx == 0)) {
            BrinkHeldSectionPolicy.Release.Keep -> Unit
            BrinkHeldSectionPolicy.Release.Now -> released = true
            BrinkHeldSectionPolicy.Release.Animate -> {
                hold.animateTo(0f, spec)
                released = true
            }
        }
    }

    internal fun leftScreen() {
        onScreen = false
        if (!pending && seenPending) released = true
    }
}

/**
 * A section laid out at least as tall as [state] holds, content at the top and the held space below it. The held
 * height is read only in layout, so the collapse re-measures this item alone.
 */
@Composable
internal fun BrinkHeldSection(state: BrinkHeldSectionState, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    // A lazy list disposes an item once it leaves the viewport, so being composed stands in for being on screen.
    DisposableEffect(state) {
        state.onScreen = true
        onDispose { state.leftScreen() }
    }
    Column(modifier.fillMaxWidth().layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0))
        val height = state.heightPx(placeable.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, height) { placeable.place(0, 0) }
    }, content = content)
}
