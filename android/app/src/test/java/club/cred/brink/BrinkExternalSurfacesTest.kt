package club.cred.brink

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkExternalSurfacesTest {
    private lateinit var context: Context
    private val executors = mutableListOf<java.util.concurrent.ExecutorService>()
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
    }
    @After fun cleanup() {
        executors.forEach { it.shutdown(); assertTrue(it.awaitTermination(5, TimeUnit.SECONDS)) }
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    private fun writer() = BrinkPlaybackPersistence(context, Executors.newSingleThreadExecutor().also(executors::add))
    private fun episode(id: String) = Episode(id, "show", "Episode $id", "Show", "",
        "https://example.com/$id.mp3", 600, "Today", R.drawable.vergecast)
    private fun save(vararg ids: String) = BrinkRepository(context).saveShows(listOf(
        Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, ids.map(::episode))))

    @Test fun importedAudioIsEligibleForTheSameResumeShortcutAsPublisherEpisodes() {
        val local = episode("imported").copy(showId = "local-files", audio = "content://club.cred.brink/imported")
        BrinkRepository(context).saveShows(listOf(Show("local-files", "Files", "", "", "", R.drawable.vergecast, listOf(local))))
        assertFalse(BrinkCatalogStore.containsEpisode(context, local.id)) // Portable export deliberately excludes local files.
        assertTrue(BrinkLauncherShortcuts.canResume(context, local.id))
        assertFalse(BrinkLauncherShortcuts.canResume(context, null))
        assertFalse(BrinkLauncherShortcuts.canResume(context, "missing"))
    }
    @Test fun artworkUrisRoundTripUnicodeAndOpaqueIdsWithoutPublisherUrls() {
        val authority = "${context.packageName}.auto.artwork"
        listOf("episode-🎧-தமிழ்", "feed:https://publisher.example/a?x=1#part", "../opaque/id", "界".repeat(4096)).forEach { id ->
            val episode = BrinkAutoArtworkProvider.episodeUri(context, id)
            val show = BrinkAutoArtworkProvider.showUri(context, id)
            assertEquals(BrinkAutoArtworkProvider.Target(false, id), BrinkAutoArtworkProvider.target(episode, authority))
            assertEquals(BrinkAutoArtworkProvider.Target(true, id), BrinkAutoArtworkProvider.target(show, authority))
            assertNull(episode.query); assertNull(episode.fragment)
            assertFalse(episode.toString().contains("publisher.example"))
        }
    }
    @Test fun artworkParserRejectsMalformedEncodingTraversalWrongAuthorityAndArbitraryPaths() {
        val authority = "${context.packageName}.auto.artwork"
        val base = "content://$authority"
        val invalid = listOf("$base/episode/..", "$base/episode/%2e%2e", "$base/episode/abc/extra",
            "$base/audio/YQ", "$base/episode/YQ==", "$base/episode/YR", "$base/episode/_w",
            "$base/episode/AA", "$base/episode/", "$base/episode/YQ?url=https://example.com",
            "$base/episode/YQ#fragment", "file://$authority/episode/YQ", "content://foreign/episode/YQ")
        invalid.forEach { assertNull(it, BrinkAutoArtworkProvider.target(Uri.parse(it), authority)) }
    }
    @Test fun artworkWritesAreRejectedBeforeProviderContextOrStorageIsAccessed() {
        val provider = BrinkAutoArtworkProvider() // Deliberately unattached: context must not be required.
        val uri = Uri.parse("content://invalid/episode/YQ")
        listOf("w", "rw", "rwt", "wa", "").forEach { mode ->
            assertThrows(SecurityException::class.java) { provider.openFile(uri, mode) }
        }
        assertThrows(SecurityException::class.java) { provider.insert(uri, null) }
        assertThrows(SecurityException::class.java) { provider.update(uri, null, null, null) }
        assertThrows(SecurityException::class.java) { provider.delete(uri, null, null) }
    }
    @Test fun savedTimelineRestoresDespiteAnUnrelatedMalformedCatalogPreview() {
        save("current", "queued", "unrelated")
        BrinkPlaybackStore(context).save(PlaybackSnapshot("current", listOf("queued"), 12_345))
        val db = SQLiteDatabase.openDatabase(context.getDatabasePath("brink-library.db").absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        db.use {
            // Previews are stored deflated, so decode them through BrinkStorage rather than as raw text.
            val name = it.rawQuery("SELECT name FROM records WHERE name LIKE 'catalog-v3/preview/%'", null).use { rows ->
                var found: String? = null
                while (rows.moveToNext()) rows.getString(0).let { preview ->
                    if (JSONObject(BrinkStorage.read(context, preview)!!).optString("id") == "unrelated") found = preview
                }
                requireNotNull(found) { "Fixture must corrupt a real unrelated preview" }
            }
            it.execSQL("UPDATE records SET value = ? WHERE name = ?", arrayOf("{malformed", name))
        }
        BrinkCatalogStore.clearMemory()
        val plan = requireNotNull(writer().restorePlan().get(5, TimeUnit.SECONDS))
        assertEquals(listOf("current", "queued"), plan.items.map { it.mediaId })
        assertEquals(12_345L, plan.positionMs)
        // Proves the poison is observable by a whole-catalogue reader, rather than a no-op corruption.
        assertTrue(runCatching { BrinkCatalogStore.show(context, "show") }.isFailure)
    }
    @Test fun detachedQueueRequiresExplicitResumeAndUsesFirstEpisodesSavedPosition() {
        save("first", "second")
        BrinkProgress(context).record("first", 23_456, 0)
        BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("first", "second"), 999))
        val writer = writer()
        assertNull(writer.restorePlan().get(5, TimeUnit.SECONDS))
        val plan = requireNotNull(writer.restorePlan(includeDetachedQueue = true).get(5, TimeUnit.SECONDS))
        assertEquals(listOf("first", "second"), plan.items.map { it.mediaId })
        assertEquals(23_456L, plan.positionMs)
        BrinkProgress(context).markCompleted("first", true)
        assertEquals(0L, requireNotNull(writer.restorePlan(true).get(5, TimeUnit.SECONDS)).positionMs)
        assertEquals(PlaybackSnapshot(null, listOf("first", "second"), 999), BrinkPlaybackStore(context).snapshot())
    }
    @Test fun restorePreservesMoreThanOneHundredSavedQueueItemsInOrder() {
        val ids = (0..150).map { "episode-$it" }
        save(*ids.toTypedArray())
        BrinkPlaybackStore(context).save(PlaybackSnapshot(ids.first(), ids.drop(1), 700))
        val plan = requireNotNull(writer().restorePlan().get(5, TimeUnit.SECONDS))
        assertEquals(ids, plan.items.map { it.mediaId })
        assertEquals(151, plan.items.size)
        assertEquals(700L, plan.positionMs)
    }
}
