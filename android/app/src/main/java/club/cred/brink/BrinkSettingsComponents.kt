@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val LocalBrinkSettingsAccents = compositionLocalOf { false }

/** Small native settings vocabulary shared by immediate show settings and the playback draft. */
@Composable
internal fun BrinkSettingsSection(title: String, subtitle: String? = null, bottomSpacing: Dp = BrinkSpacing.gutter,
    content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = bottomSpacing), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Column(Modifier.padding(horizontal = BrinkSpacing.small), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
            if (LocalBrinkSettingsAccents.current) {
                val (fill, ink) = brinkPastelPair(title.hashCode())
                Surface(shape = MaterialTheme.shapes.medium, color = fill, contentColor = ink) {
                    Text(brinkUiLabel(title), Modifier.padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.small).semantics { heading() },
                        style = MaterialTheme.typography.titleMediumEmphasized)
                }
            } else Text(brinkUiLabel(title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) Text(brinkUiLabel(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Expressive segmented group: each row is its own rounded segment with a 2dp seam.
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun BrinkSettingsSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(brinkUiLabel(title)) },
        supportingContent = if (subtitle.isNotBlank()) ({ Text(brinkUiLabel(subtitle)) }) else null, enabled = enabled,
        modifier = Modifier.heightIn(min = 64.dp).semantics {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        },
        onClick = { feedback(if (checked) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); change(!checked) },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@Composable
internal fun <T> BrinkSettingsChoice(title: String, selected: T, options: List<T>, label: (T) -> String,
    enabled: Boolean = true, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box(Modifier.fillMaxWidth()) {
        ListItem(content = { Text(brinkUiLabel(title)) }, supportingContent = { Text(brinkUiLabel(label(selected))) },
            trailingContent = { Icon(Icons.Default.ArrowDropDown, null) }, enabled = enabled,
            modifier = Modifier.heightIn(min = 64.dp),
            onClick = { feedback(BrinkHaptic.Press); expanded = true },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        DropdownMenu(expanded && enabled, { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            options.forEach { option -> DropdownMenuItem(text = { Text(brinkUiLabel(label(option))) }, enabled = enabled,
                trailingIcon = { if (selected == option) Icon(Icons.Default.Check, null) },
                onClick = {
                    expanded = false
                    if (selected != option) {
                        feedback(BrinkHaptic.Selection)
                        change(option)
                    }
                }) }
        }
    }
}

/** Dragging changes only presentation; persist a speed once on release rather than every tick. */
@Composable
internal fun BrinkSettingsSpeed(value: Float, enabled: Boolean, change: (Float) -> Unit) {
    var displayed by remember(value) { mutableFloatStateOf(value) }
    val label = stringResource(R.string.brink_ui_playback_speed_afec2b)
    val feedback = LocalBrinkFeedback.current
    val presets = remember { listOf(1f, 1.5f, 2f) }
    Column(Modifier.fillMaxWidth().padding(BrinkSpacing.large)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(brinkPlaybackSpeedLabel(displayed), style = MaterialTheme.typography.headlineSmallEmphasized)
        }
        Slider(
            value = displayed,
            onValueChange = { displayed = (it * 10).roundToInt() / 10f },
            onValueChangeFinished = {
                if (enabled && displayed != value) {
                    feedback(BrinkHaptic.Selection)
                    change(displayed)
                }
            },
            enabled = enabled,
            valueRange = .5f..5f,
            steps = 44,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
        Spacer(Modifier.height(BrinkSpacing.small))
        BrinkPlayerSettingsSegments(
            presets.map(::brinkPlaybackSpeedLabel),
            selected = presets.indexOf(displayed),
            enabled = { enabled },
            onSelect = { displayed = presets[it]; change(displayed) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun BrinkSettingsAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(brinkUiLabel(title)) },
        supportingContent = if (subtitle.isBlank()) null else ({ Text(brinkUiLabel(subtitle)) }),
        leadingContent = { BrinkShapedIcon(icon, MaterialShapes.Circle, MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer, size = 40.dp) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }, enabled = enabled,
        modifier = Modifier.heightIn(min = if (subtitle.isBlank()) 56.dp else 72.dp),
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}
