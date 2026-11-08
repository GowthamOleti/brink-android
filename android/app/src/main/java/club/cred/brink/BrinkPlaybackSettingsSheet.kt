@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Presentation-only draft; applying never reads whichever episode happens to be current later. */
private data class PlaybackSheetDraft(
    val global: BrinkPlaybackSettings,
    val showSpeed: Float,
    val showTrim: BrinkTrimMode,
    val showBoost: Boolean,
    val useShow: Boolean,
    val skipBack: Int,
    val skipForward: Int,
    val skipIntro: Int,
    val skipOutro: Int,
    val resumeRewind: Boolean,
    val customSkip: Boolean,
)
private val playbackDraftSaver = Saver<PlaybackSheetDraft, ArrayList<Any>>(
    save = { d -> arrayListOf(d.global.speed, d.global.trimMode.name, d.global.volumeBoost,
        d.global.headphonePrevious.name, d.global.headphoneNext.name, d.global.bookmarkConfirmationSound,
        d.showSpeed, d.showTrim.name, d.showBoost, d.useShow, d.skipBack, d.skipForward, d.skipIntro, d.skipOutro, d.resumeRewind, d.global.skipBackSeconds, d.global.skipForwardSeconds, d.customSkip) },
    restore = { values -> PlaybackSheetDraft(
        BrinkPlaybackSettings(speed = values[0] as Float, trimMode = BrinkTrimMode.valueOf(values[1] as String), volumeBoost = values[2] as Boolean,
            headphonePrevious = BrinkHeadphoneAction.valueOf(values[3] as String), headphoneNext = BrinkHeadphoneAction.valueOf(values[4] as String), bookmarkConfirmationSound = values[5] as Boolean, skipBackSeconds = values.getOrNull(15) as? Int ?: 30, skipForwardSeconds = values.getOrNull(16) as? Int ?: 30),
        values[6] as Float, BrinkTrimMode.valueOf(values[7] as String), values[8] as Boolean, values[9] as Boolean,
        values[10] as Int, values[11] as Int, values[12] as Int, values[13] as Int, values[14] as Boolean, values.getOrNull(17) as? Boolean ?: false,
    ) },
)

