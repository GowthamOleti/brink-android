package club.cred.brink

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrinkLauncherRoutingTest {
    @Test fun allIconAliasesUseTheSameForwardingActivity() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        BrinkAppIcon.entries.forEach { icon ->
            val info = context.packageManager.getActivityInfo(
                ComponentName(context.packageName, icon.alias), PackageManager.MATCH_DISABLED_COMPONENTS,
            )
            assertEquals(BrinkLauncherActivity::class.java.name, info.targetActivity)
        }
    }

    @Test fun forwardingActivityStartsTheStableMainTaskAndFinishes() {
        val activity = Robolectric.buildActivity(BrinkLauncherActivity::class.java).create().get()
        val launch = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(Intent.CATEGORY_LAUNCHER in launch.categories.orEmpty())
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(activity.isFinishing)
    }
}
