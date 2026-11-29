@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Appearance, library defaults and region (Pocket Casts Appearance and Discover region settings). */
@Composable
internal fun BrinkAppearanceSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean,
    parts: Set<String> = setOf("appearance", "library")) {
    val settings = state.librarySettings
    if ("appearance" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_appearance_3907fa), stringResource(R.string.brink_ui_brink_stays_black_white_and_grey_artwork_supplies__fd535f)) {
        BrinkSettingsChoice(stringResource(R.string.brink_ui_theme_efb52e), settings.theme, BrinkThemeMode.entries, { it.label }, enabled) { value -> model.updateLibrarySettings { it.copy(theme = value) } }
        val languageContext = androidx.compose.ui.platform.LocalContext.current
        var language by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkAppLanguages.current(languageContext)) }
        val deviceLanguageLabel = stringResource(R.string.brink_ui_device_language_1dd661)
        BrinkSettingsChoice(stringResource(R.string.brink_ui_app_language_b8352b), language, BrinkAppLanguages.tags,
            { BrinkAppLanguages.label(it, deviceLanguageLabel) }, enabled) { value ->
            language = value; BrinkAppLanguages.apply(languageContext, value)
        }
        androidx.compose.material3.Text("Shared controls are translated. Some Brink descriptions remain in English.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_dark_up_next_f0c399), stringResource(R.string.brink_ui_always_show_up_next_in_dark_colours_71c0c5), settings.darkUpNext, enabled) { value -> model.updateLibrarySettings { it.copy(darkUpNext = value) } }
        BrinkArtworkSurface.entries.forEach { surface ->
            BrinkSettingsSwitch(stringResource(R.string.brink_label_episode_artwork, surface.label), stringResource(R.string.brink_ui_turn_off_to_show_the_podcast_s_artwork_instead_838006),
                surface in settings.episodeArtwork, enabled) { on ->
                model.updateLibrarySettings { it.copy(episodeArtwork = if (on) it.episodeArtwork + surface else it.episodeArtwork - surface) }
            }
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_refresh_all_artwork_d6b982), stringResource(R.string.brink_ui_download_podcast_and_episode_artwork_again_329756), Icons.Default.Refresh, enabled) { model.refreshArtwork() }
        val context = androidx.compose.ui.platform.LocalContext.current
        var icon by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkAppIcons.current(context)) }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            var widgetColors by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkWidgetColors.enabled(context)) }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_wallpaper_colours_for_widgets_585c30), stringResource(R.string.brink_ui_tint_brink_s_home_screen_widgets_with_your_wallpap_d96a97), widgetColors, enabled) { value ->
                widgetColors = value; BrinkWidgetColors.set(context, value); BrinkPlayerWidgets.refresh(context)
            }
        }
        BrinkSettingsChoice(stringResource(R.string.brink_ui_app_icon_56244b), icon, BrinkAppIcon.entries, { it.label }, enabled) { value ->
            BrinkAppIcons.apply(context, value); icon = value
            model.message("Your launcher may take a moment to show the new icon")
        }
    }
    if ("library" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_library_dc20b3)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_show_archived_episodes_3ddea7), stringResource(R.string.brink_ui_include_archived_episodes_in_each_show_s_episodes__6b8d7b), settings.showArchived, enabled) { value ->
            model.updateLibrarySettings { it.copy(showArchived = value) }
        }
        BrinkSettingsChoice(stringResource(R.string.brink_ui_discover_and_search_region_7c735e), settings.region, listOf("") + BrinkRegions.codes, BrinkRegions::label, enabled) { value ->
            model.updateLibrarySettings { it.copy(region = value) }
        }
    }
}

