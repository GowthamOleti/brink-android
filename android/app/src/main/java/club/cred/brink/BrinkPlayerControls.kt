@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.graphics.shapes.Morph
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

internal enum class BrinkPlayerButton {
    Close, Notes, Queue, Output, More,
    Back, Play, Forward,
    Like, Speed, Bookmark, Sleep, Share, Transcript,
}

internal object BrinkPlayerButtonLayout {
    private val topRow = listOf(BrinkPlayerButton.Close, BrinkPlayerButton.Notes, BrinkPlayerButton.Queue, BrinkPlayerButton.Output, BrinkPlayerButton.More)
    /** Output is the Cast control, so it only appears where Cast is available. */
    fun top(castAvailable: Boolean) = if (castAvailable) topRow else topRow - BrinkPlayerButton.Output
    val transport = listOf(BrinkPlayerButton.Back, BrinkPlayerButton.Play, BrinkPlayerButton.Forward)
    private val shortcuts = listOf(BrinkPlayerButton.Like, BrinkPlayerButton.Speed, BrinkPlayerButton.Bookmark, BrinkPlayerButton.Sleep, BrinkPlayerButton.Share, BrinkPlayerButton.Transcript)

    fun availableShortcuts(transcript: Boolean, share: Boolean = true) = shortcuts.filter {
        when (it) {
            BrinkPlayerButton.Transcript -> transcript
            BrinkPlayerButton.Share -> share
            else -> true
        }
    }

    fun extraArtworkTopSpacing(compact: Boolean, video: Boolean) = if (compact || video) 8 else 0
}

internal data class BrinkPlayerButtonPalette(val fill: Color, val ink: Color)

internal fun brinkPlayerTransportFill(picked: Color): Color {
    val value = maxOf(picked.red, picked.green, picked.blue)
    val chroma = value - minOf(picked.red, picked.green, picked.blue)
    val lifted = (value + .045f).coerceAtMost(1f)
    if (chroma < .04f) {
        val lift = lifted - value
        return Color(picked.red + lift, picked.green + lift, picked.blue + lift, picked.alpha)
    }
    val saturation = chroma / value
    return Color.hsv(BrinkArtworkTones.hue(picked), saturation, lifted, picked.alpha)
}

/** Keep the transport glyph light on dark and mid-tone fills when white has enough contrast. */
internal fun brinkPlayerPlayInk(fill: Color): Color =
    if (BrinkArtworkTones.contrast(fill, Color.White) >= 3.5f) Color.White else Color.Black

internal fun brinkPlayerButtonPalette(surface: Color): BrinkPlayerButtonPalette {
    val brightest = maxOf(surface.red, surface.green, surface.blue)
    val darkest = minOf(surface.red, surface.green, surface.blue)
    val chroma = brightest - darkest
    val saturation = if (chroma < .07f) 0f
        else minOf(chroma / (1f - abs(brightest + darkest - 1f)) * 1.12f, chroma * 3f, .88f)
    val hue = BrinkArtworkTones.hue(surface)
    val luminance = surface.luminance()
    if (luminance < .12f) {
        // Dark fills retain the artwork hue and stay within range for white ink.
        val target = .075f + luminance * .85f
        val softSaturation = saturation.coerceAtMost(.56f)
        var lower = 0f
        var upper = .72f
        repeat(8) {
            val tone = (lower + upper) / 2f
            if (Color.hsl(hue, softSaturation, tone).luminance() <= target) lower = tone else upper = tone
        }
        val fill = Color.hsl(hue, softSaturation, lower)
        return BrinkPlayerButtonPalette(fill, BrinkArtworkTones.ink(fill))
    }
    val minimumSeparation = 1.32f
    val pastel = Color.hsl(hue, saturation, .80f)
    val lighter = Color.hsl(hue, saturation, .86f)
    val fill = when {
        BrinkArtworkTones.contrast(surface, pastel) >= minimumSeparation -> pastel
        BrinkArtworkTones.contrast(surface, lighter) >= minimumSeparation -> lighter
        else -> {
            // Bright artwork can leave no room for a lighter tint. Keep its hue and only deepen the fill as far as needed.
            val maximumLuminance = ((luminance + .05f) / minimumSeparation - .05f).coerceAtLeast(0f)
            val softSaturation = saturation.coerceAtMost(.42f)
            var lightness = .78f
            var shade = Color.hsl(hue, softSaturation, lightness)
            while (shade.luminance() > maximumLuminance) {
                lightness = (lightness - .02f).coerceAtLeast(0f)
                shade = Color.hsl(hue, softSaturation, lightness)
            }
            shade
        }
    }
    return BrinkPlayerButtonPalette(fill, BrinkArtworkTones.ink(fill))
}

internal data class BrinkPlayerControlColors(
    val secondary: BrinkPlayerButtonPalette,
    val progress: Color,
    val track: Color,
)

