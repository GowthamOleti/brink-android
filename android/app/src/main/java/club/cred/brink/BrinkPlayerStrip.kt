@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.compose.animation.core.Animatable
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

internal fun brinkUsesPlayerStrip(style: BrinkBottomPlayerStyle, navigation: BrinkNavigation, widthDp: Int, heightDp: Int,
    folded: Boolean): Boolean =
    style == BrinkBottomPlayerStyle.Strip && navigation == BrinkNavigation.Bottom && !folded &&
        widthDp in 1 until 600 && heightDp >= 480 && heightDp >= widthDp

private fun View.brinkBottomCornerRadius(position: Int, fallback: Float): Float =
    if (Build.VERSION.SDK_INT >= 31) rootWindowInsets?.getRoundedCorner(position)?.radius?.toFloat() ?: fallback
    else fallback

private val StripFallbackCornerRadius = 39.dp
/** The play button's ring is at most 40 dp across, about 350 px of arc: 500 steps are each under a pixel. */
private const val BrinkRingProgressSteps = 500

/** Paint the cutouts of the page's bottom corners above the plate without changing its measured height. */
@Composable
private fun Modifier.brinkStripPlateCorners(color: Color): Modifier {
    val view = LocalView.current
    return drawWithCache {
        val fallbackRadius = StripFallbackCornerRadius.toPx()
        val left = view.brinkBottomCornerRadius(RoundedCorner.POSITION_BOTTOM_LEFT, fallbackRadius).coerceAtMost(size.width / 2f)
        val right = view.brinkBottomCornerRadius(RoundedCorner.POSITION_BOTTOM_RIGHT, fallbackRadius).coerceAtMost(size.width / 2f)
        val corners = Path().apply {
            moveTo(0f, -left)
            arcTo(Rect(0f, -2f * left, 2f * left, 0f), 180f, -90f, forceMoveTo = false)
            lineTo(0f, 0f)
            close()
            moveTo(size.width, -right)
            arcTo(Rect(size.width - 2f * right, -2f * right, size.width, 0f), 0f, 90f, forceMoveTo = false)
            lineTo(size.width, 0f)
            close()
        }
        onDrawBehind { drawPath(corners, color) }
    }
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
    val reveal = remember(hasStrip) { Animatable(0f) }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val view = LocalView.current
    LaunchedEffect(reveal) { if (hasStrip) reveal.animateTo(1f, spatial) }

    Layout(modifier = Modifier.fillMaxWidth(), content = {
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.Center) { chrome() }
        if (strip != null) Box { strip() }
    }) { measurables, constraints ->
        val childConstraints = constraints.copy(minHeight = 0)
        val inset = measurables[0].measure(childConstraints).height
        val navigation = measurables[1].measure(childConstraints)
        val plate = measurables.getOrNull(2)?.measure(childConstraints)
        val height = constraints.constrainHeight(navigation.height + (plate?.height ?: inset))
        val cornerOverdraw = if (plate != null) {
            val fallback = StripFallbackCornerRadius.toPx()
            maxOf(view.brinkBottomCornerRadius(RoundedCorner.POSITION_BOTTOM_LEFT, fallback),
                view.brinkBottomCornerRadius(RoundedCorner.POSITION_BOTTOM_RIGHT, fallback)).roundToInt()
        } else 0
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
    playColor: Color, artworkUrl: String, fallbackArtworkUrl: String, zoomAnchor: Modifier,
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
    val plateColor = Color.Black
    Surface(Modifier.fillMaxWidth().then(zoomAnchor).brinkStripPlateCorners(plateColor),
        color = plateColor, contentColor = Color.White) {
        BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            val padding = if (maxWidth < 304.dp) BrinkSpacing.space100 else BrinkSpacing.space200
            val centerTravel = (maxWidth / 2 - padding - 24.dp).coerceAtLeast(0.dp)
            Row(Modifier.fillMaxWidth()
                .brinkContextClick(enabled, onMore)
                .combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = openLabel,
                    onClick = onOpen, onLongClickLabel = moreLabel, onLongClick = onMore)
                .semantics { contentDescription = episode.title }
                .padding(horizontal = padding, vertical = BrinkSpacing.space100),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Box(Modifier.size(48.dp).zIndex(1f).then(motion.artworkLayer(centerTravel, direction)),
                    contentAlignment = Alignment.Center) {
                    val cover = motion.artwork
                    val cornerRadius = 12.dp
                    val sheen = if (motion.showingSheen) motion.sheenLayer(cornerRadius) else Modifier
                    // Within one episode a chapter image change keeps the last cover up until it loads.
                    key(cover.episodeId) { Cover(cover.resource, modifier = sheen, size = 44.dp, cornerRadius = cornerRadius, artworkUrl = cover.url,
                        fallbackArtworkUrl = cover.fallbackUrl, holdPreviousArtwork = true) }
                }
                // Rewind, play and forward follow the timeline, so they keep left-to-right order in Arabic and Hebrew.
                Box(Modifier.weight(1f).then(motion.controlsLayer()), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    BrinkStripTransport(playing = state.playing, buffering = state.buffering,
                        durationMs = state.durationMs.takeIf { it > 0 } ?: BrinkQueueListeningTime.duration(episode.durationSeconds),
                        skipBack = state.skipBackSeconds, skipForward = state.skipForwardSeconds,
                        secondary = secondary, playColor = playColor,
                        enabled = enabled && state.connected,
                        onBack = { feedback(BrinkHaptic.Press); model.skip(-state.skipBackSeconds) },
                        onPlay = { feedback(BrinkHaptic.Press); model.togglePlayback() },
                        onForward = { feedback(BrinkHaptic.Press); model.skip(state.skipForwardSeconds) })
                    }
                }
                FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); bedtime = true }, enabled = enabled,
                    modifier = Modifier.size(48.dp).then(motion.controlsLayer()).semantics { stateDescription = timerLabel },
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = secondary.fill,
                        contentColor = secondary.ink)) {
                    Icon(if (state.sleepTimer.active) Icons.Default.Bedtime else Icons.Default.BedtimeOff,
                        stringResource(R.string.brink_ui_bedtime_57f8d3), Modifier.size(20.dp))
                }
            }
        }
    }
    if (bedtime) BrinkPlayerBedtimeSheet(state, model) { bedtime = false }
}

