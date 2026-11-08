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
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkEpisodeDestinationLookupTest {
    private lateinit var context: Context
    private fun episode(id: String) = Episode(id, "show", "Episode", "Show", "Summary", "https://example.com/e.mp3", 60, "", 0,
        notesHtml = if (id == "e-149") "Rich body ".repeat(10_000) else "")
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        BrinkStorage.restoring = false
    }
    @After fun cleanup() { BrinkStorage.restoring = false; BrinkStorage.closeForTests() }

    @Test fun openingOlderSavedEpisodeUsesOneLightweightPreviewAndDoesNotChangePlayback() {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", 0, (1..150).map { episode("e-$it") })))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("e-1", listOf("e-2"), 12345))
        val before = BrinkPlaybackStore(context).snapshot()
        val reads = mutableListOf<String>()
        val result = requireNotNull(BrinkEpisodeDestinationLookup.load("e-149", {}, {
            reads += it; BrinkCatalogStore.preview(context, it)
        }))
        assertEquals(listOf("e-149"), reads)
        assertEquals("e-149", result.id)
        assertFalse(result.detailsLoaded); assertEquals("", result.notesHtml)
        assertEquals(before, BrinkPlaybackStore(context).snapshot())
    }
    @Test fun missingEpisodeStaysMissingAndNeverUsesTheCurrentEpisode() {
        BrinkPlaybackStore(context).save(PlaybackSnapshot("current", emptyList(), 10))
        assertNull(BrinkEpisodeDestinationLookup.load("missing", {}, { null }))
        assertEquals("current", BrinkPlaybackStore(context).snapshot().currentId)
    }
    @Test fun restoreOrNewerRequestRevokesAResultThatFinishedAfterItsOwnerChanged() {
        var current = true
        assertThrows(IllegalStateException::class.java) {
            BrinkEpisodeDestinationLookup.load("captured", { check(current) }, { current = false; episode(it) })
        }
        var reads = 0
        assertThrows(CancellationException::class.java) {
            BrinkEpisodeDestinationLookup.load("cancelled", { throw CancellationException() }, { reads++; episode(it) })
        }
        assertEquals(0, reads)
    }
    @Test fun mismatchedLookupCannotDisplayAnotherEpisodesArtworkOrControls() {
        assertThrows(IllegalArgumentException::class.java) { BrinkEpisodeDestinationLookup.load("requested", {}, { episode("other") }) }
    }
}
