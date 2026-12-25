@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

// Check all navigation edges, including side buttons in landscape and temporarily hidden bars.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun brinkHasGestureNavigation(): Boolean {
    if (Build.VERSION.SDK_INT < 29) return false
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val buttons = WindowInsets.tappableElementIgnoringVisibility
    if (buttons.getBottom(density) > 0 || buttons.getLeft(density, direction) > 0 ||
        buttons.getRight(density, direction) > 0) return false
    // Back gestures still expose side insets when the gesture handle is hidden.
    val gestures = WindowInsets.systemGestures
    return gestures.getBottom(density) > 0 || gestures.getLeft(density, direction) > 0 ||
        gestures.getRight(density, direction) > 0
}

internal fun brinkUsesPlayerStrip(style: BrinkBottomPlayerStyle, navigation: BrinkNavigation, widthDp: Int, heightDp: Int,
    folded: Boolean, gestureNavigation: Boolean): Boolean =
    gestureNavigation && style == BrinkBottomPlayerStyle.Strip && navigation == BrinkNavigation.Bottom && !folded &&
        widthDp in 1 until 600 && heightDp >= 480 && heightDp >= widthDp

private val StripFallbackCornerRadius = 39.dp
private val StripPlateColor = Color.Black

internal data class BrinkStripCorners(val left: Int, val right: Int) {
    val overdraw: Int get() = maxOf(left, right)

    fun fit(width: Int): BrinkStripCorners {
        val limit = width / 2
        return if (overdraw <= limit) this else BrinkStripCorners(minOf(left, limit), minOf(right, limit))
    }
}

private fun View.brinkStripCorners(fallback: BrinkStripCorners): BrinkStripCorners {
    if (Build.VERSION.SDK_INT < 31) return fallback
    val insets = rootWindowInsets ?: return fallback
    // A missing corner on an attached window is square, including a split-screen edge.
    return BrinkStripCorners(
        insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
        insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0,
    )
}

@Composable
private fun rememberStripCorners(): BrinkStripCorners {
    val view = LocalView.current
    val radius = with(LocalDensity.current) { StripFallbackCornerRadius.roundToPx() }
    val fallback = remember(radius) { BrinkStripCorners(radius, radius) }
    if (Build.VERSION.SDK_INT < 31) return fallback
    val corners = remember(view, LocalConfiguration.current, fallback) {
        mutableStateOf(view.brinkStripCorners(fallback))
    }
    // Root insets aren't Compose state. Observe window relayouts without replacing Compose's inset listener.
    DisposableEffect(view, corners) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnGlobalLayoutListener { corners.value = view.brinkStripCorners(fallback) }
        observer.addOnGlobalLayoutListener(listener)
        onDispose { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
    return corners.value
}

/** The play button's ring is at most 40 dp across, about 350 px of arc: 500 steps are each under a pixel. */
private const val BrinkRingProgressSteps = 500

/** Paint the cutouts of the page's bottom corners above the plate without changing its measured height. */
private fun Modifier.brinkStripPlateCorners(radii: BrinkStripCorners): Modifier = drawWithCache {
    val fitted = radii.fit(size.width.roundToInt())
    val left = fitted.left.toFloat()
    val right = fitted.right.toFloat()
    val corners = Path().apply {
        if (left > 0f) {
            moveTo(0f, -left)
            arcTo(Rect(0f, -2f * left, 2f * left, 0f), 180f, -90f, forceMoveTo = false)
            lineTo(0f, 0f)
            close()
        }
        if (right > 0f) {
            moveTo(size.width, -right)
            arcTo(Rect(size.width - 2f * right, -2f * right, size.width, 0f), 0f, 90f, forceMoveTo = false)
            lineTo(size.width, 0f)
            close()
        }
    }
    onDrawBehind { drawPath(corners, StripPlateColor) }
}

internal data class BrinkStripPlacement(val navigationLift: Int, val stripRise: Int)

internal fun brinkStripPlacement(stripHeight: Int, navigationInset: Int, cornerOverdraw: Int, progress: Float): BrinkStripPlacement {
    val fraction = progress.coerceIn(0f, 1f)
    val navigationTravel = (stripHeight - navigationInset).coerceAtLeast(0)
    return BrinkStripPlacement((navigationTravel * fraction).roundToInt(),
        ((stripHeight + cornerOverdraw) * fraction).roundToInt() - cornerOverdraw)
}

/** Keep the navigation toolbar in one slot and move it and the opaque strip on the same spring.
 * The scroll tail reserves the measured stack once, while only placement updates each frame. */
@Composable
internal fun BrinkBottomPlayerLayout(strip: (@Composable () -> Unit)?, onNavigationCovered: (Boolean) -> Unit,
    chrome: @Composable () -> Unit) {
    val hasStrip = strip != null
    val reveal = remember { Animatable(0f) }
    // Keep the outgoing surface measured until it slides below the system inset.
    var outgoing by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    if (strip != null) SideEffect { outgoing = strip }
    val corners = if (hasStrip || outgoing != null) rememberStripCorners() else null
    val motion = brinkChromeMotion()
    LaunchedEffect(hasStrip, motion) {
        reveal.animateTo(if (hasStrip) 1f else 0f, motion)
        if (!hasStrip) outgoing = null
    }

    Layout(modifier = Modifier.fillMaxWidth(), content = {
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.Center) { chrome() }
        if (corners != null) {
            val plate = Modifier.brinkStripPlateCorners(corners)
            if (strip != null) Box(plate) { strip() }
            else outgoing?.let { previous -> Box(plate.clearAndSetSemantics { }.blockChromeInput()) { previous() } }
        }
    }) { measurables, constraints ->
        val childConstraints = constraints.copy(minHeight = 0)
        val inset = measurables[0].measure(childConstraints).height
        val navigation = measurables[1].measure(childConstraints)
        val plate = measurables.getOrNull(2)?.measure(childConstraints)
        val height = constraints.constrainHeight(navigation.height + (plate?.height ?: inset))
        val cornerOverdraw = corners?.fit(plate?.width ?: 0)?.overdraw ?: 0
        layout(navigation.width, height) {
            val placement = brinkStripPlacement(plate?.height ?: 0, inset, cornerOverdraw, reveal.value)
            plate?.placeRelative(0, height - placement.stripRise)
            navigation.placeRelative(0, height - inset - navigation.height - placement.navigationLift)
            onNavigationCovered(plate != null && placement.stripRise >= inset)
        }
    }
}

