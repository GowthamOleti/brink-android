@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.graphics.shapes.RoundedPolygon

@Composable
internal fun BrinkCollectionToolbar(
    title: String,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = BrinkSpacing.space50).semantics { heading() },
            style = MaterialTheme.typography.headlineSmallEmphasized)
        actions()
        if (onClose != null) ActionIcon(BrinkSymbols.Close, stringResource(R.string.brink_adaptive_close_sheet), onClick = onClose)
    }
}

@Composable
internal fun BrinkCollectionMenu(
    label: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box {
        BrinkMoreButton(label, enabled = enabled) { onExpandedChange(true) }
        BrinkMoreMenu(expanded, onDismissRequest = { onExpandedChange(false) }, content = content)
    }
}

@Composable
internal fun BrinkCollectionSearch(query: String, placeholder: String, requestFocus: Boolean,
    onFocusRequested: () -> Unit, onQuery: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    BrinkPageSearchField(query, placeholder, Modifier.focusRequester(requester), onQuery)
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            requester.requestFocus()
            onFocusRequested()
        }
    }
}

/**
 * [textInset] is how far, as a share of the tile's width, each side of the text stays from the tile edge. The soft
 * burst's inner points reach about a third of the way in, so a full-width line ("Nothing kept close yet") was cut
 * off at both ends; the cookies and the clover keep the plain padding.
 */
internal enum class BrinkLibraryCollection(
    val title: String, val icon: ImageVector, val shape: RoundedPolygon, val accent: Int, val textInset: Float = 0f,
) {
    Downloads("Downloads", BrinkSymbols.Download, MaterialShapes.Cookie4Sided, 2),
    Liked("Liked", BrinkSymbols.Favorite, MaterialShapes.SoftBurst, 3, textInset = .2f),
    Bookmarks("Bookmarks", BrinkSymbols.BookmarkBorder, MaterialShapes.Cookie9Sided, 0),
    History("History", BrinkSymbols.History, MaterialShapes.Clover4Leaf, 4),
}

/** Insets the content horizontally by [fraction] of the available width on each side, never below [minimum]. */
internal fun Modifier.brinkFractionalInset(fraction: Float, minimum: Dp): Modifier = layout { measurable, constraints ->
    val inset = maxOf((constraints.maxWidth * fraction).roundToInt(), minimum.roundToPx())
    val placeable = measurable.measure(constraints.offset(horizontal = -2 * inset))
    layout((placeable.width + 2 * inset).coerceIn(constraints.minWidth, constraints.maxWidth), placeable.height) {
        placeable.place(inset, 0)
    }
}

@Composable
internal fun BrinkCollectionTopBar(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Box(Modifier.fillMaxWidth().padding(top = LocalBrinkPageTopInset.current)) {
        // The title and Back stay reachable as artwork and results scroll beneath them.
        if (onBack != null) BrinkDetailTopBar(title, onBack, floating = true, actions = actions)
        else BrinkCollectionToolbar(title, onClose = null, modifier = Modifier.padding(horizontal = BrinkSpacing.space200), actions = actions)
    }
}

/**
 * [accent] is the collection's pastel and its ink, as on its Library card: it fills the shape behind the covers, the
 * category badge and the Up Next button, while Play keeps the artwork's saturated tint.
 */
@Composable
internal fun BrinkCollectionHero(
    title: String,
    category: String,
    summary: String,
    artwork: List<Episode>,
    icon: ImageVector,
    playLabel: String,
    enabled: Boolean,
    onPlay: (() -> Unit)?,
    onPlayLater: (() -> Unit)?,
    accent: Pair<Color, Color> = brinkPastelPair(0),
    /** iPhone's Up Next menu on the second button: Play next and Play last, plus Remove when any are queued. */
    upNext: BrinkCollectionUpNext? = null,
    /** Shown under the summary (iPhone "Up to 1h total" on a smart playlist with a time budget). */
    overline: String? = null,
) {
    // iPhone BrinkContentLayoutPolicy: at 560dp and wider the cover sits beside the title and controls.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 560.dp) Row(
            Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space200),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space300),
        ) {
            BrinkCollectionArtworkFan(artwork, icon, Modifier.weight(.42f).height(240.dp), accent)
            Column(Modifier.weight(.58f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkCollectionHeroText(title, category, summary, overline, icon, accent, Alignment.Start, TextAlign.Start)
                if (onPlay != null) BrinkCollectionHeroActions(artwork.firstOrNull(), playLabel, enabled, onPlay, onPlayLater, accent, upNext)
            }
        } else Column(
            Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        ) {
            BrinkCollectionArtworkFan(artwork, icon, Modifier.fillMaxWidth().height(240.dp), accent)
            BrinkCollectionHeroText(title, category, summary, overline, icon, accent, Alignment.CenterHorizontally, TextAlign.Center)
            if (onPlay != null) BrinkCollectionHeroActions(artwork.firstOrNull(), playLabel, enabled, onPlay, onPlayLater, accent, upNext)
        }
    }
}

