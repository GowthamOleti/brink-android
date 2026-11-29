package club.cred.brink

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkLauncherShortcutsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun intent(target: BrinkShortcutTarget) = BrinkLauncherShortcuts.intent(context, target)
        .setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.MainActivity")).setPackage(BuildConfig.APPLICATION_ID)

    @Test fun explicitTargetsRoundTripWithoutAutoplayForPlayerAndShow() {
        listOf(BrinkShortcutTarget.Resume, BrinkShortcutTarget.Player, BrinkShortcutTarget.UpNext,
            BrinkShortcutTarget.Search, BrinkShortcutTarget.Downloads, BrinkShortcutTarget.Show("feed:podcast/42")).forEach {
            val request = BrinkLauncherShortcuts.parse(intent(it))!!
            assertEquals(it, request.target)
            assertTrue(request.token.isNotBlank())
        }
        assertNotEquals(BrinkLauncherShortcuts.parse(intent(BrinkShortcutTarget.Resume))!!.token,
            BrinkLauncherShortcuts.parse(intent(BrinkShortcutTarget.Resume))!!.token)
    }
    @Test fun rejectsImplicitForeignUriUnknownWrongTypeAndOversizedIntents() {
        val base = intent(BrinkShortcutTarget.Search)
        val bad = listOf(
            Intent(base).setComponent(null), Intent(base).setAction(Intent.ACTION_VIEW),
            Intent(base).setComponent(ComponentName("foreign", "foreign.MainActivity")),
            Intent(base).setPackage("foreign"), Intent(base).setData(android.net.Uri.parse("https://example.com")),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, "unknown"),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, 3),
            Intent(base).putExtra(BrinkLauncherShortcuts.SHOW, "unexpected"),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, "show").putExtra(BrinkLauncherShortcuts.SHOW, 3),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, "show").putExtra(BrinkLauncherShortcuts.SHOW, " "),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, "show").putExtra(BrinkLauncherShortcuts.SHOW, "a".repeat(4097)),
            Intent(base).putExtra(BrinkLauncherShortcuts.TARGET, "show").putExtra(BrinkLauncherShortcuts.SHOW, "bad\nshow"),
        )
        bad.forEach { assertNull(BrinkLauncherShortcuts.parse(it)) }
    }
    @Test fun capacityReservesStaticSlotsAndMetadataDiffDoesNotRepublishUnchangedState() {
        assertEquals(0, BrinkLauncherShortcuts.dynamicCapacity(2, 3))
        assertEquals(0, BrinkLauncherShortcuts.dynamicCapacity(3, 3))
        assertEquals(1, BrinkLauncherShortcuts.dynamicCapacity(4, 3))
        assertEquals(1, BrinkLauncherShortcuts.dynamicCapacity(20, 3))
        assertFalse(BrinkLauncherShortcuts.shouldPublish("true:1", "true:1"))
        assertTrue(BrinkLauncherShortcuts.shouldPublish("true:1", "false:1"))
        assertTrue(BrinkLauncherShortcuts.shouldPublish(null, "true:1"))
    }
    @Test fun stalePinnedShowsDisableAndRestoredShowsEnableWithoutRepeatedUpdates() {
        assertEquals(-1, BrinkLauncherShortcuts.availabilityChange(true, false))
        assertEquals(1, BrinkLauncherShortcuts.availabilityChange(false, true))
        assertEquals(0, BrinkLauncherShortcuts.availabilityChange(false, false))
        assertEquals(0, BrinkLauncherShortcuts.availabilityChange(true, true))
    }
    @Test fun showPinsUseStableBoundedIdentityAndRetainRecoverableTarget() {
        val id = "https://feed.example.com/" + "a".repeat(4000)
        val key = BrinkLauncherShortcuts.showId(id)
        assertEquals(key, BrinkLauncherShortcuts.showId(id))
        assertEquals(75, key.length)
        assertNotEquals(key, BrinkLauncherShortcuts.showId(id + "b"))
        assertEquals(BrinkShortcutTarget.Show(id), BrinkLauncherShortcuts.parse(intent(BrinkShortcutTarget.Show(id)))!!.target)
        // A missing/restored show retains an explicit destination; app routing resolves availability.
        assertEquals(BrinkShortcutTarget.Show("removed"), BrinkLauncherShortcuts.parse(intent(BrinkShortcutTarget.Show("removed")))!!.target)
    }
    @Test fun staticResourcesContainExactlyThreeExplicitNavigationShortcuts() {
        val parser = context.resources.getXml(R.xml.brink_shortcuts)
        val targets = mutableSetOf<String>()
        var shortcuts = 0
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                if (parser.name == "shortcut") shortcuts++
                if (parser.name == "intent") {
                    assertEquals("club.cred.brink.MainActivity", parser.getAttributeValue("http://schemas.android.com/apk/res/android", "targetClass"))
                    assertEquals(BrinkLauncherShortcuts.ACTION, parser.getAttributeValue("http://schemas.android.com/apk/res/android", "action"))
                }
                if (parser.name == "extra") targets += parser.getAttributeValue("http://schemas.android.com/apk/res/android", "value")
            }
            parser.next()
        }
        parser.close()
        assertEquals(3, shortcuts)
        assertEquals(setOf("up-next", "search", "downloads"), targets)
        listOf(R.drawable.brink_shortcut_play, R.drawable.brink_shortcut_up_next, R.drawable.brink_shortcut_search,
            R.drawable.brink_shortcut_downloads, R.drawable.brink_shortcut_show).forEach { assertNotNull(context.getDrawable(it)) }
    }
}
