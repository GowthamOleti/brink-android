package club.cred.brink

import android.app.UiModeManager
import android.content.Context
import android.os.Build

/**
 * Android 12+ keeps a per-app night mode and uses it for the launch splash and starting window, before any
 * Brink code runs. Without it a forced Dark theme opens on a white window (and forced Light on a dark one)
 * on every cold start, and the first frames follow the system until saved settings load.
 *
 * Re-applying the same mode is a no-op. A change recreates visible activities once, as a system dark-mode
 * switch already does; navigation state is saveable.
 */
internal object BrinkNightMode {
    fun mode(theme: BrinkThemeMode): Int = when (theme) {
        // Clears the override, so the app follows the system again.
        BrinkThemeMode.System -> UiModeManager.MODE_NIGHT_AUTO
        BrinkThemeMode.Light -> UiModeManager.MODE_NIGHT_NO
        BrinkThemeMode.Dark -> UiModeManager.MODE_NIGHT_YES
    }

    fun apply(context: Context, theme: BrinkThemeMode) {
        if (Build.VERSION.SDK_INT < 31) return
        runCatching { context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(mode(theme)) }
    }
}
