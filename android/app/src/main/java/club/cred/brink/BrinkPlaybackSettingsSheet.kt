@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

private data class PlaybackSheetDraft(val global: BrinkPlaybackSettings, val podcast: BrinkShowPreferences?)

private val playbackDraftSaver = listSaver<PlaybackSheetDraft, Any>(
    save = { draft ->
        val global = draft.global
        val values = mutableListOf<Any>(
            global.speed, global.trimMode.name, global.volumeBoost, global.skipBackSeconds, global.skipForwardSeconds,
            global.headphonePrevious.name, global.headphoneNext.name, global.bookmarkConfirmationSound,
        )
        draft.podcast?.let { show ->
            values.addAll(listOf(
                show.customPlayback, show.speed, show.trimMode.name, show.skipSilence, show.volumeBoost,
                show.customSkipIntervals, show.skipBackSeconds, show.skipForwardSeconds, show.skipIntroSeconds,
                show.skipOutroSeconds, show.resumeRewind, show.resumeRewindOff,
                show.headphonePrevious?.name.orEmpty(), show.headphoneNext?.name.orEmpty(),
            ))
        }
        values
    },
    restore = { values ->
        PlaybackSheetDraft(
            BrinkPlaybackSettings(
                speed = values[0] as Float,
                trimMode = BrinkTrimMode.valueOf(values[1] as String),
                volumeBoost = values[2] as Boolean,
                skipBackSeconds = values[3] as Int,
                skipForwardSeconds = values[4] as Int,
                headphonePrevious = BrinkHeadphoneAction.valueOf(values[5] as String),
                headphoneNext = BrinkHeadphoneAction.valueOf(values[6] as String),
                bookmarkConfirmationSound = values[7] as Boolean,
            ),
            if (values.size == 8) null else BrinkShowPreferences(
                customPlayback = values[8] as Boolean,
                speed = values[9] as Float,
                trimMode = BrinkTrimMode.valueOf(values[10] as String),
                skipSilence = values[11] as Boolean,
                volumeBoost = values[12] as Boolean,
                customSkipIntervals = values[13] as Boolean,
                skipBackSeconds = values[14] as Int,
                skipForwardSeconds = values[15] as Int,
                skipIntroSeconds = values[16] as Int,
                skipOutroSeconds = values[17] as Int,
                resumeRewind = values[18] as Boolean,
                resumeRewindOff = values[19] as Boolean,
                headphonePrevious = BrinkHeadphoneAction.entries.firstOrNull { it.name == values[20] },
                headphoneNext = BrinkHeadphoneAction.entries.firstOrNull { it.name == values[21] },
            ),
        )
    },
)