/** The actions behind the hero's Up Next button. [remove] is null when none of the collection is queued. */
internal class BrinkCollectionUpNext(val playNext: () -> Unit, val playLast: () -> Unit, val remove: (() -> Unit)?)

@Composable
private fun BrinkCollectionHeroText(title: String, category: String, summary: String, overline: String?, icon: ImageVector,
    accent: Pair<Color, Color>, alignment: Alignment.Horizontal, textAlign: TextAlign) {
        Column(horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Surface(shape = CircleShape, color = accent.first, contentColor = accent.second) {
                Row(Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space75), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                    Icon(icon, null, Modifier.size(16.dp))
                    Text(category, style = MaterialTheme.typography.labelMediumEmphasized, textAlign = TextAlign.Center)
                }
            }
            Text(title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = textAlign)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign)
            if (overline != null) Text(overline, style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = textAlign)
        }
}

/** Play and Add to Up Next as one connected M3 Expressive group; the pressed button widens and its neighbour gives way. */
@Composable
private fun BrinkCollectionHeroActions(lead: Episode?, playLabel: String, enabled: Boolean, onPlay: () -> Unit,
    onPlayLater: (() -> Unit)?, accent: Pair<Color, Color>, upNext: BrinkCollectionUpNext? = null) {
    val feedback = LocalBrinkFeedback.current
    var upNextMenu by remember { mutableStateOf(false) }
    val upNextItems: @Composable () -> Unit = {
        if (upNext != null) BrinkMoreMenu(upNextMenu, { upNextMenu = false }) {
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) },
                leadingIcon = { Icon(BrinkSymbols.PlaylistPlay, null) }, onClick = { upNextMenu = false; upNext.playNext() })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) },
                leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) }, onClick = { upNextMenu = false; upNext.playLast() })
            upNext.remove?.let { remove ->
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_remove_from_up_next_357fcf)) },
                    leadingIcon = { Icon(BrinkSymbols.RemoveCircleOutline, null) }, onClick = { upNextMenu = false; remove() })
            }
        }
    }
    val surface = MaterialTheme.colorScheme.background
    val playFill = lead?.let {
        rememberEpisodePlayTint(it.artwork, brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists), surface)
    } ?: MaterialTheme.colorScheme.primary
    val playColors = ButtonDefaults.buttonColors(containerColor = playFill, contentColor = BrinkArtworkTones.ink(playFill))
    val laterColors = ButtonDefaults.filledTonalButtonColors(containerColor = accent.first, contentColor = accent.second)
    val sources = remember { List(2) { MutableInteractionSource() } }
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects
    val pressed by sources[0].collectIsPressedAsState()
    val laterLabel = stringResource(R.string.brink_ui_add_to_queue_34b25c)
    val play = { feedback(BrinkHaptic.Press); onPlay() }
    val later = { feedback(BrinkHaptic.Press); if (upNext != null) upNextMenu = true else onPlayLater?.invoke(); Unit }
    val height = ButtonDefaults.MediumContainerHeight
    if (onPlayLater == null || LocalDensity.current.fontScale >= 1.4f) {
        // Large text stacks the two buttons at full width, so neither label is cut short.
        val shape = rememberBrinkPlayPauseShape(playing = false, pressed, height)
        Button(onClick = play, enabled = enabled,
            modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = height),
            colors = playColors, shapes = ButtonDefaults.shapes(shape = shape, pressedShape = shape),
            interactionSource = sources[0]) {
            Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(playLabel, style = MaterialTheme.typography.labelLargeEmphasized)
        }
        if (onPlayLater != null) Box {
            FilledTonalButton(onClick = later, enabled = enabled,
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = height),
                colors = laterColors, shapes = ButtonDefaults.shapesFor(height), interactionSource = sources[1]) {
                Icon(BrinkSymbols.PlaylistAdd, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(laterLabel, style = MaterialTheme.typography.labelLargeEmphasized)
            }
            upNextItems()
        }
        return
    }
    // Small-button padding leaves room for a one-line label in each half of a 360 dp phone; long translations shrink.
    val padding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MinHeight, hasStartIcon = true)
    val labelStyle = MaterialTheme.typography.labelLargeEmphasized
    val fit = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = labelStyle.fontSize, stepSize = .5.sp)
    if (upNext != null) {
        val chevronRotation by animateFloatAsState(
            targetValue = if (upNextMenu) 180f else 0f,
            animationSpec = if (animateWidths) MaterialTheme.motionScheme.fastSpatialSpec() else snap(),
            label = "Up next split chevron",
        )
        SplitButtonLayout(
            modifier = Modifier.widthIn(max = 440.dp),
            leadingButton = {
                SplitButtonDefaults.LeadingButton(
                    onClick = play,
                    enabled = enabled,
                    colors = playColors,
                    shapes = SplitButtonDefaults.leadingButtonShapesFor(height),
                    contentPadding = padding,
                ) {
                    Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(playLabel, style = labelStyle, maxLines = 1, autoSize = fit, overflow = TextOverflow.Ellipsis)
                }
            },
            trailingButton = {
                Box {
                    SplitButtonDefaults.TrailingButton(
                        checked = upNextMenu,
                        onCheckedChange = { feedback(BrinkHaptic.Press); upNextMenu = it },
                        enabled = enabled,
                        colors = laterColors,
                        shapes = SplitButtonDefaults.trailingButtonShapesFor(height),
                    ) {
                        Icon(
                            BrinkSymbols.KeyboardArrowDown,
                            laterLabel,
                            Modifier.size(SplitButtonDefaults.TrailingIconSize)
                                .graphicsLayer { rotationZ = chevronRotation },
                        )
                    }
                    upNextItems()
                }
            },
        )
        return
    }
    ButtonGroup(
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it, enabled = enabled) },
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        customItem(buttonGroupContent = {
            val shape = rememberBrinkConnectedPlayPauseShape(playing = false, pressed, height)
            Button(onClick = play, enabled = enabled, colors = playColors, contentPadding = padding,
                shapes = ButtonDefaults.shapes(shape = shape, pressedShape = shape), interactionSource = sources[0],
                modifier = Modifier.weight(1f).heightIn(min = height)
                    .then(if (animateWidths) Modifier.animateWidth(sources[0], 4.dp) else Modifier)) {
                Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(playLabel, style = labelStyle, maxLines = 1, autoSize = fit, overflow = TextOverflow.Ellipsis)
            }
        }, menuContent = { menu ->
            BrinkMoreItem(text = { Text(playLabel) }, enabled = enabled, onClick = { menu.dismiss(); play() })
        })
        customItem(buttonGroupContent = {
            Box(Modifier.weight(1f).then(if (animateWidths) Modifier.animateWidth(sources[1], 4.dp) else Modifier)) {
                FilledTonalButton(onClick = later, enabled = enabled, colors = laterColors, contentPadding = padding,
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape), interactionSource = sources[1],
                    modifier = Modifier.fillMaxWidth().heightIn(min = height)) {
                    Icon(BrinkSymbols.PlaylistAdd, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(laterLabel, style = labelStyle, maxLines = 1, autoSize = fit, overflow = TextOverflow.Ellipsis)
                }
                upNextItems()
            }
        }, menuContent = { menu ->
            BrinkMoreItem(text = { Text(laterLabel) }, enabled = enabled, onClick = { menu.dismiss(); later() })
        })
    }
}

