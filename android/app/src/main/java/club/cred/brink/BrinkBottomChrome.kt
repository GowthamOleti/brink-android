@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import club.cred.brink.thirdparty.PocketMiniPlayer

@Stable
internal class BrinkBottomChromeState(density: Float) {
    private val policy = BrinkBottomChromePolicy(56 * density, 24 * density)
    private val origin = BrinkChromeGestureOrigin()
    internal var compact by mutableStateOf(false)
        private set
    private var allowed = true
    val nestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (allowed && source == NestedScrollSource.UserInput) origin.userScroll(available.x, available.y)
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (allowed) {
                val user = origin.acceptsConsumed(consumed.x, consumed.y, source == NestedScrollSource.UserInput, source == NestedScrollSource.SideEffect)
                policy.consume(consumed.x, consumed.y, user)?.let { compact = it }
            }
            return Offset.Zero
        }
        override suspend fun onPreFling(available: Velocity): Velocity {
            if (allowed) origin.preFling(available.x, available.y) else origin.reset()
            return Velocity.Zero
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            origin.reset()
            return Velocity.Zero
        }
    }
    fun expand() { policy.expand(); origin.reset(); compact = false }
    internal fun allowCollapse(value: Boolean) { allowed = value; if (!value) expand() }
}

/** No polling. Route/modal/accessibility changes reset the UI state; no player state is touched. */
@Composable
internal fun rememberBrinkBottomChromeState(resetKey: String, forceExpanded: Boolean = false): BrinkBottomChromeState {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var touchExploration by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { touchExploration = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    val density = LocalDensity.current.density
    val keyboardNavigation = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val state = remember(density) { BrinkBottomChromeState(density) }
    SideEffect { state.allowCollapse(!forceExpanded && !touchExploration && !keyboardNavigation) }
    LaunchedEffect(resetKey, forceExpanded, touchExploration, keyboardNavigation) { state.expand() }
    return state
}

/** Outer inset changes only at mode boundaries, never at animation-frame frequency. Source and
 * target capsules move/fade inside reserved space, anchored above the system navigation area. */
@Composable
internal fun BrinkBottomChrome(
    state: BrinkBottomChromeState,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    episode: Episode?,
    playing: Boolean,
    buffering: Boolean,
    queueCount: Int,
    artwork: @Composable (compact: Boolean) -> Unit,
    playerColors: ColorScheme?,
    playerZoomAnchor: BrinkPlayerZoomAnchor,
    skipForwardSeconds: Int = 30,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onSkipForward: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
    onMore: (() -> Unit)? = null,
    showNavigation: Boolean = true,
    dockedToPlayerStrip: Boolean = false,
) {
    val compact = showNavigation && state.compact
    val transition = updateTransition(compact, label = "Bottom chrome mode")
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val movement by transition.animateFloat(transitionSpec = { spatial }, label = "Chrome placement") { if (it) 1f else 0f }
    val fade by transition.animateFloat(transitionSpec = { effects }, label = "Chrome opacity") { if (it) 1f else 0f }
    val navigation = updateTransition(showNavigation, label = "Show page tabs")
    val tabsPlacement by navigation.animateFloat(transitionSpec = { spatial }, label = "Tabs placement") { if (it) 0f else 1f }
    val tabsOpacity by navigation.animateFloat(transitionSpec = { effects }, label = "Tabs opacity") { if (it) 1f else 0f }
    val reserveTabs = navigation.currentState || navigation.targetState || navigation.isRunning
    var tabsPixels by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val travel = with(density) { 12.dp.toPx() }
    var expandedPixels by remember(episode != null, dockedToPlayerStrip) { mutableIntStateOf(-1) }
    val expandedHeight = if (expandedPixels >= 0) with(density) { expandedPixels.toDp() }
        else if (episode != null) 168.dp else if (dockedToPlayerStrip) 56.dp else 88.dp
    // Expanded space is reserved immediately on expansion and retained until collapse settles.
    // Unlike animateContentSize, this does not invalidate every page's bottom padding per frame.
    // Stagger opacity within the same native transition: the outgoing player leads,
    // so two complete transport rows never sit at half opacity over one another.
    val reserveExpanded = !compact || transition.currentState != transition.targetState
    val compactHeight = if (episode != null) 80.dp else if (dockedToPlayerStrip) 56.dp else 64.dp
    val height = if (reserveExpanded) expandedHeight else compactHeight
    val expandedTravel = with(density) { brinkBottomChromeTravel(expandedHeight.toPx(), compactHeight.toPx()) }
    val select: (Int) -> Unit = { index -> state.expand(); onSelectTab(index) }
    Box(modifier.fillMaxWidth().height(height)) {
        if (!transition.currentState || !transition.targetState) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().wrapContentHeight(Alignment.Bottom, unbounded = true)
                .onSizeChanged { if (expandedPixels != it.height) expandedPixels = it.height }
                .graphicsLayer { alpha = (1f - fade / .7f).coerceIn(0f, 1f); translationY = movement * expandedTravel }
                .then(if (compact) Modifier.clearAndSetSemantics { }.blockChromeInput() else Modifier)) {
                episode?.let { current ->
                    MaterialTheme(colorScheme = playerColors ?: MaterialTheme.colorScheme) {
                        PocketMiniPlayer(title = current.title, subtitle = current.showTitle, playing = playing, buffering = buffering,
                            queueCount = queueCount, skipForwardSeconds = skipForwardSeconds, artwork = { artwork(false) },
                            modifier = Modifier.graphicsLayer { translationY = if (reserveTabs) tabsPlacement * tabsPixels else 0f },
                            zoomAnchor = playerZoomAnchor.modifier(),
                            enabled = !compact, onOpen = onOpen, onPlayPause = onPlayPause, onSkipForward = onSkipForward, onQueue = onQueue, onLongPress = onMore)
                    }
                }
                if (reserveTabs) Box(Modifier.fillMaxWidth().onSizeChanged { tabsPixels = it.height }
                    .graphicsLayer { translationY = tabsPlacement * tabsPixels; alpha = tabsOpacity.coerceIn(0f, 1f) }
                    .then(if (!showNavigation) Modifier.clearAndSetSemantics { }.blockChromeInput() else Modifier)) {
                    BrinkNavigationToolbar(selected = selectedTab, onSelect = select, enabled = showNavigation && !compact,
                        dockedToPlayerStrip = dockedToPlayerStrip)
                }
            }
        }
        if (transition.currentState || transition.targetState) {
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(
                start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                top = if (dockedToPlayerStrip) BrinkSpacing.space50 else BrinkSpacing.space100,
                bottom = if (dockedToPlayerStrip) BrinkSpacing.space150 else BrinkSpacing.space100)
                .graphicsLayer { alpha = ((fade - .3f) / .7f).coerceIn(0f, 1f); translationY = (1f - movement) * travel }
                .then(if (!compact) Modifier.clearAndSetSemantics { }.blockChromeInput() else Modifier),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
                BrinkCompactNavigationToolbar(selectedTab, onExpand = state::expand, onSelect = select, enabled = compact)
                episode?.let { current ->
                    MaterialTheme(colorScheme = playerColors ?: MaterialTheme.colorScheme) {
                        PocketMiniPlayer(title = current.title, subtitle = current.showTitle, playing = playing, buffering = buffering,
                            queueCount = queueCount, skipForwardSeconds = skipForwardSeconds, artwork = { artwork(true) },
                            zoomAnchor = playerZoomAnchor.modifier(isCompact = true),
                            compact = true, inset = false, enabled = compact, modifier = Modifier.weight(1f),
                            onOpen = onOpen, onPlayPause = onPlayPause, onSkipForward = onSkipForward, onQueue = onQueue, onLongPress = onMore)
                    }
                }
            }
        }
    }
}

/** A fading source tree is draw-only. Its artwork has its own click modifier, so disabling
 * just the parent toolbar is insufficient while both transition layouts coexist. */
private fun Modifier.blockChromeInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}
