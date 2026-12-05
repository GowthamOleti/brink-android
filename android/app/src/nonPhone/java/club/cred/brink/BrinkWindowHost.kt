package club.cred.brink

import androidx.compose.runtime.Composable

/** This build draws the app straight into its window (the Android XR build hosts it in a spatial panel). */
internal val brinkWindowHost: @Composable (content: @Composable () -> Unit) -> Unit = { content -> content() }