@Composable
internal fun BrinkBottomPlayerStyleSettings(selected: BrinkBottomPlayerStyle, enabled: Boolean,
    onSelect: (BrinkBottomPlayerStyle) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.selectableGroup()) {
        BrinkSettingsSection(stringResource(R.string.brink_bottom_player)) {
            BrinkBottomPlayerStyle.entries.forEach { style ->
                val strip = style == BrinkBottomPlayerStyle.Strip
                val checked = style == selected
                ListItem(selected = checked, enabled = enabled,
                    onClick = {
                        if (!checked) {
                            feedback(BrinkHaptic.Selection)
                            onSelect(style)
                        }
                    },
                    content = { Text(stringResource(if (strip) R.string.brink_player_strip else R.string.brink_player_classic)) },
                    supportingContent = { Text(stringResource(if (strip) R.string.brink_player_strip_description else R.string.brink_player_classic_description)) },
                    leadingContent = { BrinkBottomPlayerPreview(style) },
                    trailingContent = { RadioButton(selected = checked, onClick = null, enabled = enabled) },
                    modifier = Modifier.heightIn(min = 64.dp).semantics { role = Role.RadioButton },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        }
    }
}

/** Small layout previews use only shapes so both choices can be compared without loading a player. */
@Composable
private fun BrinkBottomPlayerPreview(style: BrinkBottomPlayerStyle) {
    val (background, ink) = brinkPastelPair(style.ordinal)
    val strip = style == BrinkBottomPlayerStyle.Strip
    Canvas(Modifier.size(width = 52.dp, height = 38.dp)) {
        drawRoundRect(background, cornerRadius = CornerRadius(8.dp.toPx()))
        val navTop = if (strip) 8.dp.toPx() else 23.dp.toPx()
        val inset = 5.dp.toPx()
        drawRoundRect(ink.copy(alpha = .2f), Offset(inset, navTop), Size(size.width - inset * 2, 10.dp.toPx()),
            CornerRadius(5.dp.toPx()))
        repeat(4) { index ->
            drawCircle(ink, 1.5.dp.toPx(), Offset(size.width * (index + 1) / 5, navTop + 5.dp.toPx()))
        }
        val playerLeft = if (strip) 2.dp.toPx() else inset
        val playerTop = if (strip) 21.dp.toPx() else 6.dp.toPx()
        drawRoundRect(ink, Offset(playerLeft, playerTop), Size(size.width - playerLeft * 2, 13.dp.toPx()),
            CornerRadius(if (strip) 3.dp.toPx() else 6.dp.toPx()))
        drawRoundRect(background, Offset(playerLeft + 5.dp.toPx(), playerTop + 3.dp.toPx()), Size(7.dp.toPx(), 7.dp.toPx()),
            CornerRadius(2.dp.toPx()))
        drawCircle(background, 2.5.dp.toPx(), Offset(size.width - playerLeft - 8.dp.toPx(), playerTop + 6.5.dp.toPx()))
    }
}

/** Pocket Casts app icons: one launcher alias enabled at a time; the activity itself never changes. */
enum class BrinkAppIcon(val label: String, val alias: String) {
    Default("Brink orange", "club.cred.brink.LauncherDefault"), Black("Black", "club.cred.brink.LauncherBlack"),
    White("White", "club.cred.brink.LauncherWhite"), Graphite("Graphite", "club.cred.brink.LauncherGraphite");
}

internal object BrinkAppIcons {
    fun current(context: android.content.Context): BrinkAppIcon = BrinkAppIcon.entries.firstOrNull { icon ->
        val state = context.packageManager.getComponentEnabledSetting(android.content.ComponentName(context.packageName, icon.alias))
        state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && icon == BrinkAppIcon.Default)
    } ?: BrinkAppIcon.Default
    /** Enable the chosen alias first so a launcher entry always exists, then disable the rest. */
    fun apply(context: android.content.Context, chosen: BrinkAppIcon) {
        val pm = context.packageManager
        fun set(icon: BrinkAppIcon, on: Boolean) = pm.setComponentEnabledSetting(android.content.ComponentName(context.packageName, icon.alias),
            if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            android.content.pm.PackageManager.DONT_KILL_APP)
        set(chosen, true)
        BrinkAppIcon.entries.filter { it != chosen }.forEach { set(it, false) }
    }
}
