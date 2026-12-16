@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Settings › Episode lists › Tapping episodes (iPhone "Tap an Episode Title"). Device-local, like on iPhone. */
@Composable
internal fun BrinkEpisodeTapSettings(enabled: Boolean) {
    val context = LocalContext.current.applicationContext
    val experience by rememberBrinkExperience()
    val labels = mapOf(
        BrinkEpisodeTapAction.Details to stringResource(R.string.brink_p15_ex_tap_details),
        BrinkEpisodeTapAction.Play to stringResource(R.string.brink_p15_ex_tap_play),
        BrinkEpisodeTapAction.Download to stringResource(R.string.brink_p15_ex_tap_download))
    BrinkSettingsSection(stringResource(R.string.brink_p15_ex_tap_section),
        stringResource(R.string.brink_p15_ex_tap_buttons_help), icon = BrinkSymbols.PlayCircleOutline) {
        BrinkSettingsChoice(stringResource(R.string.brink_p15_ex_tap_title), experience.episodeTap, BrinkEpisodeTapAction.entries,
            labels::getValue, enabled, description = if (experience.episodeTap == BrinkEpisodeTapAction.Download)
                stringResource(R.string.brink_p15_ex_tap_download_help) else null) { action ->
            BrinkExperience.update(context) { it.copy(episodeTap = action) }
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_ex_tap_everywhere),
            stringResource(R.string.brink_p15_ex_tap_everywhere_help), experience.episodeTapEverywhere, enabled) { on ->
            BrinkExperience.update(context) { it.copy(episodeTapEverywhere = on) }
        }
    }
}

/** Settings › Up Next: the iPhone picker (Episode details / Play) over the existing tap-to-play setting. */
@Composable
internal fun BrinkUpNextTapChoice(tapToPlay: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    val details = stringResource(R.string.brink_p15_ex_tap_details)
    val play = stringResource(R.string.brink_p15_ex_tap_play)
    BrinkSettingsChoice(stringResource(R.string.brink_p15_ex_tap_up_next), tapToPlay, listOf(false, true),
        { if (it) play else details }, enabled, description = stringResource(R.string.brink_p15_ex_tap_up_next_help), change = change)
}

/** Settings › Appearance › Motion and sound: reduce animations, tab bar minimising and interface sounds. */
@Composable
internal fun BrinkMotionSoundSettings(enabled: Boolean, haptics: Boolean, onHaptics: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val experience by rememberBrinkExperience()
    BrinkSettingsSection(stringResource(R.string.brink_p15_ex_motion_section), icon = BrinkSymbols.VolumeUp) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_ex_reduce), stringResource(R.string.brink_p15_ex_reduce_help),
            experience.reduceAnimations, enabled) { on -> BrinkExperience.update(context) { it.copy(reduceAnimations = on) } }
        val gestures = brinkHasGestureNavigation()
        BrinkSettingsSwitch(stringResource(R.string.brink_voice_glow), stringResource(R.string.brink_voice_glow_help),
            experience.voiceGlow && gestures, enabled && gestures) { on -> BrinkExperience.update(context) { it.copy(voiceGlow = on) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_ex_minimise), stringResource(R.string.brink_p15_ex_minimise_help),
            experience.minimiseTabBar, enabled) { on -> BrinkExperience.update(context) { it.copy(minimiseTabBar = on) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_haptic_feedback_153d8b),
            stringResource(R.string.brink_ui_feel_selections_playback_and_saved_moments_d63f74), haptics, enabled, onHaptics)
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_ex_sounds), stringResource(R.string.brink_p15_ex_sounds_help),
            experience.interfaceSounds, enabled) { on -> BrinkExperience.update(context) { it.copy(interfaceSounds = on) } }
    }
}

/** iPhone "Compact Episode Cards": one switch shared by Appearance and Up Next (`inbox.compact`), with a live preview. */
@Composable
internal fun BrinkCompactCardsSetting(compact: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    BrinkSettingsSection(stringResource(R.string.brink_settings_episode_cards), icon = BrinkSymbols.ViewAgenda) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_ex_compact), stringResource(R.string.brink_p15_ex_compact_help),
            compact, enabled, change)
        BrinkCompactCardPreview(compact)
    }
}

@Composable
internal fun BrinkCompactCardPreview(compact: Boolean) {
    val calm = rememberBrinkDeviceProfile().calmMotion
    val (fill, ink) = brinkPastelPair(3)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150)
        .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(stringResource(R.string.brink_p15_ex_preview), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth().then(if (calm) Modifier else Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            val art = if (compact) 48.dp else 88.dp
            Row(Modifier.padding(if (compact) BrinkSpacing.space100 else BrinkSpacing.space150),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Box(Modifier.size(art).background(fill, MaterialTheme.shapes.medium), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Icon(BrinkSymbols.GraphicEq, null, Modifier.size(art * 0.4f), tint = ink)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                    Text(stringResource(R.string.brink_p15_ex_preview_title), style = if (compact) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.titleMedium, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.brink_p15_ex_preview_meta), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!compact) Text(stringResource(R.string.brink_p15_ex_walk_5_body), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Home Sections › Show all sections: every hidden Home section back on. */
@Composable
internal fun BrinkShowAllSectionsAction(settings: BrinkInboxSettings, enabled: Boolean,
    update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    val anyHidden = !settings.showFeaturedEpisodes || !settings.showContinueListening || !settings.showExpectedReleases
    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space300)) {
        BrinkSettingsAction(stringResource(R.string.brink_p15_ex_show_all_sections), stringResource(R.string.brink_p15_ex_show_all_sections_help),
            BrinkSymbols.Dashboard, enabled && anyHidden) {
            update { it.copy(showFeaturedEpisodes = true, showContinueListening = true, showExpectedReleases = true) }
        }
    }
}

@Composable
internal fun BrinkAccessibilitySettings(enabled: Boolean) {
    val context = LocalContext.current
    val experience by rememberBrinkExperience()
    BrinkSettingsSection(stringResource(R.string.brink_accessibility)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_a11y_high_contrast), stringResource(R.string.brink_a11y_high_contrast_help),
            experience.highContrast, enabled) { on -> BrinkExperience.update(context) { it.copy(highContrast = on) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_a11y_bold_text), stringResource(R.string.brink_a11y_bold_text_help),
            experience.boldText, enabled) { on -> BrinkExperience.update(context) { it.copy(boldText = on) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_a11y_manual_transcript), stringResource(R.string.brink_a11y_manual_transcript_help),
            experience.manualTranscript, enabled) { on -> BrinkExperience.update(context) { it.copy(manualTranscript = on) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_a11y_extended_undo), stringResource(R.string.brink_a11y_extended_undo_help),
            experience.extendedUndo, enabled) { on -> BrinkExperience.update(context) { it.copy(extendedUndo = on) } }
        BrinkSettingsAction(stringResource(R.string.brink_a11y_system), stringResource(R.string.brink_a11y_system_help),
            BrinkSymbols.Settings, enabled) {
            try {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        }
    }
}
