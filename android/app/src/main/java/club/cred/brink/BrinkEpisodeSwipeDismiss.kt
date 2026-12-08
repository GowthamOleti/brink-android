package club.cred.brink

import kotlin.math.abs

/** Screen dismissal is a clearly vertical downward pull, not a diagonal action or a scroll. */
internal object BrinkEpisodeSwipeDismiss {
    fun conflicts(dx: Float, dy: Float, slop: Float): Boolean =
        dy < -slop || (abs(dx) > slop && abs(dx) > abs(dy))

    fun reached(dx: Float, dy: Float, threshold: Float): Boolean =
        dy >= threshold && dy > 1.5f * abs(dx)
}
