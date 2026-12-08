package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkThemeModeTest {
    @Test fun defaultAppearanceFollowsTheSystem() {
        assertTrue(brinkResolveDarkTheme(BrinkLibrarySettings().theme, systemDark = true))
        assertFalse(brinkResolveDarkTheme(BrinkLibrarySettings().theme, systemDark = false))
    }

    @Test fun explicitAppearanceOverridesTheSystem() {
        assertTrue(brinkResolveDarkTheme(BrinkThemeMode.Dark, systemDark = false))
        assertFalse(brinkResolveDarkTheme(BrinkThemeMode.Light, systemDark = true))
    }
}
