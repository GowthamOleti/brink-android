package club.cred.brink

import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf

/** Opt-in navigation keys. Do not intercept ordinary typing, editing, or media keys. */
internal enum class BrinkDesktopCommand(val keyCode: Int, val tab: BrinkTab, @StringRes val label: Int, val focusSearch: Boolean = false) {
    Inbox(KeyEvent.KEYCODE_1, BrinkTab.Inbox, R.string.brink_nav_inbox),
    UpNext(KeyEvent.KEYCODE_2, BrinkTab.UpNext, R.string.brink_ui_up_next_f9730e),
    Library(KeyEvent.KEYCODE_3, BrinkTab.Library, R.string.brink_ui_library_dc20b3),
    Search(KeyEvent.KEYCODE_4, BrinkTab.Search, R.string.brink_ui_search_49c266),
    Playlists(KeyEvent.KEYCODE_5, BrinkTab.Playlists, R.string.brink_ui_playlists_dcd0a4),
    FocusSearch(KeyEvent.KEYCODE_K, BrinkTab.Search, R.string.brink_design_search_placeholder, focusSearch = true);

    companion object {
        fun from(event: KeyEvent): BrinkDesktopCommand? {
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 ||
                !event.hasModifiers(KeyEvent.META_CTRL_ON)) return null
            return entries.firstOrNull { it.keyCode == event.keyCode }
        }
    }
}

/**
 * Space plays or pauses only when nothing in the window used the key first: a focused text field types it and a
 * focused button presses it, so the app sees just the leftover Space.
 */
internal object BrinkDesktopPlayback {
    val label = R.string.brink_ui_play_or_pause_fe13ca

    fun isPlayPause(event: KeyEvent): Boolean = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
        event.keyCode == KeyEvent.KEYCODE_SPACE && event.hasNoModifiers()
}

internal class BrinkDesktopShortcuts {
    var route: ((BrinkDesktopCommand) -> Boolean)? = null
}

internal val LocalBrinkDesktopShortcuts = staticCompositionLocalOf<BrinkDesktopShortcuts?> { null }
