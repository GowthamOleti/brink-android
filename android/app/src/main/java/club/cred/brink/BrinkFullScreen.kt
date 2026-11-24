@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp

/** Full-window detail destination with a single bounded content viewport. */
@Composable
internal fun BrinkFullScreen(onDismiss: () -> Unit, spanFold: Boolean = false,
    content: @Composable (dismiss: () -> Unit) -> Unit) {
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    var closing by remember { mutableStateOf(false) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    val dismiss: () -> Unit = { closing = true; visibility.targetState = false }
    LaunchedEffect(closing, visibility.isIdle, visibility.currentState) {
        if (closing && visibility.isIdle && !visibility.currentState) latestDismiss()
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val forwardSign = BrinkNavDirection.Forward.physicalSign(LocalLayoutDirection.current == LayoutDirection.Rtl)
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val background = MaterialTheme.colorScheme.background
        DisposableEffect(view, background) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: (view as? DialogWindowProvider)?.window
            window?.let {
                // This is a page transition, not a dimmed modal. Compose owns the slide;
                // a second platform dim/fade otherwise survives until the spring settles.
                it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                it.setDimAmount(0f)
                it.setWindowAnimations(0)
                val controller = WindowCompat.getInsetsController(it, view)
                val darkIcons = background.luminance() > .179f
                controller.isAppearanceLightStatusBars = darkIcons
                controller.isAppearanceLightNavigationBars = darkIcons
            }
            onDispose { }
        }
        AnimatedVisibility(visibleState = visibility, modifier = Modifier.fillMaxSize(),
            enter = slideInHorizontally(animationSpec = spatial) { it * forwardSign },
            exit = slideOutHorizontally(animationSpec = spatial) { it * forwardSign }) {
            Surface(Modifier.fillMaxSize(), color = background) {
                if (spanFold) content(dismiss)
                else BrinkSafeFoldPane { pane ->
                    val top = (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() - pane.top.dp).coerceAtLeast(0.dp)
                    val bottom = (WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() - pane.bottom.dp).coerceAtLeast(0.dp)
                    CompositionLocalProvider(LocalBrinkPageTopInset provides top, LocalBrinkPageBottomInset provides bottom) {
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()) { content(dismiss) }
                    }
                }
            }
        }
    }
}
