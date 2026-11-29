package club.cred.brink

import android.app.Application
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkVoiceLaunchTest {
    private fun voice() = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
    private fun parse(intent: Intent) = BrinkExternalLaunchIntents.parse(intent)

    @Test fun voiceSearchTrimsTextAndAcceptsImplicitOrOwnExplicitDestination() {
        val implicit = voice().putExtra(SearchManager.QUERY, "  தமிழில் technology 🎧  ")
        val request = requireNotNull(parse(implicit))
        assertEquals(BrinkShortcutTarget.Resume, request.target)
        assertEquals("தமிழில் technology 🎧", request.voiceQuery)
        assertTrue(request.token.isNotBlank())
        val explicit = Intent(implicit).setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.MainActivity"))
            .setPackage(BuildConfig.APPLICATION_ID)
        assertEquals(request.voiceQuery, requireNotNull(parse(explicit)).voiceQuery)
        assertNotEquals(request.token, requireNotNull(parse(explicit)).token)
    }
    @Test fun missingOrWhitespaceQueryResumesAndTitleIsOnlyFallbackWhenQueryIsAbsent() {
        listOf(voice(), voice().putExtra(SearchManager.QUERY, ""), voice().putExtra(SearchManager.QUERY, "   ")).forEach {
            val request = requireNotNull(parse(it))
            assertEquals(BrinkShortcutTarget.Resume, request.target)
            assertNull(request.voiceQuery)
        }
        assertEquals("Primary", requireNotNull(parse(voice().putExtra(SearchManager.QUERY, " Primary ")
            .putExtra(MediaStore.EXTRA_MEDIA_TITLE, "Other"))).voiceQuery)
        assertEquals("Fallback", requireNotNull(parse(voice().putExtra(MediaStore.EXTRA_MEDIA_TITLE, " Fallback "))).voiceQuery)
        assertNull(requireNotNull(parse(voice().putExtra(SearchManager.QUERY, " ")
            .putExtra(MediaStore.EXTRA_MEDIA_TITLE, "Must not replace explicit blank"))).voiceQuery)
    }
    @Test fun rejectsWrongActionsUrisForeignComponentsAndForeignPackages() {
        val invalid = listOf(Intent(Intent.ACTION_VIEW), Intent(Intent.ACTION_SEARCH),
            voice().setData(Uri.parse("https://example.com/audio.mp3")),
            voice().setComponent(ComponentName("foreign", "foreign.MainActivity")),
            voice().setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.BrinkPlaybackService")),
            voice().setPackage("foreign"))
        invalid.forEach { assertNull(parse(it)) }
    }
    @Test fun queriesAreTypedBoundedAndRejectEmbeddedControls() {
        listOf(voice().putExtra(SearchManager.QUERY, 42), voice().putExtra(MediaStore.EXTRA_MEDIA_TITLE, true),
            voice().putExtra(SearchManager.QUERY, "x".repeat(201)),
            voice().putExtra(SearchManager.QUERY, "podcast\nname"),
            voice().putExtra(SearchManager.QUERY, "podcast\u0000name"),
            voice().putExtra(MediaStore.EXTRA_MEDIA_TITLE, "x".repeat(201))).forEach { assertNull(parse(it)) }
        assertEquals(200, requireNotNull(parse(voice().putExtra(SearchManager.QUERY, " " + "x".repeat(200) + " "))).voiceQuery!!.length)
        // A malformed primary value cannot be laundered through a valid fallback title.
        assertNull(parse(voice().putExtra(SearchManager.QUERY, 42).putExtra(MediaStore.EXTRA_MEDIA_TITLE, "Title")))
    }
    @Test fun callerMediaUrlsAndIdsDoNotBecomePlaybackTargets() {
        val caller = voice().putExtra(SearchManager.QUERY, "Brink episode")
            .putExtra("android.intent.extra.STREAM", Uri.parse("file:///private/audio.mp3"))
            .putExtra("android.media.browse.extra.MEDIA_ID", "https://attacker.example/audio.mp3")
            .putExtra("url", "https://attacker.example/feed.xml")
            .putExtra(MediaStore.EXTRA_MEDIA_ALBUM, "Injected album")
        val request = requireNotNull(parse(caller))
        assertEquals(BrinkShortcutTarget.Resume, request.target)
        assertEquals("Brink episode", request.voiceQuery)
        assertNull(requireNotNull(parse(voice().putExtra("url", "https://attacker.example/audio.mp3"))).voiceQuery)
    }
    @Test fun typedLauncherTargetsKeepTheirDestinationsWithoutVoiceQuery() {
        val context = RuntimeEnvironment.getApplication()
        listOf(BrinkShortcutTarget.Player, BrinkShortcutTarget.Resume, BrinkShortcutTarget.UpNext,
            BrinkShortcutTarget.Search, BrinkShortcutTarget.Downloads, BrinkShortcutTarget.Show("show:42")).forEach { target ->
            val intent = BrinkLauncherShortcuts.intent(context, target)
                .setComponent(ComponentName(BuildConfig.APPLICATION_ID, "club.cred.brink.MainActivity")).setPackage(BuildConfig.APPLICATION_ID)
                .putExtra(SearchManager.QUERY, "Should not override shortcut")
            val request = requireNotNull(parse(intent))
            assertEquals(target, request.target)
            assertNull(request.voiceQuery)
        }
    }
}
