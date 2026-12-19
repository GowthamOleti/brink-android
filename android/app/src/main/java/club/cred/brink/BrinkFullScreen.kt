@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.animation.*
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * Full-window detail destination with a single bounded content viewport.
 *
 * [inWindow] draws it over the app in the activity's own window instead of a dialog window. Opening a
 * dialog created a window, surface, Compose view and ripple host on every open and destroyed them on
 * close; the player measured about 40% fewer janky frames per open/close drawn in-window (Pixel 7). The
 * caller must then cover the screen, pause its own system-bar effect, and hide the page underneath from
 * accessibility and keyboard focus while this is shown. [paneTitle] is announced when it appears.
 *
 * [detailPane] lets an expanded window or an unfolded book show the page beside the list it came from
 * ([BrinkAdaptivePolicy.detailPane]); the uncovered part is a scrim that closes the page.
 */
@Composable
internal fun BrinkFullScreen(onDismiss: () -> Unit, spanFold: Boolean = false,
    zoomFrom: (() -> Rect?)? = null,
    pull: BrinkPlayerPull? = null,
    statusBarColor: Color? = null,
    showTopFade: Boolean = true,
    inWindow: Boolean = false,
    paneTitle: String? = null,
    detailPane: Boolean = false,
    content: @Composable (dismiss: () -> Unit) -> Unit) {
    val visibility = remember { MutableTransitionState(pull?.active == true).apply { targetState = true } }
    var closing by remember { mutableStateOf(false) }
    val profile = rememberBrinkDeviceProfile()
    val decorative = profile.decorativeEffects
    val simple = profile.simpleNavigation
    val openingBounds = remember { pull?.takeIf { it.active }?.start ?: zoomFrom?.takeIf { decorative }?.invoke() }
    var zoomBounds by remember { mutableStateOf(openingBounds) }
    val backPreview = remember { Animatable(0f) }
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
    val enterSlide = if (decorative) motion.defaultSpatialSpec<IntOffset>() else snap()
    val enterFade = if (decorative) motion.defaultEffectsSpec<Float>() else snap()
    val exitSlide = if (decorative) motion.fastSpatialSpec<IntOffset>() else snap()
    val exitFade = if (decorative) motion.fastEffectsSpec<Float>() else snap()
    val forwardSign = BrinkNavDirection.Forward.physicalSign(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val bars: @Composable () -> Unit = {
        val view = LocalView.current
        val background = MaterialTheme.colorScheme.background
        DisposableEffect(view, background, statusBarColor) {
            val dialog = (view.parent as? DialogWindowProvider)?.window ?: (view as? DialogWindowProvider)?.window
            dialog?.let {
                // Compose owns the page transition. Platform dimming would obscure its source.
                it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                it.setDimAmount(0f)
                it.setWindowAnimations(0)
            }
            (dialog ?: if (inWindow) brinkHostWindow(view) else null)?.let {
                val controller = WindowCompat.getInsetsController(it, view)
                val darkIcons = background.luminance() > .179f
                controller.isAppearanceLightStatusBars = statusBarColor?.let { BrinkArtworkTones.ink(it) == Color.Black } ?: darkIcons
                controller.isAppearanceLightNavigationBars = darkIcons
                brinkLegacyNavigationScrim(it, background, darkIcons)
            }
            // In-window, the caller's BrinkSystemBars reapplies the page's bars once this is gone.
            onDispose { }
        }
    }
    val playerLiftPx = with(LocalDensity.current) { 24.dp.roundToPx() }
    val pageOffset = with(LocalDensity.current) { BrinkTransitionMotion.SlideDistance.roundToPx() } * forwardSign
    val body: @Composable () -> Unit = { BoxWithConstraints(Modifier.fillMaxSize()) {
        val background = MaterialTheme.colorScheme.background
        val fold = brinkWindowFold()
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val pane = if (detailPane && !spanFold)
            BrinkAdaptivePolicy.detailPane(maxWidth.value, maxHeight.value, fold, rtl) else null
        if (pane != null) AnimatedVisibility(visibleState = visibility, modifier = Modifier.fillMaxSize(),
            enter = EnterTransition.None, exit = ExitTransition.None) {
            val scrimLabel = androidx.compose.ui.res.stringResource(R.string.brink_ui_back_76900f)
            Box(Modifier.fillMaxSize().animateEnterExit(enter = fadeIn(enterFade), exit = fadeOut(exitFade))
                .background(Color.Black.copy(alpha = .32f))
                .pointerInput(Unit) { detectTapGestures { dismiss() } }
                .semantics { contentDescription = scrimLabel; onClick(scrimLabel) { dismiss(); true } })
            val insets = pane.paddingValues()
            val floating = fold == null
            val shape = if (floating) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp) else RectangleShape
            // The page measures its own width, so it lays out as it does on a phone-sized window. The fold
            // local is cleared because the pane already sits wholly inside one panel.
            CompositionLocalProvider(LocalBrinkFoldingFeature provides null) {
                Surface(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                    .animateEnterExit(enter = slideInHorizontally(enterSlide) { pageOffset } + fadeIn(enterFade),
                        exit = slideOutHorizontally(exitSlide) { pageOffset } + fadeOut(exitFade)),
                    shape = shape, color = background, shadowElevation = if (floating) 6.dp else 0.dp) {
                    val top = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
                    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    CompositionLocalProvider(LocalBrinkPageTopInset provides top, LocalBrinkPageBottomInset provides bottom) {
                        val topFade = if (showTopFade) Modifier.brinkPageTopFade(top) { statusBarColor ?: background } else Modifier
                        Box(Modifier.fillMaxSize().then(topFade)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()) {
                            content(dismiss)
                        }
                    }
                }
            }
        } else AnimatedVisibility(visibleState = visibility, modifier = Modifier.fillMaxSize(),
            enter = when {
                simple -> slideInHorizontally(androidx.compose.animation.core.tween(220)) { it * forwardSign }
                openingBounds != null -> EnterTransition.None
                zoomFrom != null -> slideInVertically(enterSlide) { playerLiftPx } + fadeIn(enterFade)
                else -> fadeIn(enterFade) + if (decorative) scaleIn(motion.fastSpatialSpec(), .965f) else EnterTransition.None
            },
            exit = when {
                simple -> slideOutHorizontally(androidx.compose.animation.core.tween(190)) { it * forwardSign }
                openingBounds != null -> ExitTransition.None
                zoomFrom != null -> slideOutVertically(exitSlide) { playerLiftPx } + fadeOut(exitFade)
                else -> fadeOut(exitFade) + if (decorative) scaleOut(motion.fastSpatialSpec(), .98f) else ExitTransition.None
            }) {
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
            if (openingBounds == null && pull == null) page(Modifier.fillMaxSize())
            else {
                val progress by transition.animateFloat(
                    transitionSpec = { if (decorative && openingBounds != null) motion.slowSpatialSpec() else snap() },
                    label = "Player zoom"
                ) { if (it == EnterExitState.Visible) 1f else 0f }
                var origin by remember { mutableStateOf(Offset.Unspecified) }
                val viewport = Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }
                Box(pull?.overlay(viewport, { origin }, background) ?: viewport) {
                    val layer = when {
                        pull?.active == true -> {
                            // The full player owns the pointer stream throughout a downward drag.
                            if (pull.collapsing) Modifier else Modifier.blockChromeInput()
                        }
                        openingBounds == null -> Modifier
                        else -> Modifier.brinkPlayerZoom({ zoomBounds }, { origin }, {
                            progress * (1f - .32f * backPreview.value)
                        }, poster = detailPane)
                    }
                    page(Modifier.fillMaxSize().then(layer))
                }
            }
        }
    } }
    if (inWindow) {
        val scope = rememberCoroutineScope()
        val backSettle = motion.fastSpatialSpec<Float>()
        PredictiveBackHandler { events ->
            // A SurfaceView or a missing anchor uses the regular page transition on commit.
            val preview = openingBounds != null && !closing &&
                (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
            try {
                events.collect { event ->
                    if (preview) backPreview.snapTo(event.progress.coerceIn(0f, 1f))
                }
                if (pull?.active == true) pull.reset() else dismiss()
            } finally {
                if (preview && !closing) scope.launch { backPreview.animateTo(0f, backSettle) }
            }
        }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        // Accessibility services re-read the whole tree as the zoom moves it; expose the player once it
        // has settled. The caller clears the page underneath, so the pane is all that remains.
        val settled = visibility.isIdle && visibility.currentState && pull?.active != true
        Box(Modifier.fillMaxSize()
            .then(if (settled) Modifier.semantics { paneTitle?.let { this.paneTitle = it } } else Modifier.clearAndSetSemantics { })
            .focusRequester(focus).focusTarget()) {
            bars(); body()
        }
    } else Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        bars(); body()
    }
}
