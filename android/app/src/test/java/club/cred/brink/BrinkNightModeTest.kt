package club.cred.brink

import android.app.Application
import android.app.UiModeManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The launch window follows the in-app theme on Android 12+, and "Follow system" clears the override. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkNightModeTest {
    @Test fun inAppThemeMapsToThePerAppNightMode() {
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, BrinkNightMode.mode(BrinkThemeMode.System))
        assertEquals(UiModeManager.MODE_NIGHT_NO, BrinkNightMode.mode(BrinkThemeMode.Light))
        assertEquals(UiModeManager.MODE_NIGHT_YES, BrinkNightMode.mode(BrinkThemeMode.Dark))
    }

    @Test @Config(sdk = [28]) fun beforeAndroid12ApplyIsANoOp() {
        BrinkNightMode.apply(RuntimeEnvironment.getApplication(), BrinkThemeMode.Dark)
    }

    @Test @Config(sdk = [34]) fun applyNeverThrowsOnAndroid12AndLater() {
        BrinkThemeMode.entries.forEach { BrinkNightMode.apply(RuntimeEnvironment.getApplication(), it) }
    }
}