@Composable
internal fun BrinkPlaybackSettingsSheet(global: BrinkPlaybackSettings, showId: String?, showTitle: String?,
    showPreferences: BrinkShowPreferences?, enabled: Boolean = true,
    onApply: (BrinkPlaybackSettings, String?, BrinkShowPreferences?) -> Unit, onDismiss: () -> Unit) {
    val originalShow = remember(showId) { showPreferences }
    var draft by rememberSaveable(showId, stateSaver = playbackDraftSaver) {
        val show = showPreferences ?: BrinkShowPreferences()
        mutableStateOf(PlaybackSheetDraft(global,
            if (show.customPlayback) show.speed else global.speed,
            if (show.customPlayback) show.effectiveTrimMode else global.trimMode,
            if (show.customPlayback) show.volumeBoost else global.volumeBoost,
            show.customPlayback && showId != null,
            if (show.hasCustomSkipIntervals) show.skipBackSeconds else global.skipBackSeconds,
            if (show.hasCustomSkipIntervals) show.skipForwardSeconds else global.skipForwardSeconds,
            show.skipIntroSeconds, show.skipOutroSeconds, show.resumeRewind, show.hasCustomSkipIntervals))
    }
    var committing by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val speed = if (draft.useShow) draft.showSpeed else draft.global.speed
    val trim = if (draft.useShow) draft.showTrim else draft.global.trimMode
    val boosted = if (draft.useShow) draft.showBoost else draft.global.volumeBoost
    val canEdit = enabled && !committing
    fun changeSpeed(value: Float) {
        val normalized = (value.coerceIn(.5f, 5f) * 10).roundToInt() / 10f
        draft = if (draft.useShow) draft.copy(showSpeed = normalized) else draft.copy(global = draft.global.copy(speed = normalized))
    }
    BrinkPlaybackModalSheet("Playback settings", onDismiss) { dismiss ->
        item {
            if (showId != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrinkSelectionChip(selected = !draft.useShow, onClick = { feedback(BrinkHaptic.Selection); draft = draft.copy(useShow = false) },
                        enabled = canEdit, label = { Text("All podcasts") })
                    BrinkSelectionChip(selected = draft.useShow, onClick = { feedback(BrinkHaptic.Selection); draft = draft.copy(useShow = true) },
                        enabled = canEdit, label = { Text("This show") })
                }
                Text(if (draft.useShow) showTitle ?: "This show" else "Defaults for shows without custom playback effects",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
            }
            Text("Playback speed", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.Remove, "Decrease playback speed", canEdit && speed > .5f) { feedback(BrinkHaptic.Selection); changeSpeed(speed - .1f) },
                    BrinkIconAction(Icons.Default.Speed, "Cycle playback speed, currently ${brinkPlaybackSpeedLabel(speed)}", canEdit) {
                        feedback(BrinkHaptic.Selection); changeSpeed(when { kotlin.math.abs(speed - 1f) < .01f -> 1.5f; kotlin.math.abs(speed - 1.5f) < .01f -> 2f; else -> 1f })
                    },
                    BrinkIconAction(Icons.Default.Add, "Increase playback speed", canEdit && speed < 5f) { feedback(BrinkHaptic.Selection); changeSpeed(speed + .1f) },
                ))
            }
            Text(brinkPlaybackSpeedLabel(speed), style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            Slider(value = speed.coerceIn(.5f, 5f), onValueChange = ::changeSpeed, valueRange = .5f..5f, steps = 44,
                enabled = canEdit, modifier = Modifier.semantics { contentDescription = "Playback speed, ${brinkPlaybackSpeedLabel(speed)}" })
        }
        item {
            Text("Trim silence", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrinkTrimMode.entries.forEach { choice -> BrinkSelectionChip(selected = trim == choice,
                    onClick = {
                        feedback(BrinkHaptic.Selection)
                        draft = if (draft.useShow) draft.copy(showTrim = choice) else draft.copy(global = draft.global.copy(trimMode = choice))
                    }, enabled = canEdit, label = { Text(brinkTrimModeLabel(choice)) }) }
            }
            Text("Higher levels shorten more pauses. Speech stays at your chosen playback speed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrinkPlaybackSwitch("Voice boost", "Make quieter voices easier to hear", boosted, canEdit) { value ->
                draft = if (draft.useShow) draft.copy(showBoost = value) else draft.copy(global = draft.global.copy(volumeBoost = value))
            }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
            Text("Skip controls", style = MaterialTheme.typography.titleMedium)
            val intervals = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
            if (draft.useShow) BrinkPlaybackSwitch("Use app skip intervals", "Use the defaults set in All podcasts", !draft.customSkip, canEdit) { useDefaults ->
                draft = draft.copy(customSkip = !useDefaults,
                    skipBack = if (useDefaults) 30 else draft.global.skipBackSeconds,
                    skipForward = if (useDefaults) 30 else draft.global.skipForwardSeconds)
            }
            val customInterval = !draft.useShow || draft.customSkip
            val back = if (draft.useShow && draft.customSkip) draft.skipBack else draft.global.skipBackSeconds
            val forward = if (draft.useShow && draft.customSkip) draft.skipForward else draft.global.skipForwardSeconds
            BrinkPlaybackChoice("Skip back", back, intervals, { "$it seconds" }, canEdit && customInterval) {
                draft = if (draft.useShow) draft.copy(skipBack = it, customSkip = true) else draft.copy(global = draft.global.copy(skipBackSeconds = it))
            }
            BrinkPlaybackChoice("Skip forward", forward, intervals, { "$it seconds" }, canEdit && customInterval) {
                draft = if (draft.useShow) draft.copy(skipForward = it, customSkip = true) else draft.copy(global = draft.global.copy(skipForwardSeconds = it))
            }
        }
        if (showId != null) item {
            Text("This show’s playback", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            val endings = listOf(0, 15, 30, 45, 60, 90, 120, 180, 300, 600)
            BrinkPlaybackChoice("Skip intro", draft.skipIntro, endings, { if (it == 0) "Off" else "$it seconds" }, canEdit) { draft = draft.copy(skipIntro = it) }
            BrinkPlaybackChoice("Skip outro", draft.skipOutro, endings, { if (it == 0) "Off" else "$it seconds" }, canEdit) { draft = draft.copy(skipOutro = it) }
            BrinkPlaybackSwitch("Resume rewind", "Rewind 5 seconds after a pause longer than 30 seconds", draft.resumeRewind, canEdit) { draft = draft.copy(resumeRewind = it) }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
            Text("Headphone controls", style = MaterialTheme.typography.titleMedium)
            Text("Applies to headphone and Bluetooth previous/next track commands for every show.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrinkPlaybackChoice("Previous action", draft.global.headphonePrevious, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, canEdit) {
                draft = draft.copy(global = draft.global.copy(headphonePrevious = it))
            }
            BrinkPlaybackChoice("Next action", draft.global.headphoneNext, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, canEdit) {
                draft = draft.copy(global = draft.global.copy(headphoneNext = it))
            }
            if (draft.global.headphonePrevious == BrinkHeadphoneAction.AddBookmark || draft.global.headphoneNext == BrinkHeadphoneAction.AddBookmark)
                BrinkPlaybackSwitch("Bookmark confirmation sound", "Hear a short sound when a headphone command saves a bookmark",
                    draft.global.bookmarkConfirmationSound, canEdit) { draft = draft.copy(global = draft.global.copy(bookmarkConfirmationSound = it)) }
        }
        item {
            if (!enabled) Text("Playback settings are unavailable while your library is loading or restoring.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                clickableItem(onClick = dismiss, label = "Cancel", icon = { Icon(Icons.Default.Close, null) }, weight = 1f)
                clickableItem(onClick = {
                    if (!committing) {
                        committing = true
                        feedback(BrinkHaptic.Confirm)
                        val updatedShow = originalShow?.copy(customPlayback = draft.useShow, speed = draft.showSpeed,
                            trimMode = draft.showTrim, skipSilence = draft.showTrim != BrinkTrimMode.Off, volumeBoost = draft.showBoost,
                            customSkipIntervals = draft.customSkip,
                            skipBackSeconds = if (draft.customSkip) draft.skipBack else 30, skipForwardSeconds = if (draft.customSkip) draft.skipForward else 30,
                            skipIntroSeconds = draft.skipIntro, skipOutroSeconds = draft.skipOutro, resumeRewind = draft.resumeRewind)
                        onApply(draft.global, showId, updatedShow)
                        dismiss()
                    }
                }, label = "Apply", icon = { Icon(Icons.Default.Check, null) }, enabled = canEdit, weight = 1f)
            }
        }
    }
}

