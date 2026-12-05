package club.cred.brink

import androidx.compose.runtime.Composable
import club.cred.brink.xr.BrinkXrWindow

/** The Android XR build hosts the app in a spatial panel in Full Space and a normal window in Home Space. */
internal val brinkWindowHost: @Composable (content: @Composable () -> Unit) -> Unit = { content -> BrinkXrWindow(content) }
