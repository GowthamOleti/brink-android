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
import java.io.File

/** Batched previews resolve exactly what one-by-one previews resolve, reading each show once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCatalogPreviewsTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        File(context.filesDir, "catalog-v2.json").delete()
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    private fun episode(id: String, show: String) = Episode(id, show, "Episode $id", "Show $show", "about $id",
        "https://example.com/$id.mp3", 60, "Today", R.drawable.vergecast)
    private fun show(id: String, episodes: List<Episode>) =
        Show(id, "Show $id", "Publisher", "Technology", "About", R.drawable.vergecast, episodes, "https://example.com/$id")

    @Test fun batchedPreviewsMatchSinglePreviewsInOrderIncludingMissingIds() {
        val a = show("a", (1..5).map { episode("a$it", "a") })
        val b = show("b", (1..3).map { episode("b$it", "b") })
        BrinkCatalogStore.save(context, listOf(a, b))
        val queue = listOf("b2", "a1", "missing", "a5", "b2", "b3")
        val batched = BrinkCatalogStore.previews(context, queue)
        assertEquals(queue.map { BrinkCatalogStore.preview(context, it) }, batched)
        assertEquals(listOf("b2", "a1", null, "a5", "b2", "b3"), batched.map { it?.id })
    }

    @Test fun emptyQueueResolvesToNothing() {
        BrinkCatalogStore.save(context, listOf(show("a", listOf(episode("a1", "a")))))
        assertTrue(BrinkCatalogStore.previews(context, emptyList()).isEmpty())
    }
}
