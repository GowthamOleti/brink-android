package club.cred.brink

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
    if ("appearance" in parts) BrinkSettingsSection("Appearance", "Brink stays black, white and grey; artwork supplies the colour.") {
        BrinkSettingsChoice("Theme", settings.theme, BrinkThemeMode.entries, { it.label }, enabled) { value -> model.updateLibrarySettings { it.copy(theme = value) } }
        BrinkSettingsSwitch("Dark Up Next", "Always show Up Next in dark colours", settings.darkUpNext, enabled) { value -> model.updateLibrarySettings { it.copy(darkUpNext = value) } }
        BrinkArtworkSurface.entries.forEach { surface ->
            BrinkSettingsSwitch("Episode artwork: ${surface.label}", "Turn off to show the podcast's artwork instead",
                surface in settings.episodeArtwork, enabled) { on ->
                model.updateLibrarySettings { it.copy(episodeArtwork = if (on) it.episodeArtwork + surface else it.episodeArtwork - surface) }
            }
        }
        BrinkSettingsAction("Refresh all artwork", "Download podcast and episode artwork again", Icons.Default.Refresh, enabled) { model.refreshArtwork() }
        val context = androidx.compose.ui.platform.LocalContext.current
        var icon by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkAppIcons.current(context)) }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            var widgetColors by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(BrinkWidgetColors.enabled(context)) }
            BrinkSettingsSwitch("Wallpaper colours for widgets", "Tint Brink's home-screen widgets with your wallpaper colours", widgetColors, enabled) { value ->
                widgetColors = value; BrinkWidgetColors.set(context, value); BrinkPlayerWidgets.refresh(context)
            }
        }
        BrinkSettingsChoice("App icon", icon, BrinkAppIcon.entries, { it.label }, enabled) { value ->
            BrinkAppIcons.apply(context, value); icon = value
            model.message("Your launcher may take a moment to show the new icon")
        }
    }
    if ("library" in parts) BrinkSettingsSection("Library") {
        BrinkSettingsSwitch("Show archived episodes", "Include archived episodes in each show's Episodes list by default", settings.showArchived, enabled) { value ->
            model.updateLibrarySettings { it.copy(showArchived = value) }
        }
        BrinkSettingsChoice("Discover and search region", settings.region, listOf("") + BrinkRegions.codes, BrinkRegions::label, enabled) { value ->
            model.updateLibrarySettings { it.copy(region = value) }
        }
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