internal fun brinkPlayerControlColors(surface: Color, accent: Color): BrinkPlayerControlColors {
    val secondary = brinkPlayerButtonPalette(surface)
    val progress = BrinkArtworkTones.actionFill(surface, accent, 4.5f)
    val mutedTrack = BrinkArtworkTones.actionFill(surface, surface, 1.5f)
    val track = BrinkArtworkTones.actionFill(progress, mutedTrack)
    return BrinkPlayerControlColors(secondary, progress, track)
}

internal data class BrinkTransportSizing(val widthDp: Int, val heightDp: Int, val skipGlyphDp: Int, val playGlyphDp: Int) {
    // Keep the original centre-to-skip proportion on roomy screens and all three touch targets on narrow screens.
    fun segments(availableWidth: Dp, gap: Dp): BrinkTransportSegments {
        val usable = (minOf(availableWidth, widthDp.dp) - gap * 2).coerceAtLeast(144.dp)
        val skip = (usable / 3.42f).coerceAtLeast(48.dp)
        return BrinkTransportSegments(skip, usable - skip * 2)
    }
}

internal data class BrinkTransportSegments(val skip: Dp, val play: Dp) {
    val compression get() = (skip - 48.dp).coerceIn(0.dp, 4.dp)
}

internal fun brinkTransportSizing(compact: Boolean) = when {
    compact -> BrinkTransportSizing(252, 62, 36, 42)
    else -> BrinkTransportSizing(336, 82, 42, 50)
}

internal data class BrinkPlayerVerticalSpacing(val artworkTrimDp: Int, val titleGapDp: Int)

internal fun brinkPlayerVerticalSpacing(compact: Boolean, video: Boolean): BrinkPlayerVerticalSpacing =
    BrinkPlayerVerticalSpacing(artworkTrimDp = if (compact || video) 0 else 8, titleGapDp = 8)

internal fun brinkStackedArtworkHeight(widthDp: Float, bodyHeightDp: Float, fontScale: Float, titleInArtwork: Boolean): Float {
    val clearance = if (titleInArtwork) 120f * fontScale.coerceAtLeast(1f) else BrinkSpacing.space200.value
    val artworkSpace = (bodyHeightDp - clearance).coerceAtLeast(72f)
    return minOf(widthDp, 500f, artworkSpace)
}

internal enum class BrinkPlayerGroupPosition { Only, Leading, Middle, Trailing }
internal fun brinkPlayerGroupPosition(index: Int, count: Int) = when {
    count == 1 -> BrinkPlayerGroupPosition.Only
    index == 0 -> BrinkPlayerGroupPosition.Leading
    index == count - 1 -> BrinkPlayerGroupPosition.Trailing
    else -> BrinkPlayerGroupPosition.Middle
}

@Composable
internal fun brinkPlayerGroupShapes(index: Int, count: Int): Pair<androidx.compose.ui.graphics.Shape, androidx.compose.ui.graphics.Shape> =
    when (brinkPlayerGroupPosition(index, count)) {
        BrinkPlayerGroupPosition.Only -> MaterialTheme.shapes.extraLarge to MaterialTheme.shapes.large
        BrinkPlayerGroupPosition.Leading -> ButtonGroupDefaults.connectedLeadingButtonShape to ButtonGroupDefaults.connectedLeadingButtonPressShape
        BrinkPlayerGroupPosition.Middle -> MaterialTheme.shapes.small to ButtonGroupDefaults.connectedMiddleButtonPressShape
        BrinkPlayerGroupPosition.Trailing -> ButtonGroupDefaults.connectedTrailingButtonShape to ButtonGroupDefaults.connectedTrailingButtonPressShape
    }

