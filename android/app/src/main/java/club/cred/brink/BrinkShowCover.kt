package club.cred.brink

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner

/**
 * The page a show page was opened from, kept composed underneath it. Going back used to rebuild the whole Inbox
 * (~100 ms of main-thread work on a Pixel 7, six dropped frames) in the first frame of the transition. While
 * covered the page is frozen by its caller (it keeps the state it last showed), is not placed once the show page
 * has settled over it, so nothing under the show page is drawn, and it leaves accessibility, keyboard focus and
 * back handling. Its lifecycle is held at STARTED, so work tied to the Inbox being looked at (the visit that marks
 * releases as seen) stops as it did when the page was disposed.
 *
 * With [enabled] false (low-RAM phones, including 4 GB ones) [content] is composed as before.
 */
@Composable
internal fun BrinkCoveredPage(overlay: Transition<String?>, backPreview: BrinkPageBackPreview,
    enabled: Boolean, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    val covered = overlay.targetState != null || overlay.currentState != null
    val reveal = remember(overlay, backPreview) {
        androidx.compose.runtime.derivedStateOf { backPreview.progress(overlay.targetState) != 0f }
    }
    val parent = LocalLifecycleOwner.current.lifecycle
    val lifecycle = remember(parent) { BrinkCappedLifecycleOwner(parent, if (covered) Lifecycle.State.STARTED else Lifecycle.State.RESUMED) }
    DisposableEffect(lifecycle) {
        lifecycle.attach()
        onDispose { lifecycle.detach() }
    }
    SideEffect { lifecycle.max = if (covered) Lifecycle.State.STARTED else Lifecycle.State.RESUMED }
    // A covered page's back handlers (selection, search) sit in a disabled child dispatcher, so Back on the
    // show page closes the show page. The owner is provided only while covered: sheets and dialogs opened
    // from the page inherit its composition locals, and an explicit owner registered their back handlers
    // with the activity window, which never receives Back while the sheet's own window has focus.
    val back = rememberNavigationEventDispatcherOwner(!covered)
    val locals = if (covered) arrayOf(LocalLifecycleOwner provides lifecycle, LocalNavigationEventDispatcherOwner provides back)
        else arrayOf(LocalLifecycleOwner provides lifecycle)
    CompositionLocalProvider(*locals) {
        Box(Modifier.fillMaxSize()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    // The retained Home stays opaque underneath while the show moves.
                    if (overlay.currentState == null || overlay.targetState == null || reveal.value) placeable.place(0, 0)
                }
            }
            .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
            .focusProperties { onEnter = { if (covered) cancelFocusChange() } }.focusGroup()) { content() }
    }
}

/**
 * Show pages drawn over [BrinkCoveredPage] use the same travel and spring as other pages.
 * Each show page keeps its saved state (scroll, filter) for its next visit.
 */
@Composable
internal fun BrinkShowOverlay(overlay: Transition<String?>, backPreview: BrinkPageBackPreview,
    modifier: Modifier, content: @Composable (String) -> Unit) {
    val saved = rememberSaveableStateHolder()
    val recent = remember { ArrayDeque<String>() }
    val showRoute = overlay.targetState
    LaunchedEffect(showRoute) {
        val route = showRoute ?: return@LaunchedEffect
        recent.remove(route); recent.addLast(route)
        while (recent.size > 16) saved.removeState(recent.removeFirst())
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val distance = with(LocalDensity.current) { BrinkTransitionMotion.SlideDistance.roundToPx() }
    // Only the show page moves over the page beneath it, so it fades rather than fading through. Exits are shorter.
    val enterSlide = tween<IntOffset>(BrinkTransitionMotion.PageMillis, PAGE_BUILD_HOLD_MS, BrinkTransitionMotion.Emphasized)
    val enterFade = tween<Float>(BrinkTransitionMotion.TopLevelMillis, PAGE_BUILD_HOLD_MS, BrinkTransitionMotion.EmphasizedDecelerate)
    val exitSlide = tween<IntOffset>(BrinkTransitionMotion.TopLevelMillis, easing = BrinkTransitionMotion.EmphasizedAccelerate)
    val exitFade = tween<Float>(200, easing = BrinkTransitionMotion.EmphasizedAccelerate)
    overlay.AnimatedContent(modifier, transitionSpec = {
        val enterSign = BrinkNavDirection.Forward.physicalSign(rtl)
        val exitSign = backPreview.exitDirection(initialState) ?: enterSign
        val enter = if (targetState == null) EnterTransition.None
            else slideInHorizontally(enterSlide) { distance * enterSign } + fadeIn(enterFade)
        val exit = if (initialState == null) ExitTransition.None
            else slideOutHorizontally(exitSlide) { distance * exitSign } + fadeOut(exitFade)
        (enter togetherWith exit).using(SizeTransform(clip = true, sizeAnimationSpec = { _, _ -> snap() }))
    }) { route ->
        if (route != null) saved.SaveableStateProvider(route) { content(route) }
    }
}

/** Follows [parent] but never goes above [max]. */
private class BrinkCappedLifecycleOwner(private val parent: Lifecycle, max: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private val observer = LifecycleEventObserver { _, _ -> sync() }
    override val lifecycle: Lifecycle get() = registry
    var max: Lifecycle.State = max
        set(value) { if (field != value) { field = value; sync() } }

    fun attach() { parent.addObserver(observer) }

    fun detach() {
        parent.removeObserver(observer)
        if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.DESTROYED
    }

    private fun sync() {
        val target = minOf(parent.currentState, max)
        val current = registry.currentState
        if (current == target || current == Lifecycle.State.DESTROYED) return
        if (current == Lifecycle.State.INITIALIZED && target == Lifecycle.State.DESTROYED) return
        registry.currentState = target
    }
}