@Composable
internal fun BrinkPlaybackSettingsSheet(
    global: BrinkPlaybackSettings,
    showId: String?,
    showTitle: String?,
    showPreferences: BrinkShowPreferences?,
    enabled: Boolean,
    onApply: (String?, ((BrinkPlaybackSettings) -> BrinkPlaybackSettings)?, ((BrinkShowPreferences) -> BrinkShowPreferences)?) -> Unit,
    onDismiss: () -> Unit,
) {
    val original = rememberSaveable(showId, saver = playbackDraftSaver) {
        PlaybackSheetDraft(global, showId?.let { showPreferences ?: BrinkShowPreferences() })
    }
    var draft by rememberSaveable(showId, stateSaver = playbackDraftSaver) { mutableStateOf(original) }
    var editPodcast by rememberSaveable(showId) {
        mutableStateOf(original.podcast?.let {
            it.customPlayback || it.hasCustomSkipIntervals || it.skipIntroSeconds > 0 || it.skipOutroSeconds > 0 ||
                it.resumeRewindMode != BrinkShowOverride.Default || it.headphonePrevious != null || it.headphoneNext != null
        } == true)
    }
    var committing by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val canEdit = enabled && !committing
    val podcast = draft.podcast
    val listState = key(editPodcast) { rememberLazyListState() }
    fun updateGlobal(change: (BrinkPlaybackSettings) -> BrinkPlaybackSettings) {
        draft = draft.copy(global = change(draft.global))
    }

    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        CompositionLocalProvider(LocalBrinkSettingsAccents provides true) {
            BrinkPlaybackModalSheet(
                stringResource(R.string.brink_ui_playback_settings_b62622),
                onDismiss,
                headerIcon = BrinkSymbols.Tune,
                itemSpacing = BrinkSpacing.space200,
                listState = listState,
                edgeToEdge = true,
                fullHeight = true,
                floatingActions = { dismiss ->
                    BrinkSheetApplyToolbar(canEdit && draft != original, onCancel = dismiss, onApply = {
                        if (!committing) {
                            committing = true
                            feedback(BrinkHaptic.Confirm)
                            val edited = draft
                            val globalChange = if (edited.global == original.global) null else
                                { latest: BrinkPlaybackSettings -> latest.withPlaybackEdits(original.global, edited.global) }
                            val before = original.podcast
                            val after = edited.podcast
                            val showChange = if (before == null || after == null || before == after) null else
                                { latest: BrinkShowPreferences -> latest.withPlaybackEdits(before, after) }
                            onApply(showId, globalChange, showChange)
                            dismiss()
                        }
                    })
                },
            ) {
                if (podcast != null) item("scope") {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                    ) {
                        BrinkPlayerSettingsSegments(
                            listOf(
                                stringResource(R.string.brink_ui_all_podcasts_e9ac2c),
                                stringResource(R.string.brink_playback_podcast_scope),
                            ),
                            selected = if (editPodcast) 1 else 0,
                            enabled = { true },
                            onSelect = { editPodcast = it == 1 },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val subtitle = if (editPodcast) showTitle.orEmpty()
                        else stringResource(R.string.brink_playback_defaults_summary)
                        if (subtitle.isNotBlank()) Text(
                            subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = BrinkSpacing.space50),
                        )
                    }
                }
                if (!enabled) item("unavailable") {
                    Text(
                        stringResource(R.string.brink_ui_playback_settings_are_unavailable_while_your_libra_0df0a8),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (editPodcast && podcast != null) {
                    brinkPodcastPlaybackSections(podcast, draft.global, canEdit) { change ->
                        draft.podcast?.let { draft = draft.copy(podcast = change(it)) }
                    }
                } else {
                    brinkDefaultPlaybackSections(draft.global, canEdit, update = ::updateGlobal)
                    item("headphones") {
                        BrinkHeadphoneSettings(draft.global, canEdit, ::updateGlobal)
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.brinkDefaultPlaybackSections(
    settings: BrinkPlaybackSettings,
    enabled: Boolean,
    bottomSpacing: Dp = 0.dp,
    update: ((BrinkPlaybackSettings) -> BrinkPlaybackSettings) -> Unit,
) {
    item("audio") {
        BrinkSettingsSection(stringResource(R.string.brink_playback_audio), bottomSpacing = bottomSpacing, icon = BrinkSymbols.GraphicEq) {
            BrinkPlaybackAudioControls(settings.speed, settings.trimMode, settings.volumeBoost, enabled,
                onSpeed = { speed -> update { it.copy(speed = speed) } },
                onTrim = { trim -> update { it.copy(trimMode = trim) } },
                onBoost = { boost -> update { it.copy(volumeBoost = boost) } })
        }
    }
    item("skip") {
        BrinkSettingsSection(stringResource(R.string.brink_ui_skip_buttons_28df8f), bottomSpacing = bottomSpacing, icon = BrinkSymbols.SkipNext) {
            BrinkPlaybackSkipControls(settings.skipBackSeconds, settings.skipForwardSeconds, enabled,
                onBack = { seconds -> update { it.copy(skipBackSeconds = seconds) } },
                onForward = { seconds -> update { it.copy(skipForwardSeconds = seconds) } })
        }
    }
}

internal fun LazyListScope.brinkPodcastPlaybackSections(
    preferences: BrinkShowPreferences,
    global: BrinkPlaybackSettings,
    enabled: Boolean,
    update: ((BrinkShowPreferences) -> BrinkShowPreferences) -> Unit,
) {
    item("audio") {
        BrinkSettingsSection(stringResource(R.string.brink_playback_audio), bottomSpacing = 0.dp) {
            BrinkSettingsSwitch(
                stringResource(R.string.brink_playback_custom_audio),
                if (preferences.customPlayback) "" else stringResource(R.string.brink_playback_using_audio_defaults),
                preferences.customPlayback,
                enabled,
                leading = { BrinkSettingsGlyph(Icons.Default.Tune, MaterialShapes.Gem, 2) },
            ) { checked ->
                // Start from what's playing now, as the skip toggle below does; it dropped to 1.0× with trim and
                // boost off the moment it was switched on.
                update { if (checked) it.copy(customPlayback = true, speed = global.speed, trimMode = global.trimMode,
                    skipSilence = global.trimMode != BrinkTrimMode.Off, volumeBoost = global.volumeBoost) else it.copy(customPlayback = false) }
            }
            if (preferences.customPlayback) {
                BrinkPlaybackAudioControls(preferences.speed, preferences.effectiveTrimMode, preferences.volumeBoost, enabled,
                    onSpeed = { speed -> update { it.copy(speed = speed) } },
                    onTrim = { trim -> update { it.copy(trimMode = trim, skipSilence = trim != BrinkTrimMode.Off) } },
                    onBoost = { boost -> update { it.copy(volumeBoost = boost) } })
            }
        }
    }
    item("skip") {
        BrinkSettingsSection(stringResource(R.string.brink_ui_skip_buttons_28df8f), bottomSpacing = 0.dp) {
            BrinkSettingsSwitch(
                stringResource(R.string.brink_playback_custom_skip),
                if (preferences.hasCustomSkipIntervals) "" else stringResource(
                    R.string.brink_playback_using_skip_defaults, global.skipBackSeconds, global.skipForwardSeconds,
                ),
                preferences.hasCustomSkipIntervals,
                enabled,
                leading = { BrinkSettingsGlyph(Icons.Default.Tune, MaterialShapes.Gem, 4) },
            ) { checked ->
                update { it.copy(
                    customSkipIntervals = checked,
                    skipBackSeconds = if (checked) global.skipBackSeconds else 30,
                    skipForwardSeconds = if (checked) global.skipForwardSeconds else 30,
                ) }
            }
            if (preferences.hasCustomSkipIntervals) {
                BrinkPlaybackSkipControls(preferences.skipBackSeconds, preferences.skipForwardSeconds, enabled,
                    onBack = { seconds -> update { it.copy(skipBackSeconds = seconds, customSkipIntervals = true) } },
                    onForward = { seconds -> update { it.copy(skipForwardSeconds = seconds, customSkipIntervals = true) } })
            }
        }
    }
    item("episode-boundaries") {
        BrinkSettingsSection(stringResource(R.string.brink_playback_episode_boundaries), bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.Schedule) {
            val resources = androidx.compose.ui.platform.LocalResources.current
            val label: (Int) -> String = { seconds ->
                if (seconds == 0) "Off" else resources.getString(R.string.brink_playback_seconds, seconds)
            }
            val intro = brinkIntervalsIncluding(BrinkEpisodeBoundaryChoices, preferences.skipIntroSeconds)
            BrinkSettingsStepSlider(
                stringResource(R.string.brink_ui_skip_intro_5ee6bb), preferences.skipIntroSeconds, intro, label, enabled,
                leading = { seconds -> BrinkSettingsGlyph(Icons.AutoMirrored.Filled.Login, MaterialShapes.Sunny, 4, turn = intro.indexOf(seconds) * 20f) },
            ) { seconds -> update { it.copy(skipIntroSeconds = seconds) } }
            val outro = brinkIntervalsIncluding(BrinkEpisodeBoundaryChoices, preferences.skipOutroSeconds)
            BrinkSettingsStepSlider(
                stringResource(R.string.brink_ui_skip_outro_dda00e), preferences.skipOutroSeconds, outro, label, enabled,
                leading = { seconds -> BrinkSettingsGlyph(Icons.AutoMirrored.Filled.Logout, MaterialShapes.Sunny, 0, turn = -outro.indexOf(seconds) * 20f) },
            ) { seconds -> update { it.copy(skipOutroSeconds = seconds) } }
            // iPhone: Default follows Settings › Playback › Rewind on Resume; On or Off holds for this show only.
            BrinkSettingsSegmentedChoice(
                stringResource(R.string.brink_playback_resume_rewind), preferences.resumeRewindMode, BrinkShowOverride.entries,
                { mode -> when (mode) {
                    BrinkShowOverride.Default -> resources.getString(R.string.brink_p15_show_default)
                    BrinkShowOverride.On -> resources.getString(R.string.brink_p15_show_on)
                    BrinkShowOverride.Off -> resources.getString(R.string.brink_p15_show_off)
                } }, enabled,
                leading = { BrinkSettingsGlyph(Icons.Default.History, MaterialShapes.Cookie4Sided, 3) },
            ) { mode -> update { it.withResumeRewind(mode) } }
            Text(stringResource(if (global.intelligentResumption) R.string.brink_p15_show_rewind_default_on else R.string.brink_p15_show_rewind_default_off),
                Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    item("show-headphones") { BrinkShowHeadphoneSettings(preferences, global, enabled, update) }
}

/** iPhone show Headphone Controls (Brink+): what the previous and next buttons do while this show plays. */
@Composable
private fun BrinkShowHeadphoneSettings(
    preferences: BrinkShowPreferences, global: BrinkPlaybackSettings, enabled: Boolean,
    update: ((BrinkShowPreferences) -> BrinkShowPreferences) -> Unit,
) {
    val paywall = LocalBrinkPlusPaywall.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val options = listOf<BrinkHeadphoneAction?>(null) + BrinkHeadphoneAction.entries
    val names = BrinkHeadphoneAction.entries.associateWith { brinkUiLabel(brinkHeadphoneActionLabel(it)) }
    fun label(action: BrinkHeadphoneAction?, fallback: BrinkHeadphoneAction): String =
        if (action == null) resources.getString(R.string.brink_p15_show_default_value, names.getValue(fallback)) else names.getValue(action)
    fun allowed(action: BrinkHeadphoneAction?) = action == null || brinkPlusAllows(paywall, BrinkPlusFeature.PlaybackEffects)
    BrinkSettingsSection(stringResource(R.string.brink_ui_headphone_controls_47293c),
        stringResource(R.string.brink_p15_show_headphones_help), bottomSpacing = 0.dp) {
        BrinkSettingsChoice(stringResource(R.string.brink_ui_previous_button_45460c), preferences.headphonePrevious, options,
            { label(it, global.headphonePrevious) }, enabled) { action -> if (allowed(action)) update { it.copy(headphonePrevious = action) } }
        BrinkSettingsChoice(stringResource(R.string.brink_ui_next_button_415c1d), preferences.headphoneNext, options,
            { label(it, global.headphoneNext) }, enabled) { action -> if (allowed(action)) update { it.copy(headphoneNext = action) } }
    }
}

@Composable
private fun BrinkPlaybackAudioControls(
    speed: Float, trim: BrinkTrimMode, boost: Boolean, enabled: Boolean,
    onSpeed: (Float) -> Unit, onTrim: (BrinkTrimMode) -> Unit, onBoost: (Boolean) -> Unit,
) {
    // Trim silence and voice boost are Brink+. Turning either off, and speed, stay free.
    val plusPaywall = LocalBrinkPlusPaywall.current
    val effectAllowed = { brinkPlusAllows(plusPaywall, BrinkPlusFeature.PlaybackEffects) }
    BrinkSettingsSpeed(speed, enabled,
        leading = { BrinkSettingsGlyph(Icons.Default.Speed, MaterialShapes.Cookie9Sided, 0, turn = (speed - 1f) * 40f) },
        change = onSpeed)
    BrinkSettingsStepSlider(
        stringResource(R.string.brink_ui_trim_silence_f521df), trim, BrinkTrimMode.entries, ::brinkTrimModeLabel, enabled,
        leading = { mode -> BrinkSettingsGlyph(BrinkSymbols.ContentCut, MaterialShapes.Clover4Leaf, 1, turn = mode.ordinal * 45f) },
        allow = { mode -> mode == BrinkTrimMode.Off || effectAllowed() },
        change = onTrim,
    )
    BrinkSettingsSwitch(
        stringResource(R.string.brink_ui_voice_boost_331120),
        stringResource(R.string.brink_ui_make_quiet_voices_easier_to_hear_a4672f),
        boost, enabled,
        leading = { BrinkSettingsGlyph(Icons.Default.RecordVoiceOver, MaterialShapes.Cookie4Sided, 4) },
        change = { on -> if (!on || effectAllowed()) onBoost(on) },
    )
}

private val BrinkSkipIntervalChoices = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
private val BrinkEpisodeBoundaryChoices = listOf(0, 15, 30, 45, 60, 90, 120, 180, 300, 600)

private fun brinkIntervalsIncluding(choices: List<Int>, current: Int): List<Int> =
    if (current in choices) choices else (choices + current).sorted()

@Composable
private fun BrinkPlaybackSkipControls(back: Int, forward: Int, enabled: Boolean, onBack: (Int) -> Unit, onForward: (Int) -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val label: (Int) -> String = { resources.getString(R.string.brink_playback_seconds, it) }
    val backChoices = brinkIntervalsIncluding(BrinkSkipIntervalChoices, back)
    val forwardChoices = brinkIntervalsIncluding(BrinkSkipIntervalChoices, forward)
    // The glyph shows the interval under the handle, as the player's skip buttons will.
    BrinkSettingsStepSlider(
        stringResource(R.string.brink_ui_skip_back_2876c1), back, backChoices, label, enabled,
        leading = { seconds -> BrinkSettingsGlyph(MaterialShapes.Cookie6Sided, 2, turn = -backChoices.indexOf(seconds) * 30f) {
            BrinkSkipGlyph(seconds, forward = false, size = 26.dp) } },
        change = onBack,
    )
    BrinkSettingsStepSlider(
        stringResource(R.string.brink_ui_skip_forward_328404), forward, forwardChoices, label, enabled,
        leading = { seconds -> BrinkSettingsGlyph(MaterialShapes.Cookie6Sided, 3, turn = forwardChoices.indexOf(seconds) * 30f) {
            BrinkSkipGlyph(seconds, forward = true, size = 26.dp) } },
        change = onForward,
    )
}

@Composable
internal fun BrinkHeadphoneSettings(
    settings: BrinkPlaybackSettings,
    enabled: Boolean,
    update: ((BrinkPlaybackSettings) -> BrinkPlaybackSettings) -> Unit,
    bottomSpacing: Dp = 0.dp,
) {
    BrinkSettingsSection(
        stringResource(R.string.brink_ui_headphone_controls_47293c),
        stringResource(R.string.brink_ui_previous_and_next_buttons_on_headphones_cars_and_b_5842da),
        bottomSpacing = bottomSpacing,
    ) {
        BrinkSettingsChoice(
            stringResource(R.string.brink_ui_previous_button_45460c),
            settings.headphonePrevious, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, enabled,
            leading = { BrinkSettingsGlyph(Icons.Default.SkipPrevious, MaterialShapes.Cookie9Sided, 2) },
        ) { action -> update { it.copy(headphonePrevious = action) } }
        BrinkSettingsChoice(
            stringResource(R.string.brink_ui_next_button_415c1d),
            settings.headphoneNext, BrinkHeadphoneAction.entries, ::brinkHeadphoneActionLabel, enabled,
            leading = { BrinkSettingsGlyph(Icons.Default.SkipNext, MaterialShapes.Cookie9Sided, 3) },
        ) { action -> update { it.copy(headphoneNext = action) } }
        BrinkSettingsSwitch(
            stringResource(R.string.brink_ui_bookmark_confirmation_sound_5597fd),
            stringResource(R.string.brink_ui_play_a_short_tone_when_a_headphone_bookmark_is_sav_43933f),
            settings.bookmarkConfirmationSound, enabled,
            leading = { BrinkSettingsGlyph(Icons.Default.NotificationsActive, MaterialShapes.Clover8Leaf, 1) },
        ) { sound -> update { it.copy(bookmarkConfirmationSound = sound) } }
    }
}

/** Three or so peer choices as connected toggle buttons; narrow windows and large text get a radio list. */
@Composable
private fun <T> BrinkSettingsSegmentedChoice(title: String, selected: T, options: List<T>, label: (T) -> String,
    enabled: Boolean, leading: (@Composable () -> Unit)? = null, change: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            leading?.invoke()
            Text(title, style = MaterialTheme.typography.bodyLarge)
        }
        BrinkPlayerSettingsSegments(options.map { brinkUiLabel(label(it)) }, selected = options.indexOf(selected),
            enabled = { enabled }, onSelect = { change(options[it]) }, modifier = Modifier.fillMaxWidth())
    }
}

/** Opened from the player, a selected segment (speed 1×, …) wears the play/pause colour instead of black. */
internal val LocalBrinkPlayerSelectedTones = staticCompositionLocalOf<BrinkPlayerButtonPalette?> { null }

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
        } else {
            val playerSelection = LocalBrinkPlayerSelectedTones.current
            val colors = FilledTonalToggleButtonDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = playerSelection?.fill ?: MaterialTheme.colorScheme.primary,
                checkedContentColor = playerSelection?.ink ?: MaterialTheme.colorScheme.onPrimary,
            )
            BrinkConnectedRow(labels.size, Modifier.selectableGroup()) { index, segment ->
                val label = labels[index]
                val isSelected = selected == index
                FilledTonalToggleButton(
                    checked = isSelected,
                    onCheckedChange = { choose(index) },
                    enabled = enabled(index),
                    shapes = segment.shapes, interactionSource = segment.source,
                    colors = colors,
                    contentPadding = PaddingValues(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space50),
                    modifier = segment.modifier.heightIn(min = 48.dp).semantics {
                        role = Role.RadioButton
                        this.selected = isSelected
                    },
                ) {
                    // One line per segment: a long label ("Add bookmark") steps its type down rather than wrapping
                    // into a taller button than its neighbours.
                    val size = LocalTextStyle.current.fontSize
                    Text(label, textAlign = TextAlign.Center, maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = size.takeIf { it.isSp } ?: 14.sp))
                }
            }
        }
    }
}

private val BrinkDefaultSheetInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets }

/** The sheet keeps the status-bar inset for when it reaches the top; the list pads the navigation bar itself. */
private val BrinkEdgeToEdgeSheetInsets: @Composable () -> WindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) }

