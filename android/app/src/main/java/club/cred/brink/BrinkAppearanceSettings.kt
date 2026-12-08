@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.drawable.toBitmap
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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Appearance, library defaults and region (Pocket Casts Appearance and Discover region settings). */
@Composable
internal fun BrinkAppearanceSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean,
    parts: Set<String> = setOf("appearance", "library")) {
    val settings = state.librarySettings
    if ("appearance" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_appearance_3907fa), stringResource(R.string.brink_ui_brink_stays_black_white_and_grey_artwork_supplies__fd535f)) {
        // Dark mode is not ready, so Theme and Dark Up Next are hidden rather than shown as disabled "Coming soon"
        // placeholders. The saved choices are kept and the rows come back once dark mode ships.
        val darkReady = BRINK_DARK_MODE_AVAILABLE
        if (darkReady) BrinkSettingsChoice(stringResource(R.string.brink_ui_theme_efb52e), settings.theme, BrinkThemeMode.entries,
            { it.label }, enabled) { value -> model.updateLibrarySettings { it.copy(theme = value) } }
        BrinkLanguageSettings(enabled)
        if (darkReady) BrinkSettingsSwitch(stringResource(R.string.brink_ui_dark_up_next_f0c399),
            stringResource(R.string.brink_ui_always_show_up_next_in_dark_colours_71c0c5),
            settings.darkUpNext, enabled) { value -> model.updateLibrarySettings { it.copy(darkUpNext = value) } }
        BrinkArtworkSurface.entries.forEach { surface ->
            BrinkSettingsSwitch(stringResource(R.string.brink_label_episode_artwork, brinkUiLabel(surface.label)), stringResource(R.string.brink_ui_turn_off_to_show_the_podcast_s_artwork_instead_838006),
                surface in settings.episodeArtwork, enabled) { on ->
                model.updateLibrarySettings { it.copy(episodeArtwork = if (on) it.episodeArtwork + surface else it.episodeArtwork - surface) }
            }
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_refresh_all_artwork_d6b982), stringResource(R.string.brink_ui_download_podcast_and_episode_artwork_again_329756), BrinkSymbols.Refresh, enabled) { model.refreshArtwork() }
        val context = androidx.compose.ui.platform.LocalContext.current
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            var widgetColors by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkWidgetColors.enabled(context)) }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_wallpaper_colours_for_widgets_585c30), stringResource(R.string.brink_ui_tint_brink_s_home_screen_widgets_with_your_wallpap_d96a97), widgetColors, enabled) { value ->
                widgetColors = value; BrinkWidgetColors.set(context, value); BrinkPlayerWidgets.refresh(context)
            }
        }
        BrinkAppIconSetting(enabled, model)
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

@Composable
private fun BrinkAppIconSetting(enabled: Boolean, model: BrinkViewModel) {
    val context = LocalContext.current
    val paywall = LocalBrinkPlusPaywall.current
    var current by remember { mutableStateOf(BrinkAppIcons.current(context)) }
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.brink_ui_app_icon_56244b)
    BrinkSettingsAction(title, brinkUiLabel(current.label), BrinkSymbols.Palette, enabled) { open = true }
    if (open) BrinkAppIconPicker(title, current, { open = false }) { chosen ->
        if (chosen != BrinkAppIcon.Default && !brinkPlusAllows(paywall, BrinkPlusFeature.AppIcons)) {
            open = false
            return@BrinkAppIconPicker
        }
        BrinkAppIcons.apply(context, chosen)
        current = chosen
        model.message(R.string.brink_msg_your_launcher_may_take_a_moment_to_show_52eec9)
    }
}

@Composable
private fun BrinkAppIconPicker(title: String, current: BrinkAppIcon, onDismiss: () -> Unit,
    onChoose: (BrinkAppIcon) -> Unit) {
    val context = LocalContext.current
    val size = 48.dp
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val feedback = LocalBrinkFeedback.current
    BrinkBottomSheet(title, onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            BrinkAppIcon.entries.forEach { option ->
                val selected = option == current
                val artwork = remember(context, option, pixels) {
                    requireNotNull(context.getDrawable(option.artwork)).toBitmap(pixels, pixels).asImageBitmap()
                }
                ListItem(
                    selected = selected,
                    onClick = {
                        if (!selected) {
                            feedback(BrinkHaptic.Selection)
                            onChoose(option)
                        }
                        dismiss()
                    },
                    leadingContent = { Image(artwork, contentDescription = null, Modifier.size(size)) },
                    trailingContent = { RadioButton(selected = selected, onClick = null) },
                    modifier = Modifier.heightIn(min = 64.dp).semantics { role = Role.RadioButton },
                    content = { Text(brinkUiLabel(option.label)) },
                )
            }
        }
    }
}

/** Pocket Casts app icons: one launcher alias enabled at a time; the activity itself never changes. */
enum class BrinkAppIcon(val label: String, val alias: String, @DrawableRes val artwork: Int) {
    Default("Brink orange", "club.cred.brink.LauncherDefault", R.mipmap.ic_launcher),
    Black("Black", "club.cred.brink.LauncherBlack", R.mipmap.ic_launcher_black),
    White("White", "club.cred.brink.LauncherWhite", R.mipmap.ic_launcher_white),
    Graphite("Graphite", "club.cred.brink.LauncherGraphite", R.mipmap.ic_launcher_graphite),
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
