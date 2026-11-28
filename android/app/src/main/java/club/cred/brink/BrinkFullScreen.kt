@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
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
    zoomFrom: (() -> Rect?)? = null,
    statusBarColor: Color? = null,
    showTopFade: Boolean = true,
    content: @Composable (dismiss: () -> Unit) -> Unit) {
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    var closing by remember { mutableStateOf(false) }
    val openingBounds = remember { zoomFrom?.invoke() }
    var zoomBounds by remember { mutableStateOf(openingBounds) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    val dismiss: () -> Unit = {
        if (!closing) {
            if (openingBounds != null) zoomBounds = zoomFrom?.invoke()
            closing = true
            visibility.targetState = false
        }
    }
    LaunchedEffect(closing, visibility.isIdle, visibility.currentState) {
        if (closing && visibility.isIdle && !visibility.currentState) latestDismiss()
    }
    val motion = MaterialTheme.motionScheme
    val spatial = motion.defaultSpatialSpec<IntOffset>()
    val forwardSign = BrinkNavDirection.Forward.physicalSign(LocalLayoutDirection.current == LayoutDirection.Rtl)
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val background = MaterialTheme.colorScheme.background
        DisposableEffect(view, background, statusBarColor) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: (view as? DialogWindowProvider)?.window
            window?.let {
                // Compose owns the page transition. Platform dimming would obscure its source.
                it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                it.setDimAmount(0f)
                it.setWindowAnimations(0)
                val controller = WindowCompat.getInsetsController(it, view)
                val darkIcons = background.luminance() > .179f
                controller.isAppearanceLightStatusBars = statusBarColor?.let { BrinkArtworkTones.ink(it) == Color.Black } ?: darkIcons
                controller.isAppearanceLightNavigationBars = darkIcons
                brinkLegacyNavigationScrim(it, background, darkIcons)
            }
            onDispose { }
        }
        AnimatedVisibility(visibleState = visibility, modifier = Modifier.fillMaxSize(),
            enter = if (openingBounds != null) EnterTransition.None else slideInHorizontally(animationSpec = spatial) { it * forwardSign },
            exit = if (openingBounds != null) ExitTransition.None else slideOutHorizontally(animationSpec = spatial) { it * forwardSign }) {
            val page: @Composable (Modifier) -> Unit = { modifier ->
                Surface(modifier, color = background) {
                    if (spanFold) content(dismiss)
                    else BrinkSafeFoldPane { pane ->
                        // Same top as safeDrawing, without subscribing the page to the keyboard animation.
                        val top = (WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
                            .calculateTopPadding() - pane.top.dp).coerceAtLeast(0.dp)
                        val bottom = (WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() - pane.bottom.dp).coerceAtLeast(0.dp)
                        CompositionLocalProvider(LocalBrinkPageTopInset provides top, LocalBrinkPageBottomInset provides bottom) {
                            val topFade = if (showTopFade) Modifier.brinkPageTopFade(top) { statusBarColor ?: background } else Modifier
                            Box(Modifier.fillMaxSize().then(topFade)
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()) {
                                content(dismiss)
                            }
                        }
                    }
                }
            }
            if (openingBounds == null) page(Modifier.fillMaxSize())
            else {
                val progress by transition.animateFloat(
                    transitionSpec = { motion.defaultSpatialSpec() }, label = "Player zoom"
                ) { if (it == EnterExitState.Visible) 1f else 0f }
                var origin by remember { mutableStateOf(Offset.Unspecified) }
                Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }) {
                    page(Modifier.fillMaxSize().brinkPlayerZoom({ zoomBounds }, { origin }, { progress }))
                }
            }
        }
    }
}
