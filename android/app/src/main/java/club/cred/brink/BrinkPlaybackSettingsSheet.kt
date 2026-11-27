@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import java.util.Locale
import kotlin.math.roundToInt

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
        d.showSpeed, d.showTrim.name, d.showBoost, d.useShow, d.skipBack, d.skipForward, d.skipIntro, d.skipOutro, d.resumeRewind, d.global.skipBackSeconds, d.global.skipForwardSeconds, d.customSkip, d.global.keepScreenAwake, d.global.autoOpenPlayer, d.global.adjustRemainingTime, d.global.episodeRowDefault.name, d.global.queueSwipeDefault.name, d.global.upNextTapToPlay,
        d.global.intelligentResumption, d.global.prioritizeSeekAccuracy, d.global.playOverNotifications.name, d.global.autoPlayOnEmpty,
        d.global.autoFollowOnPlay, d.global.cacheWholeEpisode, d.global.upNextShuffle,
        d.global.mediaActionsVisible, BrinkOrderedChoices.encode(d.global.mediaActions), d.global.skipButtonsInNotification,
        d.global.hideNotificationOnPause, d.global.lockScreenArtwork, BrinkOrderedChoices.encode(d.global.shelf),
        BrinkOrderedChoices.encode(d.global.newEpisodeActions), d.global.warnBeforeStreaming, d.global.videoAsAudio) },
    restore = { values -> PlaybackSheetDraft(
        BrinkPlaybackSettings(speed = values[0] as Float, trimMode = BrinkTrimMode.valueOf(values[1] as String), volumeBoost = values[2] as Boolean,
            headphonePrevious = BrinkHeadphoneAction.valueOf(values[3] as String), headphoneNext = BrinkHeadphoneAction.valueOf(values[4] as String), bookmarkConfirmationSound = values[5] as Boolean, skipBackSeconds = values.getOrNull(15) as? Int ?: 30, skipForwardSeconds = values.getOrNull(16) as? Int ?: 30,
            keepScreenAwake = values.getOrNull(18) as? Boolean ?: false, autoOpenPlayer = values.getOrNull(19) as? Boolean ?: true,
            adjustRemainingTime = values.getOrNull(20) as? Boolean ?: false,
            episodeRowDefault = BrinkEpisodeRowDefault.entries.firstOrNull { it.name == values.getOrNull(21) } ?: BrinkEpisodeRowDefault.Play,
            queueSwipeDefault = BrinkQueueSwipeDefault.entries.firstOrNull { it.name == values.getOrNull(22) } ?: BrinkQueueSwipeDefault.Next,
            upNextTapToPlay = values.getOrNull(23) as? Boolean ?: true,
            intelligentResumption = values.getOrNull(24) as? Boolean ?: true, prioritizeSeekAccuracy = values.getOrNull(25) as? Boolean ?: false,
            playOverNotifications = BrinkPlayOverNotifications.entries.firstOrNull { it.name == values.getOrNull(26) } ?: BrinkPlayOverNotifications.Never,
            autoPlayOnEmpty = values.getOrNull(27) as? Boolean ?: true, autoFollowOnPlay = values.getOrNull(28) as? Boolean ?: false,
            cacheWholeEpisode = values.getOrNull(29) as? Boolean ?: false, upNextShuffle = values.getOrNull(30) as? Boolean ?: false,
            mediaActionsVisible = values.getOrNull(31) as? Boolean ?: true,
            mediaActions = BrinkOrderedChoices.decode(values.getOrNull(32) as? String, BrinkMediaAction.defaultOrder),
            skipButtonsInNotification = values.getOrNull(33) as? Boolean ?: true, hideNotificationOnPause = values.getOrNull(34) as? Boolean ?: false,
            lockScreenArtwork = values.getOrNull(35) as? Boolean ?: true,
            shelf = BrinkOrderedChoices.decode(values.getOrNull(36) as? String, BrinkShelfItem.defaultOrder),
            newEpisodeActions = BrinkOrderedChoices.decode(values.getOrNull(37) as? String, BrinkNewEpisodeAction.defaultSelection).take(BrinkNewEpisodeAction.MAX),
            warnBeforeStreaming = values.getOrNull(38) as? Boolean ?: false, videoAsAudio = values.getOrNull(39) as? Boolean ?: false),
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
    val scopeIndex = if (draft.useShow) 1 else 0
    var lastGlobalTrim by rememberSaveable(showId) {
        mutableStateOf(draft.global.trimMode.takeUnless { it == BrinkTrimMode.Off } ?: BrinkTrimMode.Mild)
    }
    var lastShowTrim by rememberSaveable(showId) {
        mutableStateOf(draft.showTrim.takeUnless { it == BrinkTrimMode.Off } ?: BrinkTrimMode.Mild)
    }

    fun changeTrim(value: BrinkTrimMode) {
        if (draft.useShow) {
            if (value != BrinkTrimMode.Off) lastShowTrim = value
            draft = draft.copy(showTrim = value)
        } else {
            if (value != BrinkTrimMode.Off) lastGlobalTrim = value
            draft = draft.copy(global = draft.global.copy(trimMode = value))
        }
    }

    MaterialTheme(colorScheme = brinkPlayerSettingsColors(useArtwork = showId != null)) {
        BrinkPlaybackModalSheet(
            stringResource(R.string.brink_ui_playback_settings_b62622),
            onDismiss,
            centeredTitle = true,
            itemSpacing = BrinkSpacing.large,
            floatingActions = { dismiss ->
                BrinkPlaybackApplyToolbar(canEdit, onCancel = dismiss, onApply = {
                    if (!committing) {
                        committing = true
                        feedback(BrinkHaptic.Confirm)
                        val updatedShow = originalShow?.copy(
                            customPlayback = draft.useShow,
                            speed = draft.showSpeed,
                            trimMode = draft.showTrim,
                            skipSilence = draft.showTrim != BrinkTrimMode.Off,
                            volumeBoost = draft.showBoost,
                            customSkipIntervals = draft.customSkip,
                            skipBackSeconds = if (draft.customSkip) draft.skipBack else 30,
                            skipForwardSeconds = if (draft.customSkip) draft.skipForward else 30,
                            skipIntroSeconds = draft.skipIntro,
                            skipOutroSeconds = draft.skipOutro,
                            resumeRewind = draft.resumeRewind,
                        )
                        onApply(draft.global, showId, updatedShow)
                        dismiss()
                    }
                })
            },
        ) { _ ->
            if (showId != null) item {
                Column(
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
                ) {
                    Text(
                        stringResource(R.string.brink_player_settings_save_for),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = BrinkSpacing.small),
                    )
                    BrinkPlayerSettingsSegments(
                        listOf(stringResource(R.string.brink_ui_all_podcasts_e9ac2c), stringResource(R.string.brink_ui_this_show_f6a43d)),
                        selected = scopeIndex,
                        enabled = { canEdit },
                        onSelect = { draft = draft.copy(useShow = it == 1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (draft.useShow && !showTitle.isNullOrBlank()) Text(
                        showTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = BrinkSpacing.small),
                    )
                }
            }
            item {
                BrinkSettingsSection(stringResource(R.string.brink_ui_playback_speed_afec2b), bottomSpacing = 0.dp) {
                    BrinkPlaybackSpeedDraftControl(speed, canEdit) { value ->
                        draft = if (draft.useShow) draft.copy(showSpeed = value)
                        else draft.copy(global = draft.global.copy(speed = value))
                    }
                }
            }
            item {
                BrinkSettingsSection(stringResource(R.string.brink_player_settings_audio), bottomSpacing = 0.dp) {
                    BrinkPlaybackSwitch("Voice boost", "Make quieter voices easier to hear", boosted, canEdit) { value ->
                        draft = if (draft.useShow) draft.copy(showBoost = value)
                        else draft.copy(global = draft.global.copy(volumeBoost = value))
                    }
                    Column {
                        BrinkPlaybackSwitch("Trim silence", "Shorten pauses", trim != BrinkTrimMode.Off, canEdit) {
                            val lastTrim = if (draft.useShow) lastShowTrim else lastGlobalTrim
                            changeTrim(if (it) lastTrim else BrinkTrimMode.Off)
                        }
                        if (trim != BrinkTrimMode.Off) {
                            val modes = listOf(BrinkTrimMode.Mild, BrinkTrimMode.Medium, BrinkTrimMode.Maximum)
                            BrinkPlayerSettingsSegments(
                                modes.map { brinkUiLabel(brinkTrimModeLabel(it)) },
                                selected = modes.indexOf(trim),
                                enabled = { canEdit },
                                onSelect = { changeTrim(modes[it]) },
                                modifier = Modifier.fillMaxWidth().padding(
                                    start = BrinkSpacing.large, end = BrinkSpacing.large, bottom = BrinkSpacing.medium,
                                ),
                            )
                        }
                    }
                }
            }
            item {
                BrinkSettingsSection(stringResource(R.string.brink_ui_skip_buttons_28df8f), bottomSpacing = 0.dp) {
                    val intervals = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
                    if (draft.useShow) BrinkPlaybackSwitch("Use app skip intervals", "Use the defaults set in All podcasts", !draft.customSkip, canEdit) { useDefaults ->
                        draft = draft.copy(customSkip = !useDefaults, skipBack = if (useDefaults) 30 else draft.global.skipBackSeconds,
                            skipForward = if (useDefaults) 30 else draft.global.skipForwardSeconds)
                    }
                    val customInterval = !draft.useShow || draft.customSkip
                    val back = if (draft.useShow && draft.customSkip) draft.skipBack else draft.global.skipBackSeconds
                    val forward = if (draft.useShow && draft.customSkip) draft.skipForward else draft.global.skipForwardSeconds
                    BrinkPlaybackChoice("Skip back", back, intervals, { "$it seconds" }, canEdit && customInterval) {
                        draft = if (draft.useShow) draft.copy(skipBack = it, customSkip = true)
                        else draft.copy(global = draft.global.copy(skipBackSeconds = it))
                    }
                    BrinkPlaybackChoice("Skip forward", forward, intervals, { "$it seconds" }, canEdit && customInterval) {
                        draft = if (draft.useShow) draft.copy(skipForward = it, customSkip = true)
                        else draft.copy(global = draft.global.copy(skipForwardSeconds = it))
                    }
                }
            }
            item {
                BrinkSettingsSection(
                    stringResource(R.string.brink_ui_headphone_controls_47293c),
                    stringResource(R.string.brink_ui_previous_and_next_commands_apply_to_every_podcast__099ede),
                    bottomSpacing = 0.dp,
                ) {
                    BrinkPlaybackChoice("Previous action", draft.global.headphonePrevious, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, canEdit) {
                        draft = draft.copy(global = draft.global.copy(headphonePrevious = it))
                    }
                    BrinkPlaybackChoice("Next action", draft.global.headphoneNext, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, canEdit) {
                        draft = draft.copy(global = draft.global.copy(headphoneNext = it))
                    }
                    if (draft.global.headphonePrevious == BrinkHeadphoneAction.AddBookmark || draft.global.headphoneNext == BrinkHeadphoneAction.AddBookmark) {
                        BrinkPlaybackSwitch("Bookmark confirmation sound", "Hear a short sound when headphones save a bookmark", draft.global.bookmarkConfirmationSound, canEdit) {
                            draft = draft.copy(global = draft.global.copy(bookmarkConfirmationSound = it))
                        }
                    }
                }
            }
            if (showId != null) item {
                BrinkSettingsSection(
                    stringResource(R.string.brink_ui_intro_outro_resume_a4226b),
                    stringResource(R.string.brink_player_settings_show_only),
                    bottomSpacing = 0.dp,
                ) {
                    val endings = listOf(0, 15, 30, 45, 60, 90, 120, 180, 300, 600)
                    BrinkPlaybackChoice("Skip intro", draft.skipIntro, endings, { if (it == 0) "Off" else "$it seconds" }, canEdit) {
                        draft = draft.copy(skipIntro = it)
                    }
                    BrinkPlaybackChoice("Skip outro", draft.skipOutro, endings, { if (it == 0) "Off" else "$it seconds" }, canEdit) {
                        draft = draft.copy(skipOutro = it)
                    }
                    BrinkPlaybackSwitch("Resume rewind", "Rewind 5 seconds after a pause longer than 30 seconds", draft.resumeRewind, canEdit) {
                        draft = draft.copy(resumeRewind = it)
                    }
                }
            }
            if (!enabled) item {
                Text(
                    stringResource(R.string.brink_ui_playback_settings_are_unavailable_while_your_libra_0df0a8),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrinkPlaybackSpeedDraftControl(value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    var speed by remember(value) { mutableFloatStateOf(value.coerceIn(.5f, 5f)) }
    val feedback = LocalBrinkFeedback.current
    val sliderLabel = stringResource(R.string.brink_ui_playback_speed_afec2b)
    fun confirm(next: Float) {
        if (next != value) {
            feedback(BrinkHaptic.Selection)
            onChange(next)
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(BrinkSpacing.large),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
    ) {
        Text(brinkPlaybackSpeedLabel(speed), style = MaterialTheme.typography.headlineMedium)
        Slider(
            value = speed,
            onValueChange = { speed = (it * 10).roundToInt() / 10f },
            onValueChangeFinished = { confirm(speed) },
            valueRange = .5f..5f,
            steps = 44,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = sliderLabel },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small),
        ) {
            for (preset in listOf(1f, 1.2f, 1.5f, 1.8f, 2f)) {
                BrinkSelectionChip(
                    selected = speed == preset,
                    onClick = {
                        speed = preset
                        if (preset != value) onChange(preset)
                    },
                    enabled = enabled,
                    label = { Text(brinkPlaybackSpeedLabel(preset)) },
                )
            }
        }
    }
}

@Composable
internal fun BrinkPlayerSettingsSegments(
    labels: List<String>,
    selected: Int,
    enabled: (Int) -> Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalBrinkFeedback.current
    fun choose(index: Int) {
        if (index != selected) {
            feedback(BrinkHaptic.Selection)
            onSelect(index)
        }
    }
    BoxWithConstraints(modifier) {
        if (maxWidth < 84.dp * labels.size || LocalDensity.current.fontScale >= 1.4f) {
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.selectableGroup()) {
                labels.forEachIndexed { index, label ->
                    val isSelected = selected == index
                    ListItem(
                        onClick = { choose(index) },
                        enabled = enabled(index),
                        content = { Text(label) },
                        trailingContent = { RadioButton(isSelected, onClick = null, enabled = enabled(index)) },
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            this.selected = isSelected
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    )
                }
            }
        } else SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            // The default secondaryContainer is a grey one step from the sheet's surface, and the check
            // was removed: no trim level looked selected. Selection uses the speed chips' solid ink.
            val ink = MaterialTheme.colorScheme.onSurface
            val colors = SegmentedButtonDefaults.colors(activeContainerColor = ink,
                activeContentColor = MaterialTheme.colorScheme.surface, activeBorderColor = ink)
            labels.forEachIndexed { index, label ->
                SegmentedButton(
                    selected = selected == index,
                    onClick = { choose(index) },
                    enabled = enabled(index),
                    shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                    colors = colors,
                    label = { Text(label, textAlign = TextAlign.Center) },
                    icon = { SegmentedButtonDefaults.Icon(active = selected == index) },
                )
            }
        }
    }
}

@Composable
internal fun brinkPlayerSettingsColors(useArtwork: Boolean): ColorScheme {
    val artwork = MaterialTheme.colorScheme.background
    val dark = LocalBrinkDarkTheme.current
    return remember(artwork, dark, useArtwork) {
        val neutral = monochromeColors(dark)
        if (useArtwork) neutral.copy(
            surfaceContainerLow = lerp(neutral.surfaceContainerLow, artwork, .16f),
            surfaceContainerHigh = lerp(neutral.surfaceContainerHigh, artwork, .16f),
            secondaryContainer = lerp(neutral.secondaryContainer, artwork, .16f),
        ) else neutral
    }
}

@Composable
internal fun BrinkPlaybackModalSheet(title: String, onDismiss: () -> Unit,
    centeredTitle: Boolean = false,
    itemSpacing: Dp = 0.dp,
    floatingActions: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    content: LazyListScope.(dismiss: () -> Unit) -> Unit) {
    val folded = LocalBrinkFoldingFeature.current != null
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(if (folded || compactHeight) 1f else .88f)) {
            if (centeredTitle) {
                CenterAlignedTopAppBar(
                    title = { Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center) },
                    actions = {
                        FilledTonalIconButton(
                            onClick = dismiss,
                            modifier = Modifier.padding(end = BrinkSpacing.large),
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(Icons.Default.Close, stringResource(R.string.brink_adaptive_close_sheet))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                )
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    FilledTonalIconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, "Close $title") }
                }
            }
            val density = LocalDensity.current
            var actionsHeight by remember(density, floatingActions != null) {
                mutableIntStateOf(if (floatingActions == null) 0 else with(density) { (56.dp + BrinkSpacing.large).roundToPx() })
            }
            val actionsInset = with(density) { actionsHeight.toDp() }
            Box(Modifier.fillMaxWidth().weight(1f, fill = centeredTitle && floatingActions != null)) {
                LazyColumn(Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(start = BrinkSpacing.large, end = BrinkSpacing.large,
                        top = BrinkSpacing.medium, bottom = if (floatingActions == null) BrinkSpacing.gutter else actionsInset + BrinkSpacing.medium),
                    verticalArrangement = Arrangement.spacedBy(itemSpacing),
                    content = { content(dismiss) })
                if (floatingActions != null) Box(Modifier.align(Alignment.BottomCenter)
                    .onSizeChanged { if (actionsHeight != it.height) actionsHeight = it.height }
                    .padding(start = BrinkSpacing.large, end = BrinkSpacing.large, bottom = BrinkSpacing.large)) {
                    floatingActions(dismiss)
                }
            }
        }
    }
}

