package club.cred.brink.wear

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkWatchCatalogStoreTest {
    private lateinit var store: BrinkWatchCatalogStore
    private val podcast = WatchPodcast("https://example.com/feed", "Podcast")
    private val episode = WatchPodcastEpisode(podcast, "https://example.com/item.mp3", "guid", "Episode")

    @Before fun open() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("watch-podcasts.db")
        store = BrinkWatchCatalogStore(context)
    }

    @After fun close() { store.close() }

    @Test fun offlineQueueEditsSurviveRestartAndMergeWithAPagedPhoneAddition() {
        val scope = "google:owner"
        store.prepareScope(scope)
        val other = episode.copy(audio = "https://example.com/other.mp3")
        assertTrue(store.editQueue(episode, "last"))
        val first = store.batch()
        store.close()
        store = BrinkWatchCatalogStore(RuntimeEnvironment.getApplication())
        assertEquals(first.mutations.toString(), store.batch().mutations.toString())
        assertEquals(episode.id, store.sharedQueue().single().id)
        val key = watchDigest(other.audio)
        val incoming = mutation("queue", "item:$key", club.cred.brink.BrinkQueueDelta.edit(key, "last", other.wire(0, false)), 10)
        store.apply(scope, first, JSONObject().put("cursor", 1).put("changes", JSONArray().put(remote(incoming))))
        assertEquals(listOf(other.id, episode.id), store.sharedQueue().map { it.id })
        assertTrue(store.editQueue(episode, "remove"))
        store.apply(scope, store.batch(), JSONObject().put("cursor", 2).put("changes",
            JSONArray().put(remote(first.mutations.getJSONObject(0)))))
        assertEquals(listOf(other.id), store.sharedQueue().map { it.id })
        val removal = store.batch()
        assertEquals(1, removal.mutations.length())
        store.apply(scope, removal, JSONObject().put("cursor", 3).put("changes",
            JSONArray().put(remote(removal.mutations.getJSONObject(0)))))
        assertFalse(store.pending())
        assertEquals(other.id, store.sharedQueue().single().id)
        assertFalse(store.editQueue(episode.copy(audio = "https://example.com/ep.mp3?token=private"), "last"))
    }

    @Test fun offlineOrderSurvivesReopenAndNeverReusesDeletedCopies() {
        val context = RuntimeEnvironment.getApplication()
        BrinkWatchControls.preferences(context).edit().clear().commit()
        val library = BrinkWatchLibrary(java.nio.file.Files.createTempDirectory("offline-order").toFile())
        fun add(id: String): BrinkWatchEpisode {
            library.add(club.cred.brink.wear.protocol.BrinkRemoteEpisode(id, id, "Show", 90000, "https://example.com/$id.mp3"), 1)
            library.update(id) { it.copy(state = BrinkWatchDownloadState.Ready) }
            return requireNotNull(library.find(id))
        }
        val a = add("a")
        val b = add("b")
        val queue = BrinkWatchQueue(context, library)
        queue.continueFromPhone(a, listOf("a", "missing", "b", "b"))
        assertEquals(listOf(b), queue.entries())
        queue.continueFromPhone(a, emptyList())
        assertEquals(listOf(b), queue.entries())
        queue.remove(b.replica)
        queue.add(a, false)
        queue.add(b, false)
        queue.add(b, true)
        assertEquals(listOf(b, a), queue.entries())
        val reopened = BrinkWatchQueue(context, library)
        assertEquals(listOf(b, a), reopened.entries())
        library.remove("a")
        add("a")
        assertEquals(listOf(b), reopened.entries())
        reopened.remove(b.replica)
        assertTrue(reopened.entries().isEmpty())
    }

    @Test fun homeResumesTheNewestUnfinishedEpisodeOtherThanThePlayer() {
        val items = (1..5).map { episode.copy(audio = "https://example.com/$it.mp3", durationMs = 60_000) }
        items.forEachIndexed { index, item ->
            store.remember(item)
            store.record(item.id, listOf(10_000L, 20_000L, 60_000L, 0L, 30_000L)[index], index == 4, 100L + index)
        }
        assertEquals(items[1].id, store.recentUnfinished(null)?.episode?.id)
        assertEquals(10_000L, store.recentUnfinished(items[1].id)?.position?.resumeMs)
        store.record(items[0].id, 0, true, 200)
        assertNull(store.recentUnfinished(items[1].id))
    }

    @Test fun aFollowChangedWhileSyncRunsStaysInTheOutbox() {
        assertTrue(store.bindAccount("owner"))
        store.prepareScope("google:owner")
        store.follow(podcast, true)
        val sent = store.batch()
        store.follow(podcast, false)
        store.apply("google:owner", sent, JSONObject().put("cursor", 1).put("changes", JSONArray()
            .put(remote(sent.mutations.getJSONObject(0)))))
        assertFalse(store.followed(podcast))
        val remaining = store.batch()
        assertEquals(1L, remaining.cursor)
        assertEquals("delete", remaining.mutations.getJSONObject(0).getString("operation"))
        assertFalse(store.bindAccount("other owner"))
    }

    @Test fun aRemoteResumeSurvivesCacheEvictionAndOlderChanges() {
        store.prepareScope("google:owner")
        val sent = store.batch()
        val latest = mutation("history", episode.id, episode.wire(12_000, false), 1000)
        val earlier = mutation("history", episode.id, episode.wire(2000, false), 500)
        store.apply("google:owner", sent, JSONObject().put("cursor", 2).put("changes",
            JSONArray().put(remote(latest)).put(remote(earlier))))
        assertEquals(12_000L, store.position(episode.id).resumeMs)
        assertEquals(12_000L, store.remotePosition(episode.id)?.resumeMs)
        assertEquals(1L, store.remoteHistory.value)
        assertEquals("Episode", store.episode(episode.id)?.title)
        assertFalse(store.pending())
        store.record(episode.id, 5000, false, 2000)
        assertNull(store.remotePosition(episode.id))
    }

    @Test fun changingScopeSeedsFollowsAndPositionsWithoutCopyingTombstones() {
        store.prepareScope("google:owner")
        store.follow(podcast, true)
        store.follow(WatchPodcast("https://example.com/removed", "Removed"), true)
        store.follow(WatchPodcast("https://example.com/removed", "Removed"), false)
        store.remember(episode)
        store.record(episode.id, 22_000, false, 1000)
        store.prepareScope("linked")
        assertEquals(setOf("follow", "history"), (0 until 2).map {
            store.batch().mutations.getJSONObject(it).getString("entityType")
        }.toSet())
        assertEquals(2, store.batch().mutations.length())
    }

    private fun mutation(kind: String, id: String, payload: JSONObject, at: Long) = JSONObject()
        .put("id", "mutation-$at").put("entityType", kind).put("entityID", id).put("operation", "upsert")
        .put("clientModifiedAt", Instant.ofEpochMilli(at).toString()).put("payload", payload)

    private fun remote(mutation: JSONObject): JSONObject = JSONObject(mutation.toString())
        .put("mutationID", mutation.getString("id")).put("deviceID", "other-device")
}
