package club.cred.brink

import android.view.KeyEvent
import android.view.KeyEvent.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrinkDesktopShortcutsTest {
    private fun command(key: Int, modifiers: Int = META_CTRL_LEFT_ON, action: Int = ACTION_DOWN, repeat: Int = 0) =
        BrinkDesktopCommand.from(KeyEvent(0, 0, action, key, repeat, modifiers))

    @Test fun ctrlTabsAndSearchOnly() {
        assertEquals(BrinkDesktopCommand.Inbox, command(KEYCODE_1))
        assertEquals(BrinkDesktopCommand.UpNext, command(KEYCODE_2))
        assertEquals(BrinkDesktopCommand.Library, command(KEYCODE_3))
        assertEquals(BrinkDesktopCommand.Search, command(KEYCODE_4))
        assertEquals(BrinkDesktopCommand.Playlists, command(KEYCODE_5))
        assertEquals(BrinkDesktopCommand.FocusSearch, command(KEYCODE_K))
        assertNull(command(KEYCODE_K, 0))
        assertNull(command(KEYCODE_K, META_CTRL_ON or META_SHIFT_ON))
        assertNull(command(KEYCODE_C))
        assertNull(command(KEYCODE_MEDIA_PLAY_PAUSE))
        assertNull(command(KEYCODE_K, action = ACTION_UP))
        assertNull(command(KEYCODE_K, repeat = 1))
    }
}