/** At most [fraction] of the height the sheet offers; shorter content keeps its own height. */
private fun Modifier.brinkSheetMaxHeight(fraction: Float) = layout { measurable, constraints ->
    val max = if (constraints.hasBoundedHeight) (constraints.maxHeight * fraction).roundToInt() else constraints.maxHeight
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = max.coerceAtLeast(0)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * Shared sheet scaffold. The sheet wraps short content and stops at 88% of the screen; [fullHeight] keeps it tall
 * for lists that grow or filter while open (search results), so the sheet doesn't jump as they change.
 */
@Composable
internal fun BrinkPlaybackModalSheet(title: String, onDismiss: () -> Unit,
    headerIcon: ImageVector? = null,
    itemSpacing: Dp = 0.dp,
    listState: LazyListState = rememberLazyListState(),
    onBack: (() -> Unit)? = null,
    floatingActions: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    snackbar: SnackbarHostState? = null,
    edgeToEdge: Boolean = false,
    fullHeight: Boolean = false,
    content: LazyListScope.(dismiss: () -> Unit) -> Unit) {
    val folded = LocalBrinkFoldingFeature.current != null
    val compactHeight = brinkWindowSizeDp().height < 480
    val fill = folded || compactHeight
    BrinkSheet(onDismiss, contentWindowInsets = if (edgeToEdge) BrinkEdgeToEdgeSheetInsets else BrinkDefaultSheetInsets) { dismiss ->
        if (onBack != null) BackHandler(onBack = onBack)
        val height = when {
            fill -> Modifier.fillMaxHeight()
            fullHeight -> Modifier.fillMaxHeight(.88f)
            else -> Modifier.brinkSheetMaxHeight(.88f)
        }
        // In phone landscape even a single field can fill the space above the keyboard.
        val typing = compactHeight && WindowInsets.isImeVisible
        Column(Modifier.fillMaxWidth().then(height)) {
            if (!typing) BrinkSheetHeader(title, dismiss, headerIcon = headerIcon, onBack = onBack)
            val density = LocalDensity.current
            var actionsHeight by remember(floatingActions != null) { mutableIntStateOf(0) }
            val actionsInset = if (typing) 0.dp else with(density) { actionsHeight.toDp() }
            // Edge to edge, rows scroll behind the navigation bar and the floating actions to the screen's edge.
            // A folded window hosts the sheet as a page that already pads the bar.
            val navigationInset = if (edgeToEdge && !folded)
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
            val scrolled by remember(listState) { derivedStateOf { listState.canScrollBackward } }
            val dividerAlpha by animateFloatAsState(if (scrolled) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "Sheet header divider")
            Box(Modifier.fillMaxWidth().weight(1f, fill = fill || fullHeight)) {
                LazyColumn(Modifier.fillMaxWidth(), state = listState,
                    contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200, top = BrinkSpacing.space100,
                        bottom = if (floatingActions == null) BrinkSpacing.space300 + navigationInset else actionsInset + BrinkSpacing.space100),
                    verticalArrangement = Arrangement.spacedBy(itemSpacing),
                    content = { content(dismiss) })
                // Rows that scroll under the header end at a hairline instead of a hard cut.
                HorizontalDivider(Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = dividerAlpha },
                    color = MaterialTheme.colorScheme.outlineVariant)
                if (!typing && floatingActions != null) {
                    // The actions sit on solid sheet colour; only the space above them fades, so a disabled
                    // (translucent) button never shows the rows scrolling behind it.
                    val sheet = MaterialTheme.colorScheme.surfaceContainerLow
                    val fade = BrinkSpacing.space300
                    // Fade over the top padding only; from the buttons' top edge down the sheet colour is solid.
                    val scrim = Modifier.drawBehind {
                        val fadePx = fade.toPx().coerceAtMost(size.height)
                        drawRect(Brush.verticalGradient(listOf(sheet.copy(alpha = 0f), sheet), startY = 0f, endY = fadePx),
                            size = Size(size.width, fadePx))
                        drawRect(sheet, topLeft = Offset(0f, fadePx), size = Size(size.width, size.height - fadePx))
                    }
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(scrim)
                        .onSizeChanged { if (actionsHeight != it.height) actionsHeight = it.height }
                        .padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                            top = BrinkSpacing.space300, bottom = BrinkSpacing.space200 + navigationInset),
                        contentAlignment = Alignment.Center) {
                        floatingActions(dismiss)
                    }
                }
                if (snackbar != null) {
                    BrinkSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = actionsInset))
                }
            }
        }
    }
}

