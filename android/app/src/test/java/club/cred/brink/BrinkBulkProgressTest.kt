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
class BrinkBulkProgressTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    @Test fun markingABatchWritesOneRevisionAndPreservesUnselectedProgress() {
        val store = BrinkProgress(context)
        store.record("a", 1_000, 500); store.record("b", 2_000, 750)
        val before = store.snapshot(); val revision = store.revision()
        store.markManyCompleted(listOf("a", "a", "new"), true)
        val after = store.snapshot()
        assertEquals(revision + 1, store.revision())
        assertEquals(setOf("a", "new"), after.completed)
        assertEquals(before.totalMs, after.totalMs)
        assertEquals(before.resumes["b"], after.resumes["b"])
        assertEquals(before.history, after.history)
    }
    @Test fun markingUnplayedResetsSelectedPositionsWithoutInventingHistory() {
        val store = BrinkProgress(context)
        store.record("a", 1_000, 500); store.record("b", 2_000, 750)
        store.markManyCompleted(listOf("a", "never-listened"), true)
        val before = store.snapshot(); val revision = store.revision()
        store.markManyCompleted(listOf("a", "never-listened"), false)
        val after = store.snapshot()
        assertEquals(revision + 1, store.revision())
        assertTrue(after.completed.isEmpty())
        assertEquals(0L, after.resumes.getValue("a").positionMs)
        assertEquals(before.totalMs, after.totalMs)
        assertEquals(before.history.map { it.episodeId }, after.history.map { it.episodeId })
        assertFalse(after.resumes.containsKey("never-listened"))
        assertEquals(before.resumes["b"], after.resumes["b"])
    }
}
