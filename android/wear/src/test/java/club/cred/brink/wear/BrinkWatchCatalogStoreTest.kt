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
        assertEquals("Episode", store.episode(episode.id)?.title)
        assertFalse(store.pending())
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
