package club.cred.brink

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Edge-to-edge windows paint the destination colour beneath transparent system bars. [suspended] hands
 * the bars to an in-window overlay (the player); the page's bars come back when it clears.
 */
@Composable
internal fun BrinkSystemBars(background: Color, darkStatusIcons: Boolean? = null, darkNavigationIcons: Boolean? = null,
    suspended: Boolean = false) {
    val view = LocalView.current
    DisposableEffect(view, background, darkStatusIcons, darkNavigationIcons, suspended) {
        if (!suspended) brinkActivityWindow(view)?.let { window ->
            val controller = WindowCompat.getInsetsController(window, view)
            val darkIcons = background.luminance() > .179f
            val darkNavigation = darkNavigationIcons ?: darkIcons
            controller.isAppearanceLightStatusBars = darkStatusIcons ?: darkIcons
            controller.isAppearanceLightNavigationBars = darkNavigation
            brinkLegacyNavigationScrim(window, background, darkNavigation)
        }
        onDispose { }
    }
}

/** The activity window behind [view]. */
internal fun brinkActivityWindow(view: View): Window? {
    var context = view.context
    while (context is ContextWrapper && context !is Activity) context = context.baseContext
    return (context as? Activity)?.window
}

/** The window [view] draws in: its dialog's when it has one, otherwise the activity's. */
internal fun brinkHostWindow(view: View): Window? =
    (view.parent as? DialogWindowProvider)?.window ?: (view as? DialogWindowProvider)?.window ?: brinkActivityWindow(view)

/**
 * Android 8–9 always draw a scrim band behind 3-button navigation, and edge-to-edge picks it once
 * (light, since those releases have no system dark theme). Dark pages switch the icons to white,
 * which made them invisible on that band. Before 10, paint the band in the icons' contrasting tone.
 */
internal fun brinkLegacyNavigationScrim(window: Window, background: Color, darkIcons: Boolean) {
    if (Build.VERSION.SDK_INT >= 29) return
    @Suppress("DEPRECATION")
    window.navigationBarColor = brinkLegacyNavigationScrimColor(background, darkIcons).toArgb()
}

internal fun brinkLegacyNavigationScrimColor(background: Color, darkIcons: Boolean): Color {
    val pageIsLight = background.luminance() > .179f
    val base = when {
        darkIcons == pageIsLight -> background
        darkIcons -> monochromeColors(dark = false).surface
        else -> monochromeColors(dark = true).surface
    }
    return base.copy(alpha = .9f)
}
