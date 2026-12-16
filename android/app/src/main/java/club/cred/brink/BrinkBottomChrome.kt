@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.FiniteAnimationSpec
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
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import club.cred.brink.thirdparty.PocketMiniPlayer

internal val BrinkChromeHeight = 64.dp
internal val BrinkChromeInset = BrinkSpacing.space200

// One interruptible spring drives the controls together, including a reversal mid-scroll.
@Composable
internal fun brinkChromeMotion(): FiniteAnimationSpec<Float> =
    if (rememberBrinkDeviceProfile().reduceMotion) snap() else spring(dampingRatio = .92f, stiffness = 165f)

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
    val assistiveNavigation = LocalBrinkAssistiveNavigation.current
    val density = LocalDensity.current.density
    val keyboardNavigation = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val state = remember(density) { BrinkBottomChromeState(density) }
    SideEffect { state.allowCollapse(!forceExpanded && !assistiveNavigation && !keyboardNavigation) }
    LaunchedEffect(resetKey, forceExpanded, assistiveNavigation, keyboardNavigation) { state.expand() }
    return state
}

private val TabRowHeight = BrinkChromeHeight + BrinkSpacing.space100 * 2
private val PlayerRowHeight = BrinkChromeHeight + BrinkSpacing.space50 * 2

/** Read the same spring in placement for both the bottom controls and the floating add button. */
@Stable
internal class BrinkChromePlacement(
    private val transition: Transition<Boolean>,
    private val movement: State<Float>,
    private val inlinePlayer: Boolean,
) {
    val compact get() = transition.targetState
    val reserveExpanded get() = !compact || transition.currentState != transition.targetState || transition.isRunning
    fun progress() = movement.value.coerceIn(0f, 1f)

    fun createButtonDrop() = brinkCreateButtonDrop(
        progress(), inlinePlayer, reserveExpanded, TabRowHeight.value, PlayerRowHeight.value,
    ).dp
}

internal val LocalBrinkCreateButtonDrop = compositionLocalOf<() -> Dp> { { BrinkSpacing.space0 } }

@Composable
internal fun rememberBrinkChromePlacement(compact: Boolean, inlinePlayer: Boolean): BrinkChromePlacement {
    val transition = updateTransition(compact, label = "Bottom chrome mode")
    val spatial = brinkChromeMotion()
    val movement = transition.animateFloat(transitionSpec = { spatial }, label = "Chrome placement") { if (it) 1f else 0f }
    return remember(transition, movement, inlinePlayer) { BrinkChromePlacement(transition, movement, inlinePlayer) }
}

/** Outer inset changes only at mode boundaries, never at animation-frame frequency. Source and
 * target capsules move/fade inside reserved space, anchored above the system navigation area. */
@Composable
internal fun BrinkBottomChrome(
    state: BrinkBottomChromeState,
    placement: BrinkChromePlacement,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    episode: Episode?,
    playing: Boolean,
    buffering: Boolean,
    queueCount: Int,
    artwork: @Composable () -> Unit,
    playerColors: ColorScheme?,
    playerZoomAnchor: BrinkPlayerZoomAnchor,
    modifier: Modifier = Modifier,
    skipForwardSeconds: Int = 30,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onSkipForward: () -> Unit,
    onQueue: () -> Unit,
    onMore: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    showNavigation: Boolean = true,
    dockedToPlayerStrip: Boolean = false,
) {
    val compact = placement.compact
    val spatial = brinkChromeMotion()
    val navigation = updateTransition(showNavigation, label = "Show page tabs")
    val tabsPlacement by navigation.animateFloat(transitionSpec = { spatial }, label = "Tabs placement") { if (it) 0f else 1f }
    val reserveTabs = navigation.currentState || navigation.targetState || navigation.isRunning
    val reserveExpanded = placement.reserveExpanded
    val tabHeight = TabRowHeight
    val playerHeight = PlayerRowHeight
    val height = (if (reserveTabs) tabHeight else BrinkSpacing.space0) +
        (if (episode != null && reserveExpanded) playerHeight else BrinkSpacing.space0)
    val select: (Int) -> Unit = { index -> state.expand(); onSelectTab(index) }
    val progress = placement::progress
    val sideProgress = { brinkChromeSideProgress(progress()) }

    // Both layouts stay anchored to the bottom. Changing the reserved scroll inset at rest must
    // never move a control, including on the first frame of a reversed transition.
    Box(modifier.fillMaxWidth().height(height).padding(horizontal = BrinkChromeInset)) {
        if (reserveTabs) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(tabHeight)
            .graphicsLayer {
                translationY = tabsPlacement * size.height
                alpha = (1f - tabsPlacement).coerceIn(0f, 1f)
            }
            .then(if (!showNavigation) Modifier.clearAndSetSemantics { }.blockChromeInput() else Modifier)) {
            BrinkNavigationToolbar(selected = selectedTab, onSelect = select, onExpand = state::expand,
                compact = compact, dockedToPlayerStrip = dockedToPlayerStrip,
                fraction = { brinkChromeTabFraction(progress(), besidePlayer = episode != null) })
        }
        episode?.let { current ->
            MaterialTheme(colorScheme = playerColors ?: MaterialTheme.colorScheme) {
                // One artwork request, tap target and transport group throughout the spring. Keep
                // the end edge pinned while making space for the navigation circle at the start.
                PocketMiniPlayer(title = current.title, subtitle = current.showTitle, playing = playing, buffering = buffering,
                    queueCount = queueCount, skipForwardSeconds = skipForwardSeconds, artwork = artwork,
                    compact = !reserveExpanded, collapse = sideProgress, inset = false,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .layout { measurable, constraints ->
                            val space = (BrinkChromeHeight + BrinkSpacing.space100).roundToPx()
                            val start = (space * sideProgress()).roundToInt().coerceAtMost(constraints.maxWidth)
                            val width = constraints.maxWidth - start
                            val child = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                val tabs = if (reserveTabs) (1f - tabsPlacement.coerceIn(0f, 1f)) * tabHeight.roundToPx() else 0f
                                val expandedBottom = tabs + BrinkSpacing.space50.roundToPx()
                                val collapsedBottom = BrinkSpacing.space100.roundToPx().toFloat()
                                val bottom = brinkChromePlayerBottom(expandedBottom, collapsedBottom, progress())
                                child.placeRelative(start, constraints.maxHeight - child.height - bottom.roundToInt())
                            }
                        },
                    zoomAnchor = with(playerZoomAnchor) { Modifier.zoomAnchor(isCompact = compact) }.queueDropTarget(),
                    onOpen = onOpen, onPlayPause = onPlayPause, onSkipForward = onSkipForward, onQueue = onQueue,
                    onLongPress = onMore, onClose = onClose)
            }
        }
    }
}

/** Keep outgoing controls from intercepting taps during a transition. */
internal fun Modifier.blockChromeInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}