/** A medium-stroke rotation arrow with the configured interval centered inside it. */
@Composable
internal fun BrinkSkipGlyph(seconds: Int, forward: Boolean, size: Dp, spins: Int = 0) {
    val ink = LocalContentColor.current
    // Like iOS, the arrow (not the number) turns once per tap. Animations follow the system animator scale, so Remove animations stops it.
    val turn by animateFloatAsState(spins * 360f,
        if (rememberBrinkDeviceProfile().calmMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Skip spin")
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Box(Modifier.size(size).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize().graphicsLayer { rotationZ = if (forward) turn else -turn }) {
            val unit = this.size.minDimension / 24f
            val stroke = 1.45f * unit
            fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
            scale(scaleX = if (forward) 1f else -1f, scaleY = 1f) {
                drawArc(ink, startAngle = -90f, sweepAngle = -296f, useCenter = false,
                    topLeft = point(3.6f, 5f), size = Size(16.8f * unit, 16.8f * unit), style = Stroke(stroke, cap = StrokeCap.Round))
                val tip = point(16.2f, 5f)
                drawLine(ink, point(12f, 5f), tip, stroke, StrokeCap.Round)
                drawLine(ink, point(12.8f, 1.8f), tip, stroke, StrokeCap.Round)
                drawLine(ink, point(12.8f, 8.2f), tip, stroke, StrokeCap.Round)
            }
        }
        Text(seconds.toString(), Modifier.offset(y = size * .068f), style = MaterialTheme.typography.labelSmall.copy(
            fontSize = (size.value * (if (seconds >= 100) .27f else .34f) / fontScale).sp,
            lineHeight = (size.value * .36f / fontScale).sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium,
        ), maxLines = 1)
    }
}

@Composable
internal fun BrinkTransportButton(
    playing: Boolean, buffering: Boolean, enabled: Boolean, modifier: Modifier,
    colors: IconButtonColors, onClick: () -> Unit,
    source: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    val rotating = playing && !buffering && enabled && animate
    val turn = remember { Animatable(0f) }
    LaunchedEffect(rotating, animate) {
        if (!animate) turn.snapTo(0f)
        else if (rotating) {
            val start = turn.value
            turn.animateTo(start + 360f, infiniteRepeatable(tween(16000, easing = LinearEasing)))
        } else {
            // The nine lobes repeat every 40 degrees. Settle by at most half a lobe.
            turn.snapTo(turn.value - kotlin.math.round(turn.value / 40f) * 40f)
            turn.animateTo(0f, tween(260))
        }
    }
    val shape = if (animate) {
        val morph = remember { Morph(MaterialShapes.Square, MaterialShapes.Cookie9Sided) }
        val progress by animateFloatAsState(if (playing) 1f else 0f,
            MaterialTheme.motionScheme.fastSpatialSpec(), label = "Transport outline")
        remember(morph, progress) { BrinkMorphShape(morph, progress) }
    } else (if (playing) MaterialShapes.Cookie9Sided else MaterialShapes.Square).toShape()
    FilledIconButton(onClick = onClick, enabled = enabled, interactionSource = source,
        modifier = modifier.graphicsLayer { rotationZ = turn.value }, shape = shape, colors = colors) {
        // Counter-rotate the glyph so only the silhouette moves.
        Box(Modifier.graphicsLayer { rotationZ = -turn.value }) { content() }
    }
}

@Composable
internal fun BrinkPlayerControls(state: BrinkState, model: BrinkViewModel, secondary: BrinkPlayerButtonPalette,
    playColor: Color, compact: Boolean = false,
    transportOffset: Dp,
    openEpisodeActions: Boolean, onEpisodeActionsRequestConsumed: () -> Unit,
    scrubber: @Composable () -> Unit,
    shortcuts: @Composable (openSpeed: () -> Unit, openSleep: () -> Unit) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val transport = BrinkPlayerButtonLayout.transport
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    var speedMenu by rememberSaveable { mutableStateOf(false) }
    var sleepMenu by rememberSaveable { mutableStateOf(false) }
    var effectsShowId by rememberSaveable { mutableStateOf<String?>(null) }
    var effectsShowTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val secondaryColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = secondary.fill, contentColor = secondary.ink)
    val sources = remember { List(transport.size) { MutableInteractionSource() } }
    val playFill = playColor
    val playInk = brinkPlayerPlayInk(playFill)
    val sizing = brinkTransportSizing(compact)
    val backLabel = stringResource(R.string.brink_strip_skip_back, state.skipBackSeconds)
    val forwardLabel = stringResource(R.string.brink_strip_skip_forward, state.skipForwardSeconds)
    val loadingLabel = stringResource(R.string.brink_strip_loading)
    val playPauseLabel = stringResource(if (state.playing) R.string.brink_ui_pause_858e4b else R.string.brink_ui_play_436e61)
    val labelFor: (BrinkPlayerButton) -> String = { button ->
        when (button) {
            BrinkPlayerButton.Back -> backLabel
            BrinkPlayerButton.Forward -> forwardLabel
            else -> playPauseLabel
        }
    }
    val perform: (BrinkPlayerButton) -> Unit = { button ->
        feedback(BrinkHaptic.Press)
        when (button) {
            BrinkPlayerButton.Back -> model.skip(-state.skipBackSeconds)
            BrinkPlayerButton.Forward -> model.skip(state.skipForwardSeconds)
            else -> model.togglePlayback()
        }
    }
    val openSpeed = { effectsShowId = state.current?.showId; effectsShowTitle = state.current?.showTitle; speedMenu = true }
    val openSleep = { sleepMenu = true }
    shortcuts(openSpeed, openSleep)
    // Playback controls and the progress bar follow the timeline, so they stay left-to-right in Arabic and Hebrew
    // (Material and Apple bidirectionality guidance); the shortcuts row above still mirrors.
    val pageDirection = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    scrubber()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
        top = (if (compact) BrinkSpacing.space50 else BrinkSpacing.space100) + transportOffset), contentAlignment = Alignment.Center) {
        val gap = ButtonGroupDefaults.ConnectedSpaceBetween
        val segments = sizing.segments(maxWidth, gap)
        ButtonGroup(modifier = Modifier.widthIn(max = sizing.widthDp.dp).fillMaxWidth(),
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it, enabled = state.connected) },
            horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            transport.forEachIndexed { index, button ->
                customItem(buttonGroupContent = {
                    val label = labelFor(button)
                    val playingButton = button == BrinkPlayerButton.Play
                    val interaction = sources[index]
                    val (shape, pressed) = brinkPlayerGroupShapes(index, transport.size)
                    val resting = if (playingButton) rememberBrinkCenterPlayPauseShape(state.playing) else shape
                    val shapes = IconButtonDefaults.shapes(shape = resting, pressedShape = if (animate) pressed else resting)
                    val motion = if (animate && segments.compression > 0.dp)
                        Modifier.animateWidth(interaction, compressionLimit = segments.compression) else Modifier
                    val weight = if (playingButton) segments.play.value else segments.skip.value
                    val dimensions = Modifier.fillMaxWidth().height(sizing.heightDp.dp)
                    val buttonModifier = dimensions.semantics {
                        contentDescription = label
                        if (playingButton && state.buffering) stateDescription = loadingLabel
                    }
                    Box(Modifier.weight(weight).then(motion)) {
                        if (playingButton) FilledIconButton(onClick = { perform(button) }, enabled = state.connected,
                            modifier = buttonModifier, interactionSource = interaction, shapes = shapes,
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = playFill, contentColor = playInk)) {
                            BrinkTransportGlyph(state.playing, state.buffering, sizing.playGlyphDp.dp,
                                loadingSize = if (compact) 28.dp else 36.dp)
                        } else {
                            val forward = button == BrinkPlayerButton.Forward
                            val seconds = if (forward) state.skipForwardSeconds else state.skipBackSeconds
                            var spins by remember { mutableIntStateOf(0) }
                            val skip: @Composable (Modifier) -> Unit = { anchor ->
                                FilledTonalIconButton(onClick = { if (animate) spins++; perform(button) }, enabled = state.connected,
                                    modifier = buttonModifier.then(anchor), interactionSource = interaction, shapes = shapes, colors = secondaryColors) {
                                    BrinkSkipGlyph(seconds, forward, sizing.skipGlyphDp.dp, spins)
                                }
                            }
                            // The long-press actions menu is page content, so it keeps the page's direction.
                            if (forward) CompositionLocalProvider(LocalLayoutDirection provides pageDirection) {
                                BrinkPlayerMenuAnchor(state, model, openEpisodeActions, onEpisodeActionsRequestConsumed) { anchor ->
                                    // Keep the trailing cap on the right even when the menu reads right-to-left.
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { skip(anchor) }
                                }
                            } else skip(Modifier)
                        }
                    }
                }, menuContent = { menu ->
                    DropdownMenuItem(text = { Text(labelFor(button)) }, enabled = state.connected, onClick = {
                        menu.dismiss(); perform(button)
                    })
                })
            }
        }
    }
    }
    if (speedMenu) CompositionLocalProvider(LocalBrinkPlayerSelectedTones provides BrinkPlayerButtonPalette(playFill, playInk)) {
        BrinkPlaybackSettingsSheet(global = state.playbackSettings,
            showId = effectsShowId, showTitle = effectsShowTitle,
            showPreferences = effectsShowId?.let { state.showPreferences[it] ?: BrinkShowPreferences() },
            enabled = state.loaded && !state.restoring && !state.loadFailed,
            onApply = model::applyPlaybackSettings, onDismiss = { speedMenu = false })
    }
    if (sleepMenu) BrinkPlayerBedtimeSheet(state, model) { sleepMenu = false }
    BrinkBedtimeReminder(state, available = !sleepMenu && !speedMenu) { sleepMenu = true }
}

@Composable
internal fun BrinkPlayerBedtimeSheet(state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val episode = state.current
    BrinkBedtimeSheet(timer = state.sleepTimer, settings = state.sleepSettings,
        hasEpisode = episode != null, hasChapters = episode?.let { hasPlayerChapters(it, state) } == true,
        chaptersLoading = episode != null && state.chaptersEpisodeId == episode.id && state.chaptersLoading,
        enabled = state.loaded && !state.restoring && !state.loadFailed,
        onStartMinutes = model::startSleepMinutes, onStartEpisodes = model::startSleepEpisodes,
        onStartChapters = model::startSleepChapters, onAddMinutes = model::addSleepMinutes,
        onRestart = model::restartSleepTimer, onCancel = model::cancelSleepTimer,
        onSettingsChange = model::updateSleepSettings, onDismiss = onDismiss)
}