@Composable
internal fun BrinkPlayerStrip(episode: Episode, state: BrinkState, model: BrinkViewModel,
    glowColor: Color?,
    playColor: Color, artworkUrl: String, fallbackArtworkUrl: String, modifier: Modifier,
    revealedEpisodeId: String?, onRevealed: (String) -> Unit, onOpen: () -> Unit, onMore: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    var bedtime by rememberSaveable { mutableStateOf(false) }
    val enabled = state.loaded && !state.restoring && !state.loadFailed
    val secondary = remember { brinkPlayerButtonPalette(Color.Black) }
    val openLabel = stringResource(R.string.brink_strip_open_player, episode.title)
    val moreLabel = stringResource(R.string.brink_strip_more_actions)
    val timerLabel = stringResource(if (state.sleepTimer.active) R.string.brink_strip_timer_on else R.string.brink_strip_timer_off)
    val motion = rememberBrinkPlayerStripMotion(BrinkStripArtwork(episode.id, episode.artwork, artworkUrl, fallbackArtworkUrl),
        state.playbackRequested || state.playing, revealedEpisodeId, onRevealed)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    Surface(modifier.fillMaxWidth(),
        color = StripPlateColor, contentColor = Color.White) {
        Box {
            if (glowColor != null && !bedtime) {
                BrinkStripVoiceGlow(Modifier.matchParentSize(), episode.id, rememberArtworkTransitionColor(glowColor), state.playing && !state.buffering)
            }
            BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                val padding = if (maxWidth < 304.dp) BrinkSpacing.space100 else BrinkSpacing.space200
                val centerTravel = (maxWidth / 2 - padding - 24.dp).coerceAtLeast(0.dp)
                Row(Modifier.fillMaxWidth().queueDropTarget()
                    .brinkContextClick(enabled, onMore)
                    .combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = openLabel,
                        onClick = onOpen, onLongClickLabel = moreLabel, onLongClick = onMore)
                    .semantics { contentDescription = episode.title }
                    .padding(horizontal = padding, vertical = BrinkSpacing.space100),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Box(with(motion) { Modifier.size(48.dp).zIndex(1f).artworkLayer(centerTravel, direction) },
                        contentAlignment = Alignment.Center) {
                        val cover = motion.artwork
                        val cornerRadius = 12.dp
                        val sheen = if (motion.showingSheen) with(motion) { Modifier.sheenLayer(cornerRadius) } else Modifier
                        // Within one episode a chapter image change keeps the last cover up until it loads.
                        key(cover.episodeId) { Cover(cover.resource, modifier = sheen.playerPiece(PlayerPiece.Cover), size = 44.dp, cornerRadius = cornerRadius, artworkUrl = cover.url,
                            fallbackArtworkUrl = cover.fallbackUrl, holdPreviousArtwork = true) }
                    }
                    // Rewind, play and forward follow the timeline, so they keep left-to-right order in Arabic and Hebrew.
                    Box(with(motion) { Modifier.weight(1f).controlsLayer() }, contentAlignment = Alignment.Center) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        BrinkStripTransport(playing = state.playing, buffering = state.buffering,
                            durationMs = state.durationMs.takeIf { it > 0 } ?: BrinkQueueListeningTime.duration(episode.durationSeconds),
                            skipBack = state.skipBackSeconds, skipForward = state.skipForwardSeconds,
                            playColor = playColor,
                            enabled = enabled && state.connected,
                            onBack = { feedback(BrinkHaptic.Press); model.skip(-state.skipBackSeconds) },
                            onPlay = { feedback(BrinkHaptic.Press); model.togglePlayback() },
                            onForward = { feedback(BrinkHaptic.Press); model.skip(state.skipForwardSeconds) })
                        }
                    }
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); bedtime = true }, enabled = enabled,
                        modifier = with(motion) { Modifier.size(48.dp).controlsLayer() }.semantics { stateDescription = timerLabel },
                        shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = secondary.fill,
                            contentColor = secondary.ink)) {
                        Icon(if (state.sleepTimer.active) Icons.Default.Bedtime else Icons.Default.BedtimeOff,
                            stringResource(R.string.brink_ui_bedtime_57f8d3), Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    if (bedtime) BrinkPlayerBedtimeSheet(state, model) { bedtime = false }
}

@Composable
private fun BrinkStripTransport(playing: Boolean, buffering: Boolean, durationMs: Long, skipBack: Int, skipForward: Int,
    playColor: Color, enabled: Boolean,
    onBack: () -> Unit, onPlay: () -> Unit, onForward: () -> Unit) {
    val sources = remember { List(3) { MutableInteractionSource() } }
    val animateSkips = rememberBrinkDeviceProfile().decorativeEffects
    val buttons = BrinkPlayerButtonLayout.transport
    val skipColors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
    val playFill = BrinkArtworkTones.actionFill(Color.Black, brinkPlayerTransportFill(rememberArtworkTransitionColor(playColor)))
    val playColors = IconButtonDefaults.filledIconButtonColors(containerColor = playFill, contentColor = brinkPlayerPlayInk(playFill))
    val playLabel = stringResource(if (playing) R.string.brink_ui_pause_858e4b else R.string.brink_ui_play_episode_b717b4)
    val loadingLabel = stringResource(R.string.brink_strip_loading)
    val backLabel = stringResource(R.string.brink_strip_skip_back, skipBack)
    val forwardLabel = stringResource(R.string.brink_strip_skip_forward, skipForward)
    ButtonGroup(modifier = Modifier.widthIn(max = 176.dp).fillMaxWidth().playerPiece(PlayerPiece.Transport),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically,
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it, enabled = enabled) }) {
        buttons.forEachIndexed { index, button ->
            val forward = button == BrinkPlayerButton.Forward
            val playButton = button == BrinkPlayerButton.Play
            val seconds = if (forward) skipForward else skipBack
            val action = when (button) {
                BrinkPlayerButton.Back -> onBack
                BrinkPlayerButton.Forward -> onForward
                else -> onPlay
            }
            val label = when {
                button == BrinkPlayerButton.Back -> backLabel
                forward -> forwardLabel
                else -> playLabel
            }
            customItem(buttonGroupContent = {
                val source = sources[index]
                val modifier = Modifier.weight(1f)
                    .height(48.dp).semantics {
                        contentDescription = label
                        if (playButton && buffering) stateDescription = loadingLabel
                    }
                if (playButton) {
                    // The tick is read by the progress indicator's draw/semantics lambdas only, in steps of under a
                    // pixel of the ring (see brinkProgressStep), so its semantics do not change on every tick.
                    val elapsed = LocalBrinkPlaybackPosition.current
                    val ring = remember(elapsed, durationMs) {
                        derivedStateOf { brinkProgressStep(elapsed.value, durationMs, BrinkRingProgressSteps) }
                    }
                    // Keep the rotating outline square inside the wider, evenly spaced dock slot.
                    val playModifier = modifier.wrapContentSize().size(48.dp)
                    BrinkTransportButton(playing, buffering, enabled, playModifier, playColors, action, source) {
                        Box(Modifier.widthIn(max = 34.dp).aspectRatio(1f), contentAlignment = Alignment.Center) {
                            val ink = LocalContentColor.current
                            if (durationMs > 0) CircularProgressIndicator(
                                progress = { ring.value },
                                modifier = Modifier.fillMaxSize(), color = ink, trackColor = ink.copy(alpha = .3f),
                                strokeWidth = 2.dp, gapSize = 0.dp)
                            BrinkTransportGlyph(playing, buffering, size = 28.dp, loadingSize = 22.dp)
                        }
                    }
                } else {
                    var spins by remember { mutableIntStateOf(0) }
                    IconButton(onClick = { if (animateSkips) spins++; action() }, enabled = enabled, modifier = modifier,
                        colors = skipColors, interactionSource = source) {
                        BrinkSkipGlyph(seconds, forward, 34.dp, spins)
                    }
                }
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu.dismiss(); action() })
            })
        }
    }
}
