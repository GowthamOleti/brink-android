@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.res.ResourcesCompat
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun BrinkAppearanceSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val settings = state.librarySettings
    val feedback = LocalBrinkFeedback.current
    if (BRINK_DARK_MODE_AVAILABLE) {
        val title = stringResource(R.string.brink_ui_theme_efb52e)
        Column(Modifier.selectableGroup().brinkSettingsTarget(title)) {
            BrinkSettingsSection(title, stringResource(R.string.brink_p15_ex_appearance_footnote), icon = BrinkSymbols.Palette) {
                BrinkThemeMode.entries.forEach { mode ->
                    val checked = settings.theme == mode
                    ListItem(
                        selected = checked, enabled = enabled,
                        onClick = {
                            if (!checked) {
                                feedback(BrinkHaptic.Selection)
                                model.updateLibrarySettings { it.copy(theme = mode) }
                            }
                        },
                        modifier = Modifier.heightIn(min = 72.dp).semantics { role = Role.RadioButton },
                        leadingContent = { BrinkThemePreview(mode) },
                        content = { Text(brinkUiLabel(mode.label), style = MaterialTheme.typography.titleMedium) },
                        trailingContent = { RadioButton(selected = checked, onClick = null, enabled = enabled) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                }
            }
        }
    }
    BrinkSettingsSection(stringResource(R.string.brink_ui_display_34e108), icon = BrinkSymbols.ViewAgenda) {
        if (BRINK_DARK_MODE_AVAILABLE) BrinkSettingsSwitch(stringResource(R.string.brink_ui_dark_up_next_f0c399),
            stringResource(R.string.brink_ui_always_show_up_next_in_dark_colours_71c0c5),
            settings.darkUpNext, enabled) { value -> model.updateLibrarySettings { it.copy(darkUpNext = value) } }
        BrinkAppIconSetting(enabled, model)
        BrinkSettingsAction(stringResource(R.string.brink_ui_refresh_all_artwork_d6b982),
            stringResource(R.string.brink_ui_download_podcast_and_episode_artwork_again_329756),
            BrinkSymbols.Refresh, enabled) { model.refreshArtwork() }
    }
}

@Composable
private fun BrinkThemePreview(mode: BrinkThemeMode) {
    Canvas(Modifier.size(width = 52.dp, height = 38.dp)) {
        val radius = CornerRadius(8.dp.toPx())
        fun preview(paper: Color, ink: Color) {
            drawRoundRect(paper, cornerRadius = radius)
            drawRoundRect(ink.copy(alpha = .35f), cornerRadius = radius, style = Stroke(1.dp.toPx()))
            drawCircle(ink, 4.dp.toPx(), Offset(11.dp.toPx(), 11.dp.toPx()))
            drawRoundRect(ink, Offset(19.dp.toPx(), 9.dp.toPx()), Size(25.dp.toPx(), 4.dp.toPx()), radius)
            drawRoundRect(ink.copy(alpha = .22f), Offset(7.dp.toPx(), 20.dp.toPx()), Size(38.dp.toPx(), 11.dp.toPx()), radius)
        }
        if (mode != BrinkThemeMode.Dark) preview(Color.White, Color.Black)
        if (mode != BrinkThemeMode.Light) {
            clipRect(left = if (mode == BrinkThemeMode.System) size.width / 2 else 0f) {
                preview(Color.Black, Color.White)
            }
        }
    }
}

@Composable
internal fun BrinkBottomPlayerStyleSettings(selected: BrinkBottomPlayerStyle, enabled: Boolean,
    onSelect: (BrinkBottomPlayerStyle) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val gestures = brinkHasGestureNavigation()
    val effectiveStyle = if (gestures) selected else BrinkBottomPlayerStyle.Classic
    Column(Modifier.selectableGroup()) {
        BrinkSettingsSection(stringResource(R.string.brink_bottom_player), icon = BrinkSymbols.PlayCircleOutline) {
            BrinkBottomPlayerStyle.entries.forEach { style ->
                val strip = style == BrinkBottomPlayerStyle.Strip
                val checked = style == effectiveStyle
                val available = enabled && (!strip || gestures)
                ListItem(selected = checked, enabled = available, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    onClick = {
                        if (!checked) {
                            feedback(BrinkHaptic.Selection)
                            onSelect(style)
                        }
                    },
                    content = { Text(stringResource(if (strip) R.string.brink_player_strip else R.string.brink_player_classic)) },
                    supportingContent = { Text(stringResource(when {
                        !strip -> R.string.brink_player_classic_description
                        !gestures -> R.string.brink_player_strip_requires_gestures
                        else -> R.string.brink_player_strip_description
                    })) },
                    leadingContent = { BrinkBottomPlayerPreview(style) },
                    trailingContent = { RadioButton(selected = checked, onClick = null, enabled = available) },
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
    val resources = LocalResources.current
    val size = 48.dp
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val feedback = LocalBrinkFeedback.current
    BrinkBottomSheet(title, onDismiss, headerIcon = BrinkSymbols.Palette) { dismiss ->
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth().selectableGroup()) {
            BrinkAppIcon.entries.forEach { option ->
                val selected = option == current
                val artwork = remember(resources, option, pixels) {
                    requireNotNull(ResourcesCompat.getDrawable(resources, option.artwork, null))
                        .toBitmap(pixels, pixels).asImageBitmap()
                }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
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
                    modifier = Modifier.heightIn(min = 64.dp).semantics {
                        role = Role.RadioButton
                        this.selected = selected
                    },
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
