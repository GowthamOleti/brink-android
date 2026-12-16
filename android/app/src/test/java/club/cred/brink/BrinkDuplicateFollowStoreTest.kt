package club.cred.brink

import android.app.Application
import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** The merge applied to real stores: one transaction, idempotent, and nothing written when it is unsafe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDuplicateFollowStoreTest {
    private lateinit var context: Context
    private val https = "https://example.com/lenny.rss"
    private val http = "http://EXAMPLE.com/lenny.rss/"
    // The keeper is the smallest ID (see BrinkFeedIdentity.duplicateFollows).
    private val keep = "feed-a"
    private val drop = "feed-z"
    private fun k(n: Int) = "k$n"
    private fun d(n: Int) = "d$n"

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        BrinkDownloadPlaybackProtection.update(emptySet())
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    private fun episode(id: String, show: String, feed: String, n: Int, guid: String = "g$n") = Episode(id, show, "Episode $n",
        "Lenny's Podcast", "", "https://cdn.example.com/$n.mp3", 60, "", R.drawable.brink_podcast_placeholder,
        feedUrl = feed, guid = guid, publishedAt = n * 1_000L)

    private fun seed(keptGuids: List<String> = listOf("g1", "g2", "g3")) {
        val kept = Show(keep, "Lenny's Podcast", "Lenny", "Business", "About", R.drawable.brink_podcast_placeholder,
            keptGuids.mapIndexed { index, guid -> episode(k(index + 1), keep, https, index + 1, guid) }, https, "https://img/a.jpg")
        val dropped = Show(drop, "Lenny's Podcast", "Lenny", "Business", "", R.drawable.brink_podcast_placeholder,
            (1..3).map { episode(d(it), drop, http, it) }, http)
        BrinkCatalogStore.save(context, listOf(kept, dropped))
        val native = BrinkStorage.preferences(context, "brink-native")
        check(native.edit().putStringSet("followed", setOf(keep, drop)).putStringSet("liked", setOf(d(1)))
            .putString("playlists", JSONArray().put(JSONObject().put("id", "p").put("name", "Mix")
                .put("episodes", JSONArray(listOf(k(3), d(3), d(1))))).toString()).commit())
        BrinkProgress(context).record(d(2), 42_000, 60_000)
        BrinkBookmarksStore(context).add(Bookmark(d(1), 5_000, "a note"))
        BrinkArchiveStore(context).archive(listOf(d(3)))
        BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf(d(1), k(2), d(2)), 0))
    }

    private fun store(downloads: BrinkDownloads = BrinkDownloads(context)) = BrinkDuplicateFollowStore(context, downloads)
    private fun merge() = BrinkFeedIdentity.duplicateFollows(BrinkCatalogStore.headers(context).orEmpty(),
        BrinkStorage.stringSet(context, "brink-native", "followed")) { false }.single()
    private fun plan(store: BrinkDuplicateFollowStore) = (store.plan(merge()) as BrinkDuplicateFollowMerge.Decision.Merge).plan

    /** A finished offline copy of [id], recorded the way a completed or relocated download is. */
    private fun downloaded(downloads: BrinkDownloads, id: String): File {
        val folder = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)).apply { mkdirs() }
        val file = File(folder, BrinkDownloadCopyStore.filename(id)).apply { writeBytes(ByteArray(2_048) { 7 }) }
        val evidence = requireNotNull(BrinkDownloadCopyStore.evidence(context, id, file))
        BrinkStorage.transaction(context) {
            requireNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, 41, evidence, requireNotNull(BrinkDownloadCopyStore.deviceOwner(context))))
            check(BrinkStorage.preferences(context, "brink-downloads").edit().putString("ids", JSONObject().put(id, -2L).toString()).commit())
        }
        assertNotNull(downloads.completedCopy(id))
        return file
    }

    @Test fun anAutomaticFoldKeepsTheSyncEditTimes() {
        seed()
        val before = BrinkStorage.syncEditTimes(context).toString()
        assertTrue("seeding should have stamped edits", BrinkStorage.syncEditTimes(context).length() > 0)
        Thread.sleep(5)
        val store = store()
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan(store), BrinkDuplicateFollowStore.Timeline.Detached))
        // Stamped as edited now, the fold would beat another phone's newer likes, bookmarks and playlists in a conflict.
        assertEquals(before, BrinkStorage.syncEditTimes(context).toString())
    }

    @Test fun everyKindOfStateMovesToTheKeptCopyInOneStep() {
        seed()
        val downloads = BrinkDownloads(context)
        val file = downloaded(downloads, d(1))
        val store = store(downloads)
        val plan = plan(store)
        assertEquals(keep, plan.keep)
        assertEquals(mapOf(d(1) to k(1), d(2) to k(2), d(3) to k(3)), plan.moves)
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached))

        assertEquals(setOf(keep), BrinkStorage.stringSet(context, "brink-native", "followed"))
        assertEquals(setOf(k(1)), BrinkStorage.stringSet(context, "brink-native", "liked"))
        val progress = BrinkProgress(context).snapshot()
        assertEquals(42_000, progress.resumes.getValue(k(2)).positionMs)
        assertFalse(d(2) in progress.resumes)
        assertEquals(listOf(Bookmark(k(1), 5_000, "a note")), BrinkBookmarksStore(context).snapshot().map { it.copy(createdAt = 0) })
        assertEquals(setOf(k(3)), BrinkArchiveStore(context).snapshot())
        val playlist = JSONArray(BrinkStorage.preferences(context, "brink-native").getString("playlists", "[]")).getJSONObject(0).getJSONArray("episodes")
        assertEquals(listOf(k(3), k(1)), List(playlist.length(), playlist::getString))
        // Up Next keeps its order; the kept copy's own k2 was already queued, so the moved one folds into it.
        assertEquals(listOf(k(1), k(2)), BrinkPlaybackStore(context).snapshot().queue)
        // The offline file is renamed, not downloaded again, and now belongs to the kept episode.
        assertFalse(file.exists())
        assertNotNull(downloads.completedCopy(k(1)))
        assertNull(downloads.completedCopy(d(1)))

        // Idempotent: a second run finds nothing to merge, and replaying the same plan changes nothing.
        assertTrue(BrinkFeedIdentity.duplicateFollows(BrinkCatalogStore.headers(context).orEmpty(),
            BrinkStorage.stringSet(context, "brink-native", "followed")) { false }.isEmpty())
        val revision = BrinkStorage.googleSyncState(context).revision
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached))
        assertEquals(revision, BrinkStorage.googleSyncState(context).revision)
        assertEquals(setOf(k(1)), BrinkStorage.stringSet(context, "brink-native", "liked"))
        assertEquals(42_000, BrinkProgress(context).snapshot().resumes.getValue(k(2)).positionMs)
        assertEquals(listOf(Bookmark(k(1), 5_000, "a note")), BrinkBookmarksStore(context).snapshot().map { it.copy(createdAt = 0) })
        assertNotNull(downloads.completedCopy(k(1)))
    }

    @Test fun stateLeftOnACopyAnotherPhoneAlreadyDroppedJoinsTheKeeper() {
        seed()
        // The other phone's merge arrived by sync: the copy is unfollowed here, but this phone's like on it was merged in.
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf(keep)).commit())
        val store = store()
        val plan = (store.plan(BrinkFeedIdentity.DuplicateFollow(keep, listOf(drop))) as BrinkDuplicateFollowMerge.Decision.Merge).plan
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached))
        assertEquals(setOf(keep), BrinkStorage.stringSet(context, "brink-native", "followed"))
        assertEquals(setOf(k(1)), BrinkStorage.stringSet(context, "brink-native", "liked"))
        // The keeper unfollowed meanwhile: nothing moves onto a show nobody follows.
        seed()
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf(drop)).commit())
        assertEquals(BrinkDuplicateFollowStore.Outcome.Deferred("follows changed"),
            store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached))
    }

    @Test fun aCrashBeforeTheCommitLeavesTheOldLibraryAndTheFileInPlace() {
        seed()
        val downloads = BrinkDownloads(context)
        val file = downloaded(downloads, d(1))
        val store = store(downloads)
        val plan = plan(store)
        val failure = runCatching {
            BrinkStorage.transaction(context) {
                store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached)
                error("process died before the commit")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals(setOf(keep, drop), BrinkStorage.stringSet(context, "brink-native", "followed"))
        assertEquals(setOf(d(1)), BrinkStorage.stringSet(context, "brink-native", "liked"))
        assertEquals(listOf(d(1), k(2), d(2)), BrinkPlaybackStore(context).snapshot().queue)
        assertTrue(d(2) in BrinkProgress(context).snapshot().resumes)
        assertTrue(file.exists())
        assertNotNull(downloads.completedCopy(d(1)))
        // The retry then succeeds as if nothing had happened.
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan(store), BrinkDuplicateFollowStore.Timeline.Detached))
        assertEquals(setOf(k(1)), BrinkStorage.stringSet(context, "brink-native", "liked"))
    }

    @Test fun anUnmatchedStatefulEpisodeLeavesTheFeedFollowedTwice() {
        // The kept copy lacks g3, which the dropped copy's archived d3 needs.
        seed(keptGuids = listOf("g1", "g2"))
        val decision = store().plan(merge())
        assertEquals(BrinkDuplicateFollowMerge.Decision.LeaveAlone(d(3), BrinkDuplicateFollowMerge.Match.Missing), decision)
        assertEquals(setOf(keep, drop), BrinkStorage.stringSet(context, "brink-native", "followed"))
    }

    @Test fun stateAddedAfterPlanningOrAPlayingDroppedEpisodeDefersTheFeed() {
        seed()
        val store = store()
        val plan = plan(store)
        // The listener likes another dropped episode between planning and applying: d4 can't be placed, so wait.
        BrinkCatalogStore.save(context, BrinkCatalogStore.load(context).orEmpty().map { show ->
            if (show.id != drop) show else show.copy(episodes = show.episodes + episode(d(4), drop, http, 4))
        })
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf(d(1), d(4))).commit())
        assertTrue(store.apply(plan, BrinkDuplicateFollowStore.Timeline.Detached) is BrinkDuplicateFollowStore.Outcome.Deferred)
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf(d(1))).commit())
        // A dropped episode is the current one: the service owns it, so the feed waits.
        BrinkPlaybackStore(context).save(PlaybackSnapshot(d(2), listOf(k(3)), 10))
        assertEquals(BrinkDuplicateFollowStore.Outcome.Deferred("current episode"),
            store.apply(plan(store), BrinkDuplicateFollowStore.Timeline.Active))
        assertEquals(setOf(keep, drop), BrinkStorage.stringSet(context, "brink-native", "followed"))
    }

    @Test fun aLoadedSessionsQueueMovesThroughTheJournal() {
        seed()
        BrinkPlaybackStore(context).save(PlaybackSnapshot(k(3), listOf(d(1), d(2)), 10))
        val store = store()
        // Without the controller the service's queue can't be replaced, so a feed with queued episodes waits.
        assertEquals(BrinkDuplicateFollowStore.Outcome.Deferred("Up Next unavailable"),
            store.apply(plan(store), BrinkDuplicateFollowStore.Timeline.Unavailable))
        assertEquals(BrinkDuplicateFollowStore.Outcome.Merged, store.apply(plan(store), BrinkDuplicateFollowStore.Timeline.Active))
        assertEquals(mapOf(d(1) to k(1), d(2) to k(2)), store.queueMoves())
        // The saved queue is the service's until it saves its own; the detached path must not touch it.
        assertFalse(store.settleDetachedQueue())
        store.settleQueue()
        assertEquals(mapOf(d(1) to k(1), d(2) to k(2)), store.queueMoves())
        // The view model replaced the items and the service saved the new queue: the journal settles.
        BrinkPlaybackStore(context).save(PlaybackSnapshot(k(3), listOf(k(1), k(2)), 10))
        store.settleQueue()
        assertTrue(store.queueMoves().isEmpty())
    }
}
