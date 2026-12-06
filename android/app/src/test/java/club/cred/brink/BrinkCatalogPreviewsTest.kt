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

    @Test fun searchReadsShowFingerprintsAndRankedMatchesBack() {
        val a = show("a", (1..5).map { episode("a$it", "a") })
        val b = show("b", (1..3).map { episode("b$it", "b") })
        BrinkCatalogStore.save(context, listOf(a, b, show("empty", emptyList())))
        val shows = BrinkCatalogStore.searchShows(context)
        // The same order browsePreviews streams, without shows that have no episodes.
        assertEquals(BrinkCatalogStore.browsePreviews(context).map { it.showId }.distinct().toList(), shows.map { it.id })
        val fingerprint = shows.associate { it.id to it.fingerprint }
        fun ref(show: String, position: Int, print: String = fingerprint.getValue(show)) = BrinkSearchPolicy.EpisodeRef(show, print, position)
        val matches = BrinkCatalogStore.searchPreviews(context, listOf(ref("b", 1), ref("a", 0), ref("a", 99), ref("a", 2, "stale"),
            BrinkSearchPolicy.EpisodeRef("gone", "x", 0), ref("a", 4)))
        assertEquals(listOf("b2", "a1", "a5"), matches.map { it.id })
        assertTrue(matches.none { it.detailsLoaded })
        // New episodes change only that show's fingerprint.
        BrinkCatalogStore.save(context, listOf(a, b.copy(episodes = b.episodes + episode("b4", "b"))))
        val after = BrinkCatalogStore.searchShows(context).associate { it.id to it.fingerprint }
        val before = shows.associate { it.id to it.fingerprint }
        assertEquals(before["a"], after["a"])
        assertNotEquals(before["b"], after["b"])
    }

    @Test fun overflowedIndexStreamsTheSavedLibrary() {
        val a = show("a", (1..5).map { episode("a$it", "a") })
        BrinkCatalogStore.save(context, listOf(a))
        val index = BrinkSearchPolicy.buildEpisodeIndex(1, 1, BrinkCatalogStore.searchShows(context),
            { id -> BrinkCatalogStore.browsePreviews(context, showId = id) }, maxChars = 10)
        try {
            assertTrue(index.overflow)
            val result = BrinkSearchPolicy.results("episode a3", "All", listOf(a), emptySet(), emptyList(),
                episodeSource = { BrinkCatalogStore.browsePreviews(context) }, episodeIndex = index,
                readEpisodes = { refs -> BrinkCatalogStore.searchPreviews(context, refs) })
            assertEquals("a3", result.episodes.firstOrNull()?.id)
            val full = BrinkSearchPolicy.buildEpisodeIndex(2, 1, BrinkCatalogStore.searchShows(context),
                { id -> BrinkCatalogStore.browsePreviews(context, showId = id) })
            val indexed = BrinkSearchPolicy.results("episode a3", "All", listOf(a), emptySet(), emptyList(),
                episodeSource = { error("unused") }, episodeIndex = full,
                readEpisodes = { refs -> BrinkCatalogStore.searchPreviews(context, refs) })
            assertEquals("a3", indexed.episodes.firstOrNull()?.id)
        } finally { BrinkSearchPolicy.clearIndex() }
    }
}
