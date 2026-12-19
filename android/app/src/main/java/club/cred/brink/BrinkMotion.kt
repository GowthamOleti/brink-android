@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package club.cred.brink

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.animateDp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign

/** A Back preview belongs to the visible page that received the gesture. */
@Stable
internal class BrinkPageBackPreview {
    private val travel = Animatable(0f)
    private var owner by mutableStateOf<String?>(null)
    private var committed by mutableStateOf(false)

    suspend fun track(route: String, signedProgress: Float) {
        owner = route
        committed = false
        travel.snapTo(signedProgress.coerceIn(-1f, 1f))
    }

    fun commit(route: String) {
        if (owner == route) committed = true
    }

    suspend fun cancel(route: String, spec: FiniteAnimationSpec<Float>) {
        if (owner == route && !committed) travel.animateTo(0f, spec)
    }

    fun retire(route: String) {
        if (owner == route && committed) owner = null
    }

    fun progress(route: String?): Float = if (route != null && owner == route) travel.value else 0f

    fun exitDirection(route: String?): Int? =
        if (committed) progress(route).sign.toInt().takeIf { it != 0 } else null
}

internal fun Modifier.brinkBackPreview(preview: BrinkPageBackPreview, route: String): Modifier = graphicsLayer {
    val displacement = preview.progress(route)
    val progress = abs(displacement)
    val scale = 1f - .1f * progress
    scaleX = scale
    scaleY = scale
    translationX = size.width * .05f * displacement
    shape = if (progress > 0f) RoundedCornerShape(28.dp * progress) else androidx.compose.ui.graphics.RectangleShape
    clip = progress > 0f
}

/** M3 forward/backward and top-level transitions; system animation scale is honoured by Compose. */
@Composable
internal fun BrinkPageTransition(route: String, backPreview: BrinkPageBackPreview, modifier: Modifier = Modifier,
    content: @Composable (String) -> Unit) {
    val savedPages = rememberSaveableStateHolder()
    val navigation = rememberSaveable(saver = listSaver<BrinkNavDirectionPolicy, String>(
        save = { it.snapshot() }, restore = { BrinkNavDirectionPolicy.restore(it) })) { BrinkNavDirectionPolicy(route) }
    // Capture direction with the destination. Interrupted transitions must not reinterpret an
    // outgoing page using a later navigation event or the current depth alone.
    val destination = remember(route) { BrinkNavDestination(route, navigation.navigate(route)) }
    val recentPages = remember { ArrayDeque<String>() }
    LaunchedEffect(route) {
        recentPages.remove(route); recentPages.addLast(route)
        while (recentPages.size > 16) savedPages.removeState(recentPages.removeFirst())
    }
    // Every destination keeps its filters and scroll, Search/Discover included: leaving Discover for a show and
    // coming back used to rebuild it at the top with skeleton charts.
    val savedContent: @Composable (String) -> Unit = { page -> savedPages.SaveableStateProvider(page) { content(page) } }
    if (rememberBrinkDeviceProfile().constrained) BrinkAnimatedPage(destination, backPreview, modifier, null, savedContent)
    else SharedTransitionLayout(modifier) { BrinkAnimatedPage(destination, backPreview, Modifier.fillMaxSize(), this, savedContent) }
}

