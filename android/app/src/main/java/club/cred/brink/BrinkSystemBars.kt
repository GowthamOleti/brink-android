package club.cred.brink

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
            controller.isAppearanceLightStatusBars = darkStatusIcons ?: darkIcons
            controller.isAppearanceLightNavigationBars = darkNavigationIcons ?: darkIcons
        }
        onDispose { }
    }
}
