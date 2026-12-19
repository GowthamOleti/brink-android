package club.cred.brink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Lets a host place app chrome outside the window. The Android XR build provides one in Full Space: the
 * navigation rail and the mini-player move into orbiters beside the spatial panel, as Material's XR
 * guidance asks. Phones, tablets, TV and cars never provide it, so their chrome stays inline.
 */
internal class BrinkSpatialChrome(
    /** Draws the primary destinations (and any space toggle) outside the panel. */
    val navigation: @Composable (selected: Int, onSelect: (Int) -> Unit) -> Unit,
    /** Hosts the mini-player outside the panel. */
    val player: @Composable (content: @Composable () -> Unit) -> Unit,
    /** Lift transient feedback above panel content only while a message is present. */
    val feedback: @Composable (content: @Composable () -> Unit) -> Unit = { it() },
)

internal val LocalBrinkSpatialChrome = staticCompositionLocalOf<BrinkSpatialChrome?> { null }