@Composable
private fun BrinkAnimatedPage(destination: BrinkNavDestination, backPreview: BrinkPageBackPreview, modifier: Modifier, sharedScope: SharedTransitionScope?,
    content: @Composable (String) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pageOffset = with(LocalDensity.current) { BrinkTransitionMotion.SlideDistance.roundToPx() }
    val motion = brinkPageMotion()
    val simple = rememberBrinkDeviceProfile().simpleNavigation
    val transition = updateTransition(destination, label = "Page navigation")
    transition.AnimatedContent(modifier = modifier, contentKey = { it.route },
        transitionSpec = {
            val direction = targetState.direction.physicalSign(rtl)
            val tabSwitch = initialState.route.startsWith("tab:") && targetState.route.startsWith("tab:")
            val enterOffset = if (tabSwitch) 0 else pageOffset * direction
            val exitOffset = backPreview.exitDirection(initialState.route)?.let { it * pageOffset } ?: -enterOffset
            if (simple) brinkSimplePage(direction)
            else if (motion == null) EnterTransition.None togetherWith ExitTransition.None
            else if (initialState.route.startsWith("show:") || targetState.route.startsWith("show:")) {
                // Start both pages with the cover. Returning lists draw over the scaffold, so
                // leaving the show opaque would tint their empty space until disposal.
                val exit = if (initialState.route.startsWith("show:")) fadeOut(brinkShowEffectsMotion(motion))
                    else ExitTransition.KeepUntilTransitionsFinished
                (fadeIn(brinkShowEffectsMotion(motion)) togetherWith exit)
                    .using(SizeTransform(clip = true, sizeAnimationSpec = { _, _ -> snap() }))
            } else brinkPageSlide(motion, enterOffset, if (tabSwitch) 0 else PAGE_BUILD_HOLD_MS, exitOffset,
                returning = targetState.direction == BrinkNavDirection.Back)
        }) { page ->
        // Every page always offers the shared scope and every cover always carries its key, so the cover that was tapped
        // has a measured position before its page starts leaving. Attaching it only once the transition began left the
        // flight without a start: the cover appeared at full size over the old grid, and snapped back to the tile on Back.
        val artwork = if (sharedScope != null && motion != null) remember(sharedScope, this) { BrinkSharedShowArtwork(sharedScope, this) } else null
        CompositionLocalProvider(LocalBrinkSharedShowArtwork provides artwork) { content(page.route) }
    }
}

@Composable
internal fun brinkPageMotion(): MotionScheme? =
    if (rememberBrinkDeviceProfile().calmMotion) null else MaterialTheme.motionScheme

/** Timed fade-through phases keep outgoing and incoming content from competing. */
internal fun brinkSimplePage(direction: Int): ContentTransform {
    val sign = if (direction < 0) -1 else 1
    val spec = tween<IntOffset>(220, easing = BrinkTransitionMotion.Emphasized)
    return ContentTransform(slideInHorizontally(spec) { sign * it },
        slideOutHorizontally(spec) { -sign * it }, sizeTransform = null)
}