@Composable
private fun BrinkStripTransport(playing: Boolean, buffering: Boolean, durationMs: Long, skipBack: Int, skipForward: Int,
    secondary: BrinkPlayerButtonPalette, playColor: Color, enabled: Boolean,
    onBack: () -> Unit, onPlay: () -> Unit, onForward: () -> Unit) {
    val sources = remember { List(3) { MutableInteractionSource() } }
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects
    val buttons = BrinkPlayerButtonLayout.transport
    val skipColors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = secondary.fill, contentColor = secondary.ink)
    val playFill = BrinkArtworkTones.actionFill(Color.Black, brinkPlayerTransportFill(playColor))
    val playColors = IconButtonDefaults.filledIconButtonColors(containerColor = playFill, contentColor = brinkPlayerPlayInk(playFill))
    val playLabel = stringResource(when {
        buffering -> R.string.brink_strip_loading
        playing -> R.string.brink_ui_pause_858e4b
        else -> R.string.brink_ui_play_episode_b717b4
    })
    val backLabel = stringResource(R.string.brink_strip_skip_back, skipBack)
    val forwardLabel = stringResource(R.string.brink_strip_skip_forward, skipForward)
    ButtonGroup(modifier = Modifier.widthIn(max = 176.dp).fillMaxWidth(),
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
                val (shape, pressedShape) = brinkPlayerGroupShapes(index, buttons.size)
                val resting = if (playButton) rememberBrinkCenterPlayPauseShape(playing) else shape
                val shapes = IconButtonDefaults.shapes(shape = resting, pressedShape = pressedShape)
                val widthMotion = if (animateWidths) Modifier.animateWidth(source, compressionLimit = 8.dp) else Modifier
                val modifier = Modifier.weight(1f).then(widthMotion)
                    .height(48.dp).semantics { contentDescription = label }
                if (playButton) {
                    // The tick is read by the progress indicator's draw/semantics lambdas only, in steps of under a
                    // pixel of the ring (see brinkProgressStep), so its semantics do not change on every tick.
                    val elapsed = LocalBrinkPlaybackPosition.current
                    val ring = remember(elapsed, durationMs) {
                        derivedStateOf { brinkProgressStep(elapsed.value, durationMs, BrinkRingProgressSteps) }
                    }
                    FilledIconButton(onClick = action, enabled = enabled, modifier = modifier,
                        colors = playColors, interactionSource = source, shapes = shapes) {
                        Box(Modifier.widthIn(max = 40.dp).aspectRatio(1f), contentAlignment = Alignment.Center) {
                            val ink = LocalContentColor.current
                            if (durationMs > 0) CircularProgressIndicator(
                                progress = { ring.value },
                                modifier = Modifier.fillMaxSize(), color = ink, trackColor = ink.copy(alpha = .3f),
                                strokeWidth = 2.dp, gapSize = 0.dp)
                            BrinkTransportGlyph(playing, buffering, size = 24.dp, loadingSize = 22.dp)
                        }
                    }
                } else {
                    FilledTonalIconButton(onClick = action, enabled = enabled, modifier = modifier,
                        colors = skipColors, shapes = shapes, interactionSource = source) {
                        BrinkSkipGlyph(seconds, forward, 28.dp)
                    }
                }
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu.dismiss(); action() })
            })
        }
    }
}