@Composable
private fun BrinkCollectionArtworkFan(episodes: List<Episode>, icon: ImageVector, modifier: Modifier,
    accent: Pair<Color, Color>) {
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val artworkFor = LocalBrinkEpisodeArtwork.current
    val artwork = remember(episodes, decorative, artworkFor) {
        episodes.asSequence().map { it.artwork to artworkFor(it, BrinkArtworkSurface.Lists) }
            .filter { (drawable, url) -> drawable != 0 || url.isNotBlank() }
            .distinct().take(if (decorative) 3 else 1).toList()
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val diameter = minOf(maxWidth, maxHeight)
        val tile = diameter * .62f
        val corner = tile * .14f
        val decodeSize = with(LocalDensity.current) { tile.roundToPx().coerceIn(1, if (decorative) 384 else 224) }
        BrinkShapedBadge(MaterialShapes.Cookie9Sided, accent.first, size = diameter) {}
        // Paint the lead cover last. Missing covers use tonal sheets, including on low-memory devices.
        for (index in 2 downTo 0) {
            val transform = when (index) {
                2 -> Modifier.offset(x = -tile * .23f, y = -tile * .04f).rotate(-12f)
                1 -> Modifier.offset(x = tile * .23f, y = -tile * .04f).rotate(12f)
                else -> Modifier.offset(y = tile * .06f)
            }
            val cover = artwork.getOrNull(index)
            if (cover != null) {
                Cover(cover.first, transform, size = tile, artworkUrl = cover.second,
                    cornerRadius = corner, decodeSizePx = decodeSize, sampleColorsFromImage = index == 0)
            } else {
                val fill = androidx.compose.ui.graphics.lerp(accent.first, accent.second, index * .15f)
                Surface(transform.size(tile), shape = androidx.compose.foundation.shape.RoundedCornerShape(corner),
                    color = if (index == 0) MaterialTheme.colorScheme.surfaceContainerHigh else fill) {
                    if (index == 0) Box(contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(tile * .42f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkCollectionEpisodeCard(content: @Composable () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}
