package club.cred.brink

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real SQLite and an ordered worker, without a player, service, application or UI lifecycle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackPersistenceTest {
    private lateinit var context: Context
    private val writers = mutableListOf<java.util.concurrent.ExecutorService>()

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        File(context.filesDir, "catalog-v2.json").delete()
        val episodes = listOf("A", "B", "C").map { id ->
            Episode(id, "show", "Episode $id", "Show", "", "https://example.com/$id.mp3", 60, "Today", R.drawable.vergecast)
        }
        BrinkRepository(context).saveShows(listOf(Show("show", "Show", "Publisher", "Technology", "", R.drawable.vergecast,
            episodes, "https://example.com/feed.xml")))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("A", listOf("B", "C"), 20_000))
    }

    @After fun tearDown() {
        writers.forEach { it.shutdown(); assertTrue(it.awaitTermination(5, TimeUnit.SECONDS)) }
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    private fun writer(): Pair<BrinkPlaybackPersistence, java.util.concurrent.ExecutorService> {
        val executor = Executors.newSingleThreadExecutor().also(writers::add)
        return BrinkPlaybackPersistence(context, executor) to executor
    }

    @Test fun checkpointsAndAutomaticAdvancesCommitInSubmissionOrder() {
        val (writer, _) = writer()
        val library = BrinkStorage.restoreEpoch()
        BrinkProgress(context).record("B", 7_000, 100)
        val first = writer.checkpoint(library, PlaybackProgressUpdate("A", 30_000, 1_000), PlaybackSnapshot("A", listOf("B", "C"), 30_000))
        val resume = writer.committedPosition("B")
        val advance = writer.advance(library, "A", 60_000, 500, PlaybackSnapshot("B", listOf("C"), resume))
        val last = writer.checkpoint(library, PlaybackProgressUpdate("B", 8_000, 1_000), PlaybackSnapshot("B", listOf("C"), 8_000))
        assertTrue(first.get(5, TimeUnit.SECONDS))
        assertEquals(7_000L, resume)
        assertTrue(advance.get(5, TimeUnit.SECONDS))
        assertTrue(last.get(5, TimeUnit.SECONDS))
        assertEquals(PlaybackSnapshot("B", listOf("C"), 8_000), BrinkPlaybackStore(context).snapshot())
        val progress = BrinkProgress(context).snapshot()
        assertTrue("A" in progress.completed)
        assertEquals(60_000L, progress.resumes.getValue("A").positionMs)
        assertEquals(8_000L, progress.resumes.getValue("B").positionMs)
    }

    @Test @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun automaticResumeReadsCommittedProgressWhileTheCatalogWriterIsHeld() {
        val (writer, executor) = writer()
        val progress = BrinkProgress(context)
        progress.record("B", 7_000, 100)
        progress.record("C", 5_000, 100, completed = true)
        val header = BrinkRepository(context).cachedHeaders().single()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val catalog = executor.submit {
            BrinkStorage.transaction(context) {
                BrinkCatalogStore.upsertShow(context, header.copy(title = "Updated while playing"))
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        val reader = Executors.newSingleThreadExecutor().also(writers::add)
        val advance = try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val positions = reader.submit<List<Long>> { listOf("B", "C", "unplayed").map(writer::committedPosition) }
            assertEquals(listOf(7_000L, 0L, 0L), positions.get(3, TimeUnit.SECONDS))
            val next = PlaybackSnapshot("B", listOf("C"), 7_000)
            writer.advance(BrinkStorage.restoreEpoch(), "A", 60_000, 500, next).also { assertFalse(it.isDone) }
        } finally { release.countDown() }
        catalog.get(5, TimeUnit.SECONDS)
        assertTrue(advance.get(5, TimeUnit.SECONDS))
        assertEquals(PlaybackSnapshot("B", listOf("C"), 7_000), BrinkPlaybackStore(context).snapshot())
        assertTrue("A" in progress.snapshot().completed)
    }

    @Test fun playheadCheckpointKeepsTheQueueRecordAndSurvivesReopenAndRecovery() {
        val (writer, _) = writer()
        val original = BrinkStorage.read(context, "playback")
        val revision = BrinkStorage.playbackRevision().playback
        val epoch = BrinkStorage.restoreEpoch()
        val progress = PlaybackProgressUpdate("A", 32_000, 2_000)
        assertTrue(writer.checkpoint(epoch, progress, null, position = PlaybackPositionUpdate("A", 32_000))
            .get(5, TimeUnit.SECONDS))
        assertEquals(original, BrinkStorage.read(context, "playback"))
        assertEquals(revision, BrinkStorage.playbackRevision().playback)
        BrinkStorage.closeForTests()
        assertEquals(PlaybackSnapshot("A", listOf("B", "C"), 32_000), BrinkPlaybackStore(context).snapshot())
        BrinkStorage.saveRecoveryPoint(context)
        BrinkPlaybackStore(context).save(PlaybackSnapshot("A", listOf("C"), 12_000))
        assertEquals(12_000, BrinkPlaybackStore(context).snapshot().positionMs)
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals(PlaybackSnapshot("A", listOf("B", "C"), 32_000), BrinkPlaybackStore(context).snapshot())

        // Older builds write a position inline without carrying the position generation.
        val legacy = PlaybackSnapshot("A", listOf("B"), 3_000)
        BrinkStorage.write(context, "playback", legacy.json().toString())
        assertEquals(legacy, BrinkPlaybackStore(context).snapshot())
    }

    @Test fun aDelayedCheckpointCannotOverwriteAReplacementLibrary() {
        val (writer, executor) = writer()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        executor.execute { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val oldLibrary = BrinkStorage.restoreEpoch()
        val pending = writer.checkpoint(oldLibrary, PlaybackProgressUpdate("A", 50_000, 1_000), PlaybackSnapshot("A", listOf("B"), 50_000))
        try {
            BrinkStorage.restore(context) {
                BrinkRepository(context).saveShows(emptyList())
                BrinkPlaybackStore(context).save(PlaybackSnapshot())
                BrinkProgress(context).restore(BrinkProgressPolicy.encode(ListeningSnapshot(emptyList(), emptySet(), 0)))
            }
        } finally { release.countDown() }
        assertFalse(pending.get(5, TimeUnit.SECONDS))
        assertEquals(PlaybackSnapshot(), BrinkPlaybackStore(context).snapshot())
        assertTrue(BrinkProgress(context).snapshot().resumes.isEmpty())
    }

    @Test fun newWritesAfterARolledBackReplacementUseTheRetainedLibrary() {
        val (writer, _) = writer()
        val library = BrinkStorage.restoreEpoch()
        assertTrue(runCatching {
            BrinkStorage.restore(context) { BrinkRepository(context).saveShows(emptyList()); error("Interrupted") }
        }.isFailure)
        assertTrue(BrinkStorage.restoreEpoch() > library)
        assertTrue(writer.checkpoint(BrinkStorage.restoreEpoch(), null, PlaybackSnapshot("B", listOf("C"), 1_000)).get(5, TimeUnit.SECONDS))
        assertEquals("B", BrinkPlaybackStore(context).snapshot().currentId)
    }

    @Test fun routineCatalogRefreshDoesNotDiscardQueuedUserOrPlaybackWrites() {
        val (writer, executor) = writer()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        executor.execute { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val epoch = BrinkStorage.restoreEpoch()
        val pending = writer.checkpoint(epoch, null, PlaybackSnapshot("B", listOf("C"), 7_000))
        try {
            val repository = BrinkRepository(context)
            repository.saveShows(repository.cachedShows().map { it.copy(title = "Refreshed show") })
        } finally { release.countDown() }
        assertEquals(epoch, BrinkStorage.restoreEpoch())
        assertTrue(pending.get(5, TimeUnit.SECONDS))
        assertEquals("B", BrinkPlaybackStore(context).snapshot().currentId)
    }

    @Test fun aStartupPlanIsInvalidatedByACommittedLibraryOrPlaybackReplacement() {
        val (writer, _) = writer()
        val plan = requireNotNull(writer.restorePlan().get(5, TimeUnit.SECONDS))
        assertEquals(BrinkStorage.playbackRevision(), plan.revision)
        BrinkPlaybackStore(context).save(PlaybackSnapshot())
        assertNotEquals(BrinkStorage.playbackRevision(), plan.revision)
        BrinkStorage.restore(context) { BrinkRepository(context).saveShows(emptyList()) }
        assertNotEquals(BrinkStorage.playbackRevision().library, plan.revision.library)
    }

    @Test fun periodicCheckpointUpdatesResumeWithoutBumpingGoogleSyncRevision() {
        val (writer, _) = writer()
        val library = BrinkStorage.restoreEpoch()
        // Seed history head so the periodic checkpoint doesn't publish a new history item.
        assertTrue(writer.checkpoint(library, PlaybackProgressUpdate("A", 21_000, 1_000), null,
            position = PlaybackPositionUpdate("A", 21_000), publishProgress = true).get(5, TimeUnit.SECONDS))
        val revisionAfterSeed = BrinkStorage.googleSyncState(context).revision
        assertTrue(writer.checkpoint(library, PlaybackProgressUpdate("A", 25_000, 4_000), null,
            position = PlaybackPositionUpdate("A", 25_000), publishProgress = false).get(5, TimeUnit.SECONDS))
        assertEquals(revisionAfterSeed, BrinkStorage.googleSyncState(context).revision)
        assertEquals(25_000L, BrinkProgress(context).position("A"))
        assertTrue(writer.checkpoint(library, PlaybackProgressUpdate("A", 29_000, 4_000), null,
            position = PlaybackPositionUpdate("A", 29_000), publishProgress = true).get(5, TimeUnit.SECONDS))
        assertEquals(revisionAfterSeed + 1, BrinkStorage.googleSyncState(context).revision)
    }

    @Test fun shutdownDrainsTheFinalCheckpointInsteadOfCancellingIt() {
        val (writer, executor) = writer()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        executor.execute { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val final = writer.checkpoint(BrinkStorage.restoreEpoch(), null, PlaybackSnapshot("C", emptyList(), 12_345))
        writer.closeAfterDrain()
        release.countDown()
        assertTrue(final.get(5, TimeUnit.SECONDS))
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(PlaybackSnapshot("C", emptyList(), 12_345), BrinkPlaybackStore(context).snapshot())
    }
}