internal fun brinkTrimModeLabel(mode: BrinkTrimMode): String = when (mode) {
    BrinkTrimMode.Off -> "Off"; BrinkTrimMode.Mild -> "Mild"; BrinkTrimMode.Medium -> "Medium"; BrinkTrimMode.Maximum -> "Maximum"
}
internal fun brinkHeadphoneActionLabel(action: BrinkHeadphoneAction): String = when (action) {
    BrinkHeadphoneAction.SkipBack -> "Skip back"; BrinkHeadphoneAction.SkipForward -> "Skip forward"; BrinkHeadphoneAction.AddBookmark -> "Add bookmark"
    BrinkHeadphoneAction.PreviousChapter -> "Previous chapter"; BrinkHeadphoneAction.NextChapter -> "Next chapter"
    BrinkHeadphoneAction.PlayPause -> "Play or pause"; BrinkHeadphoneAction.Download -> "Download"
    BrinkHeadphoneAction.PlayNext -> "Play next"; BrinkHeadphoneAction.Nothing -> "Do nothing"
}
internal fun brinkPlaybackSpeedLabel(speed: Float): String = String.format(Locale.ROOT, if (kotlin.math.abs(speed * 10 - (speed * 10).roundToInt()) < .01f) "%.1f×" else "%.2f×", speed)

/** Connected controls float over the list; the sheet reserves their measured height. */
@Composable
internal fun BrinkSheetApplyToolbar(enabled: Boolean, onCancel: () -> Unit, onApply: () -> Unit) {
    val sources = remember { List(2) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val feedback = LocalBrinkFeedback.current
    val cancel = { feedback(BrinkHaptic.Press); onCancel() }
    HorizontalFloatingToolbar(expanded = true, contentPadding = PaddingValues(0.dp),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = Color.Transparent),
        expandedShadowElevation = 0.dp, modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth()) {
        ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
            customItem(buttonGroupContent = {
                FilledTonalButton(onClick = cancel, interactionSource = sources[0],
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[0], 4.dp)) {
                    Icon(Icons.Default.Close, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_cancel_19766e))
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_cancel_19766e)) }, onClick = { menu.dismiss(); cancel() }) })
            customItem(buttonGroupContent = {
                Button(onClick = onApply, enabled = enabled, interactionSource = sources[1],
                    shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[1], 4.dp)) {
                    Icon(Icons.Default.Check, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_save_1509f5))
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_save_1509f5)) }, enabled = enabled,
                onClick = { menu.dismiss(); onApply() }) })
        }
    }
}
