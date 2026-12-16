package club.cred.brink

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun forwardingActivityStartsMainInTheSameTaskAndFinishes() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val launcherIntent = Intent.makeMainActivity(ComponentName(context.packageName, BrinkAppIcon.Default.alias))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val activity = Robolectric.buildActivity(BrinkLauncherActivity::class.java, launcherIntent).create().get()
        val launch = shadowOf(activity).nextStartedActivity
        assertEquals(ComponentName(context, MainActivity::class.java), launch.component)
        assertNull(launch.action)
        assertTrue(launch.categories.isNullOrEmpty())
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, launch.flags)
        assertTrue(activity.isFinishing)
    }
}
