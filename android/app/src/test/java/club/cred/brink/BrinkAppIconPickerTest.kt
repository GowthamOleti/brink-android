package club.cred.brink

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class BrinkAppIconPickerTest {
    @Test fun eachPickerOptionRendersTheActualLauncherArtwork() {
        val context = RuntimeEnvironment.getApplication()
        val launcher = context.packageManager
        BrinkAppIcon.entries.forEach { option ->
            val component = ComponentName(context.packageName, option.alias)
            val info = launcher.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(option.alias, option.artwork, info.iconResource)
            assertTrue(option.alias, context.getDrawable(option.artwork) is AdaptiveIconDrawable)
        }
        assertEquals(BrinkAppIcon.entries.size, BrinkAppIcon.entries.map { it.artwork }.toSet().size)
    }

    @Test fun applyingAnOptionMakesItTheOnlyEnabledLauncherAlias() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals(BrinkAppIcon.Default, BrinkAppIcons.current(context))
        BrinkAppIcon.entries.reversed().forEach { chosen ->
            BrinkAppIcons.apply(context, chosen)
            assertEquals(chosen, BrinkAppIcons.current(context))
            BrinkAppIcon.entries.forEach { option ->
                val component = ComponentName(context.packageName, option.alias)
                val expected = if (option == chosen) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                assertEquals(expected, context.packageManager.getComponentEnabledSetting(component))
            }
        }
    }
}
