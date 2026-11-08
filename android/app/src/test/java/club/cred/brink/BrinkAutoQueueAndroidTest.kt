package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAutoQueueAndroidTest {
    private lateinit var context: Context
    private val executor = Executors.newSingleThreadExecutor()
    private fun <T> io(action: () -> T): T = executor.submit(Callable(action)).get(10, TimeUnit.SECONDS)
    private fun episode(id: String, published: Long) = Episode(id, "show", "Episode $id", "Show", "", "https://example.com/$id.mp3", 60, "", 0, publishedAt = published)
    private fun refresh(episodes: List<Episode>): BrinkAutoQueueStore.AdmissionResult? {
        val state = BrinkAutoQueueStore.state(context)
        return BrinkAutoQueueStore.baselineAndEnqueue(context, "show", episodes,
            BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), episodes.mapTo(HashSet()) { it.id }),
            BrinkStorage.restoreEpoch(), state.generation, state.rulesRevision, 1000)
    }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads", BrinkAutoQueueStore.EVENTS_FAMILY, BrinkAutoQueueStore.RULES_FAMILY).forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
        io {
            val episodes = listOf(episode("old", 100), episode("new", 200))
            BrinkRepository(context).saveShows(listOf(Show("show", "Show", "Publisher", "", "", 0, episodes)))
            check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show")).commit())
            BrinkPlaybackStore(context).save(PlaybackSnapshot())
            BrinkAutoQueueStore.setMode(context, "show", BrinkAutoQueueMode.Next, BrinkStorage.restoreEpoch())
            refresh(listOf(episodes.first()))
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
    @After fun cleanup() {
        executor.shutdown(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun mailboxGenerationAndPortableRulesSurviveProcessReloadAndColdQueueStaysDetached() {
        io { assertEquals(1, refresh(listOf(episode("new", 200)))!!.acceptedTokens.size) }
        val before = io { BrinkAutoQueueStore.readBatch(context) }
        BrinkStorage.closeForTests()
        assertEquals(before, io { BrinkAutoQueueStore.readBatch(context) })
        val drained = io { BrinkAutoQueueStore.drainCold(context, BrinkStorage.restoreEpoch())!! }
        assertNull(drained.snapshot.currentId); assertEquals(0L, drained.snapshot.positionMs)
        assertEquals(listOf("new"), drained.snapshot.queue)
        assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
        assertEquals(BrinkAutoQueueMode.Next, io { BrinkAutoQueueStore.mode(context, "show") })
    }
    @Test fun listenerPublishesOnlyCommittedMailboxRevision() {
        val events = io { BrinkAutoQueueStore.events(context) }
        val revisions = mutableListOf<Long>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key -> if (key == "revision") revisions += prefs.getLong("revision", -1) }
        events.registerOnSharedPreferenceChangeListener(listener)
        try {
            io { runCatching { BrinkStorage.transaction(context) {
                refresh(listOf(episode("new", 200))); error("Outer catalogue transaction rolled back")
            } } }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(revisions.isEmpty()); assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
            io { refresh(listOf(episode("new", 200))) }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(io { BrinkAutoQueueStore.state(context).revision }), revisions)
        } finally { events.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    @Test fun replacementClearsDeviceStateAndRejectsOldGenerationWhileRetainingOptInRules() {
        io { refresh(listOf(episode("new", 200))) }
        val before = io { BrinkAutoQueueStore.state(context) }
        val epoch = BrinkStorage.restoreEpoch()
        io { BrinkStorage.restore(context) { BrinkAutoQueueStore.clearForReplacement(context) } }
        assertNotEquals(before.generation, io { BrinkAutoQueueStore.state(context).generation })
        assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
        assertEquals(BrinkAutoQueueMode.Next, io { BrinkAutoQueueStore.mode(context, "show") })
        assertFalse(io { BrinkAutoQueueStore.commitSnapshotAndAck(context, PlaybackSnapshot(null, listOf("wrong")), before.generation, emptyList(), epoch) })
        assertTrue(io { refresh(listOf(episode("new", 200)))!!.baselined })
        assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
    }
    @Test fun directMainThreadStorageAccessIsRejected() {
        assertThrows(IllegalStateException::class.java) { BrinkAutoQueueStore.readBatch(context) }
        assertThrows(IllegalStateException::class.java) { BrinkAutoQueueStore.state(context) }
    }
}