@Composable
internal fun BrinkPlaybackSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) =
    BrinkSettingsSwitch(title, subtitle, checked, enabled, change)

@Composable
internal fun <T> BrinkPlaybackChoice(title: String, selected: T, choices: List<T>, label: (T) -> String,
    enabled: Boolean = true, change: (T) -> Unit) = BrinkSettingsChoice(title, selected, choices, label, enabled, change)
internal fun brinkTrimModeLabel(mode: BrinkTrimMode): String = when (mode) {
    BrinkTrimMode.Off -> "Off"; BrinkTrimMode.Mild -> "Mild"; BrinkTrimMode.Medium -> "Medium"; BrinkTrimMode.Maximum -> "Maximum"
}
internal fun brinkHeadphoneActionLabel(action: BrinkHeadphoneAction): String = when (action) {
    BrinkHeadphoneAction.SkipBack -> "Skip back"; BrinkHeadphoneAction.SkipForward -> "Skip forward"; BrinkHeadphoneAction.AddBookmark -> "Add bookmark"
}
internal fun brinkPlaybackSpeedLabel(speed: Float): String = String.format(Locale.ROOT, if (kotlin.math.abs(speed * 10 - (speed * 10).roundToInt()) < .01f) "%.1f×" else "%.2f×", speed)

/** Connected controls float over the list; the sheet reserves their measured height. */
@Composable
private fun BrinkPlaybackApplyToolbar(enabled: Boolean, onCancel: () -> Unit, onApply: () -> Unit) {
    val sources = remember { List(2) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    HorizontalFloatingToolbar(expanded = true, contentPadding = PaddingValues(0.dp),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = Color.Transparent),
        expandedShadowElevation = 0.dp, modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth()) {
        ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
            customItem(buttonGroupContent = {
                FilledTonalButton(onClick = onCancel, interactionSource = sources[0],
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[0], 4.dp)) {
                    Icon(Icons.Default.Close, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_cancel_19766e))
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_cancel_19766e)) }, onClick = { menu.dismiss(); onCancel() }) })
            customItem(buttonGroupContent = {
                Button(onClick = onApply, enabled = enabled, interactionSource = sources[1],
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[1], 4.dp)) {
                    Icon(Icons.Default.Check, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_apply_31e392))
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_apply_31e392)) }, enabled = enabled,
                onClick = { menu.dismiss(); onApply() }) })
        }
    }
}