@Composable
internal fun BrinkPlaybackModalSheet(title: String, onDismiss: () -> Unit, content: LazyListScope.(dismiss: () -> Unit) -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val dismiss: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch { sheetState.hide(); onDismiss() }
        }
    }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxHeight = with(LocalDensity.current) { windowHeight.toDp() * .88f }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = BrinkElevation.level1) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                FilledTonalIconButton(onClick = dismiss, enabled = !closing, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, "Close $title") }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                contentPadding = PaddingValues(start = BrinkSpacing.gutter, end = BrinkSpacing.gutter, top = 16.dp, bottom = 32.dp), content = { content(dismiss) })
        }
    }
}

@Composable
internal fun BrinkPlaybackSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(title) }, supportingContent = { Text(subtitle) }, enabled = enabled,
        onClick = { feedback(if (checked) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); change(!checked) },
        trailingContent = { Switch(checked, { feedback(if (it) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); change(it) }, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
}

@Composable
internal fun <T> BrinkPlaybackChoice(title: String, selected: T, choices: List<T>, label: (T) -> String,
    enabled: Boolean = true, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box {
        ListItem(content = { Text(title) }, trailingContent = { Text(label(selected), color = MaterialTheme.colorScheme.onSurfaceVariant) },
            enabled = enabled, onClick = { feedback(BrinkHaptic.Press); expanded = true },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { choice -> DropdownMenuItem(text = { Text(label(choice)) }, enabled = enabled,
                trailingIcon = { if (choice == selected) Icon(Icons.Default.Check, null) },
                onClick = { feedback(BrinkHaptic.Selection); change(choice); expanded = false }) }
        }
    }
}
internal fun brinkTrimModeLabel(mode: BrinkTrimMode): String = when (mode) {
    BrinkTrimMode.Off -> "Off"; BrinkTrimMode.Mild -> "Mild"; BrinkTrimMode.Medium -> "Medium"; BrinkTrimMode.Maximum -> "Maximum"
}
internal fun brinkHeadphoneActionLabel(action: BrinkHeadphoneAction): String = when (action) {
    BrinkHeadphoneAction.SkipBack -> "Skip back"; BrinkHeadphoneAction.SkipForward -> "Skip forward"; BrinkHeadphoneAction.AddBookmark -> "Add bookmark"
}
internal fun brinkPlaybackSpeedLabel(speed: Float): String = String.format(Locale.ROOT, if (kotlin.math.abs(speed * 10 - (speed * 10).roundToInt()) < .01f) "%.1f×" else "%.2f×", speed)
