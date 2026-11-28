@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

internal fun brinkUsesPlayerStrip(style: BrinkBottomPlayerStyle, navigation: BrinkNavigation, widthDp: Int, heightDp: Int,
    folded: Boolean): Boolean =
    style == BrinkBottomPlayerStyle.Strip && navigation == BrinkNavigation.Bottom && !folded &&
        widthDp in 1 until 600 && heightDp >= 480 && heightDp >= widthDp

internal fun brinkStripTransportShape(button: BrinkPlayerButton) = when (button) {
    BrinkPlayerButton.Back -> RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
    BrinkPlayerButton.Forward -> RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
    else -> RectangleShape
}

/** The tab bar sits above the strip. Only the measured stack is reported to the page's scroll tail. */
@Composable
internal fun BrinkPlayerStripChrome(showNavigation: Boolean, selectedTab: Int, onSelectTab: (Int) -> Unit,
    content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(visible = showNavigation,
            enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(motion.defaultSpatialSpec<IntOffset>()) { it / 3 },
            exit = fadeOut(motion.defaultEffectsSpec()) + slideOutVertically(motion.defaultSpatialSpec<IntOffset>()) { it / 3 }) {
            BrinkNavigationToolbar(selectedTab, onSelectTab, enabled = showNavigation)
        }
        val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
        AnimatedVisibility(visibleState = entrance, enter = fadeIn(motion.defaultEffectsSpec()) +
            slideInVertically(motion.defaultSpatialSpec<IntOffset>())) {
            content()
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
    Surface(Modifier.fillMaxWidth().then(zoomAnchor), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color.Black, contentColor = Color.White) {
        BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            val padding = if (maxWidth < 304.dp) BrinkSpacing.medium else BrinkSpacing.large
            val centerTravel = (maxWidth / 2 - padding - 24.dp).coerceAtLeast(0.dp)
            Row(Modifier.fillMaxWidth()
                .combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = openLabel,
                    onClick = onOpen, onLongClickLabel = moreLabel, onLongClick = onMore)
                .semantics { contentDescription = episode.title }
                .padding(horizontal = padding, vertical = BrinkSpacing.medium),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                Box(Modifier.size(48.dp).zIndex(1f).then(motion.artworkLayer(centerTravel, direction, playColor)),
                    contentAlignment = Alignment.Center) {
                    val cover = motion.artwork
                    val sheen = if (motion.showingSheen) Modifier.clip(RoundedCornerShape(12.dp)).then(motion.sheenLayer()) else Modifier
                    Cover(cover.resource, modifier = sheen, size = 44.dp, cornerRadius = 12.dp, artworkUrl = cover.url,
                        fallbackArtworkUrl = cover.fallbackUrl)
                }
                Box(Modifier.weight(1f).then(motion.controlsLayer()), contentAlignment = Alignment.Center) {
                    BrinkStripTransport(playing = state.playing, buffering = state.buffering,
                        durationMs = state.durationMs.takeIf { it > 0 } ?: BrinkQueueListeningTime.duration(episode.durationSeconds),
                        skipBack = state.skipBackSeconds, skipForward = state.skipForwardSeconds,
                        secondary = secondary, playColor = playColor,
                        enabled = enabled && state.connected && motion.controlsReady,
                        onBack = { feedback(BrinkHaptic.Press); model.skip(-state.skipBackSeconds) },
                        onPlay = { feedback(BrinkHaptic.Press); model.togglePlayback() },
                        onForward = { feedback(BrinkHaptic.Press); model.skip(state.skipForwardSeconds) })
                }
                FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); bedtime = true }, enabled = enabled && motion.controlsReady,
                    modifier = Modifier.size(48.dp).then(motion.controlsLayer()).semantics { stateDescription = timerLabel }, shapes = IconButtonDefaults.shapes(),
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
    val buttons = BrinkPlayerButtonLayout.transport
    val motion = MaterialTheme.motionScheme
    val skipColors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = secondary.fill, contentColor = secondary.ink)
    val playFill = brinkPlayerTransportFill(playColor)
    val playColors = IconButtonDefaults.filledIconButtonColors(containerColor = playFill, contentColor = brinkPlayerPlayInk(playFill))
    val playLabel = stringResource(when {
        buffering -> R.string.brink_strip_loading
        playing -> R.string.brink_ui_pause_858e4b
        else -> R.string.brink_ui_play_episode_b717b4
    })
    val backLabel = stringResource(R.string.brink_strip_skip_back, skipBack)
    val forwardLabel = stringResource(R.string.brink_strip_skip_forward, skipForward)
    ButtonGroup(modifier = Modifier.widthIn(max = 176.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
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
                val shape = brinkStripTransportShape(button)
                val shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = shape)
                val modifier = Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = label }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (playButton) {
                        // The tick is read by the progress indicator's draw/semantics lambdas only.
                        val elapsed = LocalBrinkPlaybackPosition.current
                        FilledIconButton(onClick = action, enabled = enabled, modifier = modifier,
                            colors = playColors, interactionSource = source, shapes = shapes) {
                            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                val ink = LocalContentColor.current
                                if (durationMs > 0) CircularProgressIndicator(
                                    progress = { (elapsed.value.toFloat() / durationMs).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxSize(), color = ink, trackColor = ink.copy(alpha = .3f),
                                    strokeWidth = 2.dp, gapSize = 0.dp)
                                val iconFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                if (buffering) BrinkControlLoadingIndicator(ink, size = 22.dp)
                                else AnimatedContent(playing, transitionSpec = {
                                    fadeIn(iconFade) togetherWith fadeOut(iconFade)
                                }, label = "Strip playback icon") { isPlaying ->
                                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                                }
                            }
                        }
                    } else {
                        FilledTonalIconButton(onClick = action, enabled = enabled, modifier = modifier,
                            colors = skipColors, shapes = shapes, interactionSource = source) {
                            val pressed by source.collectIsPressedAsState()
                            val scale = animateFloatAsState(if (pressed) .97f else 1f, motion.fastSpatialSpec(), label = "Skip press")
                            Box(Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value; alpha = if (pressed) .86f else 1f }) {
                                BrinkSkipGlyph(seconds, forward, 28.dp)
                            }
                        }
                    }
                }
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu.dismiss(); action() })
            })
        }
    }
}
