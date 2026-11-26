package club.cred.brink

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/** Edge-to-edge windows paint the destination colour beneath transparent system bars. */
@Composable
internal fun BrinkSystemBars(background: Color, darkStatusIcons: Boolean? = null, darkNavigationIcons: Boolean? = null) {
    val view = LocalView.current
    DisposableEffect(view, background, darkStatusIcons, darkNavigationIcons) {
        var context = view.context
        while (context is ContextWrapper && context !is Activity) context = context.baseContext
        (context as? Activity)?.window?.let { window ->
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
        darkIcons -> Color.White
        else -> Color(0xFF101010)
    }
    return base.copy(alpha = .9f)
}
