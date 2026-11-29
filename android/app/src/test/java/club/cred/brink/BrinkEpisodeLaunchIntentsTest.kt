package club.cred.brink

import android.app.Application
import android.app.PendingIntent
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkEpisodeLaunchIntentsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun intent(id: String = "episode:தமிழ்/🎧") = BrinkEpisodeLaunchIntents.intent(context, id)
        .setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.MainActivity")).setPackage(BuildConfig.APPLICATION_ID)
    @Test fun opaqueUnicodeIdsRoundtripWithoutVoiceOrAutoplay() {
        val intent = intent()
        val request = requireNotNull(BrinkExternalLaunchIntents.parse(intent))
        assertEquals(BrinkShortcutTarget.Episode("episode:தமிழ்/🎧"), request.target)
        assertNull(request.voiceQuery)
        assertEquals(setOf(BrinkEpisodeLaunchIntents.EPISODE), intent.extras!!.keySet())
        assertNotEquals(request.token, requireNotNull(BrinkExternalLaunchIntents.parse(intent)).token)
        assertNull(BrinkLauncherShortcuts.parse(intent))
    }
    @Test fun invalidIdsAndTamperedDestinationIdentityAreRejected() {
        listOf("", " ", "bad\nepisode", "bad\u0000id", "a".repeat(4097), "\uD800", "\uDC00").forEach {
            assertFalse(BrinkEpisodeLaunchIntents.validId(it))
            assertThrows(IllegalArgumentException::class.java) { BrinkEpisodeLaunchIntents.intent(context, it) }
        }
        val base = intent("one")
        listOf(Intent(base).putExtra(BrinkEpisodeLaunchIntents.EPISODE, "two"),
            Intent(base).putExtra(BrinkEpisodeLaunchIntents.EPISODE, 12),
            Intent(base).apply { removeExtra(BrinkEpisodeLaunchIntents.EPISODE) },
            Intent(base).setData(Uri.parse("https://example.com/episode")), Intent(base).setData(null),
            Intent(base).setData(Uri.parse(base.data.toString() + "?play=true")),
            Intent(base).setData(Uri.parse(base.data.toString() + "#anything"))).forEach { assertNull(BrinkExternalLaunchIntents.parse(it)) }
    }
    @Test fun wrongComponentsActionsAndAdditionalPayloadsNeverBecomeEpisodeRequests() {
        val base = intent()
        listOf(Intent(base).setComponent(null), Intent(base).setPackage(null), Intent(base).setPackage("foreign"),
            Intent(base).setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.BrinkPlaybackService")),
            Intent(base).setAction(Intent.ACTION_VIEW), Intent(base).putExtra("autoplay", true),
            Intent(base).putExtra("url", "https://example.com/audio.mp3"),
            Intent(base).apply { clipData = ClipData.newPlainText("payload", "other") }).forEach {
            assertNull(BrinkExternalLaunchIntents.parse(it))
        }
    }
    @Test fun pendingIntentsKeepSeparateTargetsWhileSameEpisodeRetainsStableIdentity() {
        val one = BrinkEpisodeLaunchIntents.pendingIntent(context, "one")
        val two = BrinkEpisodeLaunchIntents.pendingIntent(context, "two")
        assertNotEquals(one, two)
        assertEquals(one, BrinkEpisodeLaunchIntents.pendingIntent(context, "one"))
        for ((pending, id) in listOf(one to "one", two to "two")) {
            val shadow = Shadows.shadowOf(pending)
            assertTrue(shadow.isActivity)
            assertTrue(shadow.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            assertEquals(BrinkShortcutTarget.Episode(id), BrinkEpisodeLaunchIntents.parse(shadow.savedIntent)!!.target)
        }
    }
    @Test fun notificationTagsDoNotInheritJavaShowHashCollisions() {
        assertEquals("FB".hashCode(), "Ea".hashCode())
        assertNotEquals(BrinkEpisodeLaunchIntents.notificationTag("FB"), BrinkEpisodeLaunchIntents.notificationTag("Ea"))
        assertEquals(BrinkEpisodeLaunchIntents.notificationTag("show"), BrinkEpisodeLaunchIntents.notificationTag("show"))
    }
}
