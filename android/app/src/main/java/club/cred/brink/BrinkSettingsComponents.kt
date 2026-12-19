@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.roundToInt

internal val LocalBrinkSettingsAccents = compositionLocalOf { false }

/** Headings stay on the page. Reserve filled tags for values and state. */
@Composable
internal fun BrinkSettingsHeading(title: String, subtitle: String? = null, icon: ImageVector? = null) {
    val detailed = LocalBrinkSettingsAccents.current || icon != null
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space100),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            if (icon != null) {
                val (fill, ink) = brinkPastelPair(icon.name.hashCode())
                BrinkShapedIcon(icon, MaterialShapes.Cookie9Sided, fill, ink, size = 40.dp)
            }
            Text(title, Modifier.semantics { heading() },
                style = if (detailed) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface)
        }
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun BrinkSettingsTag(value: String, highlighted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val (fill, ink) = if (highlighted) brinkPastelPair(0) else colors.surfaceContainerHighest to colors.onSurface
    Text(value, Modifier.background(fill, MaterialTheme.shapes.small)
        .padding(horizontal = BrinkSpacing.space125, vertical = BrinkSpacing.space50),
        style = MaterialTheme.typography.labelLarge, color = ink)
}

@Composable
internal fun BrinkSettingsSection(title: String, subtitle: String? = null, bottomSpacing: Dp = BrinkSpacing.space300,
    nativeSegments: Boolean = false, literal: Boolean = false, icon: ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = bottomSpacing), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        BrinkSettingsHeading(if (literal) title else brinkUiLabel(title),
            subtitle?.let { if (literal) it else brinkUiLabel(it) }, icon)
        if (nativeSegments) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), content = content)
        else BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun BrinkSettingsSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    BrinkSettingsSwitchRow(title, subtitle, checked, enabled, leading = null, literal = false, change = change)
}

/** [literal]: the title is a name (a playlist, a show) shown as written, never through brinkUiLabel. */
@Composable
internal fun BrinkSettingsSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean, literal: Boolean,
    change: (Boolean) -> Unit) {
    BrinkSettingsSwitchRow(title, subtitle, checked, enabled, leading = null, literal = literal, change = change)
}

/** A switch row led by a shaped glyph; its thumb carries a check while on, as M3 Expressive switches do. */
@Composable
internal fun BrinkSettingsSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean,
    leading: @Composable () -> Unit, change: (Boolean) -> Unit) {
    BrinkSettingsSwitchRow(title, subtitle, checked, enabled, leading, literal = false, change = change)
}

