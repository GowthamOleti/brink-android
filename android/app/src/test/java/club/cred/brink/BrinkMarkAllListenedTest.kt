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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkMarkAllListenedTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }

    @Test fun wholeCatalogueBeyondOneHundredWritesOnlyOnceAndPreservesListeningRecords() {
        val store = BrinkProgress(context)
        store.record("episode-0", 4_000, 1_000)
        store.record("unrelated-show", 9_000, 2_000)
        val previous = store.snapshot()
        val revision = store.revision()
        var visited = 0
        val ids = (0 until 1_001).asSequence().map { visited++; "episode-$it" }
        assertEquals(1_001, store.markAllCompleted(ids))
        val after = store.snapshot()
        assertEquals(1_001, visited)
        assertEquals(revision + 1, store.revision())
        assertEquals(1_001, after.completed.size)
        assertTrue("episode-1000" in after.completed)
        assertFalse("unrelated-show" in after.completed)
        assertEquals(previous.history, after.history)
        assertEquals(previous.resumes, after.resumes)
        assertEquals(previous.totalMs, after.totalMs)
    }
    @Test fun duplicatesEmptyIdsAndAnAlreadyListenedCatalogueDoNotWriteAgain() {
        val store = BrinkProgress(context)
        val revision = store.revision()
        assertEquals(2, store.markAllCompleted(sequenceOf("first", "", "first", "second", " ")))
        assertEquals(revision + 1, store.revision())
        assertEquals(0, store.markAllCompleted(sequenceOf("second", "first", "first")))
        assertEquals(0, store.markAllCompleted(emptySequence()))
        assertEquals(revision + 1, store.revision())
    }
    @Test fun interruptedCatalogueIterationDoesNotPartiallySaveCompletion() {
        val store = BrinkProgress(context)
        store.record("saved", 5_000, 1_000)
        val previous = store.snapshot()
        val revision = store.revision()
        val broken = sequence<String> { yield("new"); error("Catalogue became unavailable") }
        assertThrows(IllegalStateException::class.java) { store.markAllCompleted(broken) }
        assertEquals(previous, store.snapshot())
        assertEquals(revision, store.revision())
    }
}