internal object BrinkTransitionMotion {
    val Emphasized = CubicBezierEasing(.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(.05f, .7f, .1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(.3f, 0f, .8f, .15f)
    val SlideDistance = 16.dp
}

/** Overlap the fades so the scaffold never flashes between destinations. */
internal fun brinkPageSlide(motion: MotionScheme?, offset: Int, holdMs: Int = 0,
    exitOffset: Int = -offset, returning: Boolean = false): ContentTransform {
    if (motion == null) return EnterTransition.None togetherWith ExitTransition.None
    val top = offset == 0
    val outgoing = BrinkHeldSpec(motion.fastEffectsSpec<Float>(), holdMs)
    val incoming = BrinkHeldSpec(motion.defaultEffectsSpec<Float>(), holdMs)
    val spatial = BrinkHeldSpec(motion.fastSpatialSpec<Float>(), holdMs)
    val travel = BrinkHeldSpec(motion.fastSpatialSpec<IntOffset>(), holdMs)
    val enter = fadeIn(incoming) + scaleIn(spatial, when {
        top -> .985f
        returning -> .97f
        else -> 1.018f
    }) + if (top) EnterTransition.None else slideInHorizontally(travel) { offset }
    val exit = fadeOut(outgoing) + scaleOut(spatial, when {
        top -> .99f
        returning -> 1.018f
        else -> .97f
    }) + if (exitOffset == 0) ExitTransition.None else slideOutHorizontally(travel) { exitOffset / 2 }
    return ContentTransform(targetContentEnter = enter, initialContentExit = exit,
        sizeTransform = SizeTransform(clip = true, sizeAnimationSpec = { _, _ -> snap() }))
}

/**
 * A pushed page (Downloads, Bookmarks, Playlists, settings, a show) holds still this long before it slides. The page
 * is built in the transition's first frame (20–60 ms on a Pixel 7), so the spring measured from that frame jumped:
 * every open had 1–2 moving frames of 28–60 ms. Held, the build happens before any motion and the slide had no slow
 * frames. Tab switches hold too: each rebuilds its tab page, and held they lost their 37–62 ms moving frames.
 */
internal const val PAGE_BUILD_HOLD_MS = 50

/** [spec] after holding its start value for [delayMillis]. Springs have no delay of their own. */
internal class BrinkHeldSpec<T>(private val spec: FiniteAnimationSpec<T>, private val delayMillis: Int) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> =
        Held(spec.vectorize(converter), delayMillis * 1_000_000L)

    private class Held<V : AnimationVector>(val inner: VectorizedFiniteAnimationSpec<V>, val delay: Long) : VectorizedFiniteAnimationSpec<V> {
        override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
            if (playTimeNanos < delay) initialValue else inner.getValueFromNanos(playTimeNanos - delay, initialValue, targetValue, initialVelocity)
        override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
            if (playTimeNanos < delay) initialVelocity else inner.getVelocityFromNanos(playTimeNanos - delay, initialValue, targetValue, initialVelocity)
        override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
            delay + inner.getDurationNanos(initialValue, targetValue, initialVelocity)
    }
}

/** Page opacity, shared bounds and clipping follow the same non-overshooting curve in both directions. */
internal fun <T> brinkShowMotion(holdMs: Int = PAGE_BUILD_HOLD_MS): FiniteAnimationSpec<T> =
    BrinkHeldSpec(tween(350, easing = BrinkTransitionMotion.Emphasized), holdMs)

/** Physics-first spatial spring for show-cover shared bounds and corner morphs. */
internal fun <T> brinkShowSpatialMotion(motion: MotionScheme, holdMs: Int = PAGE_BUILD_HOLD_MS): FiniteAnimationSpec<T> =
    BrinkHeldSpec(motion.defaultSpatialSpec(), holdMs)

/** Physics-first effects spring for show-page crossfades. */
internal fun <T> brinkShowEffectsMotion(motion: MotionScheme, holdMs: Int = PAGE_BUILD_HOLD_MS): FiniteAnimationSpec<T> =
    BrinkHeldSpec(motion.defaultEffectsSpec(), holdMs)

private class BrinkSharedShowArtwork(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)
private val LocalBrinkSharedShowArtwork = compositionLocalOf<BrinkSharedShowArtwork?> { null }

/**
 * A show's cover, shared between its Library tile and its show page. Only covers with the same show match, so other
 * pages (Inbox, Search) open show pages with the page motion alone; an offscreen tile does the same.
 * [restingCorner] is this cover's own corner radius and [flightCorner] the other end's: the cover lands with its own
 * corners instead of switching at the end of the flight.
 */
@Composable
internal fun Modifier.brinkSharedShowArtwork(showId: String, restingCorner: Dp = 12.dp, flightCorner: Dp = 12.dp): Modifier {
    val artwork = LocalBrinkSharedShowArtwork.current ?: return this
    val motion = MaterialTheme.motionScheme
    val spatial = remember(motion) { brinkShowSpatialMotion<Rect>(motion) }
    val shared = with(artwork.scope) {
        Modifier.sharedElement(rememberSharedContentState(key = "show-cover:" + showId), artwork.visibility, boundsTransform = { _, _ -> spatial })
    }
    // Tiles keep their own rounded corners; only a cover whose resting shape differs (the full-bleed header) animates them,
    // so a page transition does not run a corner animation for every visible tile.
    if (restingCorner == flightCorner) return then(shared)
    val corner by artwork.visibility.transition.animateDp(transitionSpec = { brinkShowSpatialMotion(motion) }, label = "Cover corner") {
        if (it == EnterExitState.Visible) restingCorner else flightCorner
    }
    return then(shared).clip(RoundedCornerShape(corner.coerceAtLeast(0.dp)))
}

/**
 * Hierarchy inside one page (a settings category, a playlist, the yearly recap, the licences page): the same
 * horizontal push as page navigation, on the expressive spatial spring. A state with a larger [depth] slides in
 * from the end edge; going back slides it out the way it came. Each state keeps its saved state (scroll,
 * fields) while it is off screen, so returning lands where the listener left it.
 */
@Composable
internal fun <T> BrinkSubpageTransition(
    target: T,
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    label: String = "Subpage",
    resize: Boolean = false,
    content: @Composable AnimatedContentScope.(T) -> Unit,
) {
    val saved = rememberSaveableStateHolder()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = brinkPageMotion()
    val simple = rememberBrinkDeviceProfile().simpleNavigation
    val offset = with(LocalDensity.current) { BrinkTransitionMotion.SlideDistance.roundToPx() }
    AnimatedContent(targetState = target, modifier = modifier, label = label, transitionSpec = {
        val returning = depth(targetState) < depth(initialState)
        val sign = (if (returning) BrinkNavDirection.Back else BrinkNavDirection.Forward).physicalSign(rtl)
        val slide = if (simple) brinkSimplePage(sign) else brinkPageSlide(motion, offset * sign, if (resize) 0 else PAGE_BUILD_HOLD_MS, returning = returning)
        if (resize && motion != null) slide.using(SizeTransform(clip = true) { _, _ -> motion.defaultSpatialSpec() })
        else slide
    }) { state ->
        saved.SaveableStateProvider(state?.toString() ?: "root") { content(state) }
    }
}

/**
 * Stateful lists and editors share a single live model. Animate the incoming page without keeping
 * two copies of its data, scroll owner or playback controls mounted during a navigation change.
 */
@Composable
internal fun Modifier.brinkPageArrival(destination: Any?, back: Boolean): Modifier {
    val motion = brinkPageMotion() ?: return this
    var previous by remember { mutableStateOf(destination) }
    var arriving by remember(destination) { mutableStateOf(previous != destination) }
    SideEffect { previous = destination }
    // The host animates the first presentation. Drop the extra layer once a page settles.
    if (!arriving) return this
    val progress = remember(destination) { Animatable(0f) }
    val direction = if (back) BrinkNavDirection.Back else BrinkNavDirection.Forward
    val sign = direction.physicalSign(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val spec = motion.defaultEffectsSpec<Float>()
    LaunchedEffect(progress) {
        progress.animateTo(1f, spec)
        arriving = false
    }
    return graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        scaleX = 1f + (if (back) -.03f else .018f) * (1f - alpha)
        scaleY = scaleX
        translationX = (1f - progress.value) * sign * BrinkTransitionMotion.SlideDistance.toPx()
    }
}

@Composable
internal fun Modifier.brinkSheetResize(): Modifier {
    val motion = brinkPageMotion() ?: return this
    return animateContentSize(motion.defaultSpatialSpec())
}

/**
 * Rows that data changes add, remove or reorder (archiving, removing a download, a new release) move into place
 * and fade on the expressive springs instead of jumping. Scrolling is unaffected. Off on low-RAM phones.
 */
@Composable
internal fun Modifier.brinkAnimateItem(scope: androidx.compose.foundation.lazy.LazyItemScope): Modifier {
    if (rememberBrinkDeviceProfile().calmMotion) return this
    val motion = MaterialTheme.motionScheme
    return with(scope) {
        this@brinkAnimateItem.animateItem(fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(),
            fadeOutSpec = motion.defaultEffectsSpec())
            .animateContentSize(motion.defaultSpatialSpec())
    }
}