@Composable
private fun BrinkSettingsSwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean,
    leading: (@Composable () -> Unit)?, literal: Boolean, change: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(verticalAlignment = Alignment.CenterVertically, content = { Text(if (literal) title else brinkUiLabel(title), style = MaterialTheme.typography.titleMedium) },
        supportingContent = if (subtitle.isNotBlank()) ({ Text(if (literal) subtitle else brinkUiLabel(subtitle)) }) else null, enabled = enabled,
        leadingContent = leading,
        modifier = Modifier.heightIn(min = 76.dp).brinkSettingsTarget(title).semantics {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        },
        onClick = { feedback(if (checked) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); change(!checked) },
        trailingContent = {
            Switch(checked, onCheckedChange = null, enabled = enabled, thumbContent = if (checked) ({
                Icon(BrinkSymbols.Check, null, Modifier.size(SwitchDefaults.IconSize))
            }) else null)
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@Composable
internal fun <T> BrinkSettingsChoice(title: String, selected: T, options: List<T>, label: (T) -> String,
    enabled: Boolean = true, literalTitle: Boolean = false, leading: (@Composable () -> Unit)? = null,
    description: String? = null, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box(Modifier.fillMaxWidth()) {
        // A show title is shown as written, even when it matches a translated label such as "News".
        ListItem(verticalAlignment = Alignment.CenterVertically, content = { Text(if (literalTitle) title else brinkUiLabel(title), style = MaterialTheme.typography.titleMedium) },
            supportingContent = {
                Column(Modifier.padding(top = BrinkSpacing.space50), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    if (!description.isNullOrBlank()) Text(description, style = MaterialTheme.typography.bodyMedium)
                    BrinkSettingsTag(brinkUiLabel(label(selected)), highlighted = enabled && LocalBrinkSettingsAccents.current)
                }
            },
            trailingContent = { Icon(BrinkSymbols.ArrowDropDown, null) }, enabled = enabled, leadingContent = leading,
            modifier = Modifier.heightIn(min = 76.dp).brinkSettingsTarget(title),
            onClick = { feedback(BrinkHaptic.Press); expanded = true },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        DropdownMenuPopup(expanded && enabled && options.isNotEmpty(), { expanded = false }) {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                    options.forEachIndexed { index, option ->
                        SelectableDropdownMenuItem(
                            selected = selected == option,
                            text = { Text(brinkUiLabel(label(option))) },
                            shapes = MenuDefaults.itemShape(index, options.size),
                            enabled = enabled,
                            selectedLeadingIcon = { Icon(BrinkSymbols.Check, null, Modifier.size(MenuDefaults.LeadingIconSize)) },
                            onClick = {
                                expanded = false
                                if (selected != option) {
                                    feedback(BrinkHaptic.Selection)
                                    change(option)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Dragging changes only presentation; persist a speed once on release rather than every tick. */
@Composable
internal fun BrinkSettingsSpeed(value: Float, enabled: Boolean, leading: (@Composable () -> Unit)? = null, change: (Float) -> Unit) {
    val label = stringResource(R.string.brink_ui_playback_speed_afec2b)
    val presets = remember { listOf(1f, 1.2f, 1.5f, 1.8f, 2f) }
    val presetLabels = remember { presets.map(::brinkPlaybackSpeedLabel) }
    val initialPage = BrinkSpeedScale.index(value)
    val ruler = remember(value, enabled) {
        PagerState(currentPage = initialPage) { BrinkSpeedScale.count }
    }
    val displayed = if (ruler.currentPage == initialPage) value else BrinkSpeedScale.speed(ruler.currentPage)
    val speedLabel = brinkPlaybackSpeedLabel(displayed)
    Column(Modifier.fillMaxWidth().brinkSettingsTarget(label).padding(BrinkSpacing.space200)) {
        BrinkSettingsValueHeader(label, speedLabel, MaterialTheme.typography.headlineSmallEmphasized, leading)
        BrinkSpeedRuler(ruler, label, speedLabel, enabled, change)
        Spacer(Modifier.height(BrinkSpacing.space50))
        BrinkPlayerSettingsSegments(
            presetLabels,
            selected = presets.indexOf(displayed),
            enabled = { enabled },
            onSelect = { change(presets[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A control's name with its live value set large beside it, after an optional shaped glyph. */
@Composable
internal fun BrinkSettingsValueHeader(title: String, value: String, valueStyle: TextStyle,
    leading: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        leading?.invoke()
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(value, style = valueStyle)
            }
        } else {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(value, style = valueStyle, maxLines = 1)
        }
    }
}

/**
 * A library shape behind a settings glyph. Pastel on the accented settings surfaces, neutral elsewhere.
 * [turn] rotates only the shape, so a stepped control can wind it as its value moves.
 */
@Composable
internal fun BrinkSettingsGlyph(polygon: RoundedPolygon, accent: Int, turn: Float = 0f, content: @Composable () -> Unit) {
    val (fill, ink) = if (LocalBrinkSettingsAccents.current) brinkPastelPair(accent)
        else MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    val rotation by animateFloatAsState(if (animate) turn else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Glyph turn")
    val shape = polygon.toShape()
    Box(Modifier.size(40.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().graphicsLayer { rotationZ = rotation }.background(fill, shape))
        CompositionLocalProvider(LocalContentColor provides ink) { content() }
    }
}

@Composable
internal fun BrinkSettingsGlyph(icon: ImageVector, polygon: RoundedPolygon, accent: Int, turn: Float = 0f) {
    BrinkSettingsGlyph(polygon, accent, turn) { Icon(icon, null, Modifier.size(20.dp)) }
}

/**
 * A short ordered choice (trim level, skip interval) as a stepped M3 Expressive slider. Dragging moves the handle
 * with a tick per stop; the choice is kept once, on release. [leading] receives the option under the handle.
 */
@Composable
internal fun <T> BrinkSettingsStepSlider(title: String, selected: T, options: List<T>, label: (T) -> String,
    enabled: Boolean, labelEveryStop: Boolean = options.size <= 5, leading: (@Composable (T) -> Unit)? = null,
    allow: (T) -> Boolean = { true }, change: (T) -> Unit) {
    if (options.isEmpty()) return
    val feedback = LocalBrinkFeedback.current
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val slider = remember(selectedIndex, options.size) {
        SliderState(selectedIndex.toFloat(), (options.size - 2).coerceAtLeast(0), 0f..options.lastIndex.coerceAtLeast(1).toFloat())
    }
    val index = slider.value.roundToInt().coerceIn(0, options.lastIndex)
    val labels = options.map { brinkUiLabel(label(it)) }
    val value = labels[index]
    Column(Modifier.fillMaxWidth().brinkSettingsTarget(title).padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        BrinkSettingsValueHeader(title, value, MaterialTheme.typography.titleLargeEmphasized,
            leading?.let { glyph -> { glyph(options[index]) } })
        if (options.size < 2) return@Column
        Slider(
            state = slider,
            onValueChange = { next ->
                if (next.roundToInt() != slider.value.roundToInt()) feedback(BrinkHaptic.SliderTick)
                slider.value = next
            },
            onValueChangeFinished = {
                val chosen = options[slider.value.roundToInt().coerceIn(0, options.lastIndex)]
                // A refused stop (a locked Brink+ option) springs back to the current one.
                if (enabled && chosen != selected) { if (allow(chosen)) change(chosen) else slider.value = selectedIndex.toFloat() }
            },
            enabled = enabled,
            // Plain values only: a state read inside semantics crashes recycled list rows (see BrinkUpNext).
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title
                stateDescription = value
            },
        )
        val stops = if (labelEveryStop) labels.indices.toList() else listOf(0, options.lastIndex)
        BrinkSliderStopLabels(stops.map { labels[it] }, stops.map { it / options.lastIndex.toFloat() },
            selected = stops.indexOf(index))
    }
}

/** Stop names under a slider, each centred on its stop and kept inside the track and clear of its neighbours. */
@Composable
private fun BrinkSliderStopLabels(labels: List<String>, fractions: List<Float>, selected: Int) {
    val colors = MaterialTheme.colorScheme
    Layout(content = {
        labels.forEachIndexed { index, text ->
            Text(text, style = if (index == selected) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
                color = if (index == selected) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = BrinkSpacing.space50.roundToPx()
        // Edge labels sit inside the track, so a middle label may use two thirds of the distance between stops.
        val slot = if (labels.size > 2) 2 * width / (3 * (labels.size - 1)) - gap else width / 2 - gap
        val placeables = measurables.map { it.measure(Constraints(maxWidth = slot.coerceAtLeast(0))) }
        layout(width, placeables.maxOfOrNull { it.height } ?: 0) {
            placeables.forEachIndexed { index, placeable ->
                val center = (fractions[index] * width).roundToInt()
                placeable.placeRelative((center - placeable.width / 2).coerceIn(0, (width - placeable.width).coerceAtLeast(0)), 0)
            }
        }
    }
}

@Composable
internal fun BrinkSettingsAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true, onClick: () -> Unit) = BrinkSettingsActionRow(title, subtitle, icon, enabled, literal = false, onClick)

/** [literal]: names (shows, folders, playlists, speakers, the user's own name and email) are shown as written. */
@Composable
internal fun BrinkSettingsAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true, literal: Boolean, onClick: () -> Unit) = BrinkSettingsActionRow(title, subtitle, icon, enabled, literal, onClick)

@Composable
private fun BrinkSettingsActionRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean, literal: Boolean, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(verticalAlignment = Alignment.CenterVertically, content = { Text(if (literal) title else brinkUiLabel(title), style = MaterialTheme.typography.titleMedium) },
        supportingContent = if (subtitle.isBlank()) null else ({ Text(if (literal) subtitle else brinkUiLabel(subtitle)) }),
        leadingContent = { BrinkShapedIcon(icon, MaterialShapes.Circle, MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer, size = 40.dp) },
        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) }, enabled = enabled,
        modifier = Modifier.heightIn(min = if (subtitle.isBlank()) 64.dp else 80.dp).brinkSettingsTarget(title),
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** Full-width destination shared by Profile shortcuts and the Settings index. */
@Composable
internal fun BrinkSettingsDestination(
    title: String, summary: String, icon: ImageVector, accent: Int, shapes: ListItemShapes,
    selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val (fill, ink) = brinkPastelPair(accent)
    val shape = when (accent) {
        0 -> MaterialShapes.Cookie9Sided
        1 -> MaterialShapes.Gem
        2 -> MaterialShapes.Cookie4Sided
        3 -> MaterialShapes.Cookie6Sided
        else -> MaterialShapes.Circle
    }
    SegmentedListItem(
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        enabled = enabled,
        selected = selected,
        shapes = shapes,
        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).brinkSettingsTarget(title),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { BrinkShapedIcon(icon, shape, fill, ink, size = 48.dp) },
        content = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
        supportingContent = {
            Text(summary, Modifier.padding(top = BrinkSpacing.space50), style = MaterialTheme.typography.bodyMedium)
        },
        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
