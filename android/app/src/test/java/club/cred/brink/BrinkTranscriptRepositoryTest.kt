package club.cred.brink

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkTranscriptRepositoryTest {
    private val episode = Episode("episode", "show", "Episode", "Show", "", "https://example.com/episode.mp3", 60, "", 0)
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun resetLibrary() {
        BrinkStorage.closeForTests()
        app.deleteDatabase("brink-library.db")
    }

    @After fun closeLibrary() = BrinkStorage.closeForTests()

    @Test fun episodeWithoutPublisherLinkReturnsEmptyInsteadOfAFetchError() = runBlocking {
        val preview = episode.copy(transcriptUrls = listOf(" ", ""))
        assertTrue(BrinkRepository(app).transcript(preview).isEmpty())
    }

    @Test fun cachedTranscriptOpensWithoutAPublisherLinkInTheEpisodePreview() = runBlocking {
        val identity = BrinkFeedParser.stableId(episode.id)
        val cache = File(app.cacheDir, "transcript-v2-$identity.json")
        val cues = listOf(TranscriptCue(1_000, 2_000, "Previously downloaded text"))
        try {
            BrinkTranscriptCache.write(cache, cues)
            assertEquals(cues, BrinkRepository(app).transcript(episode))
        } finally {
            cache.delete()
        }
    }

    @Test fun anUntimedSavedCopyStaysReadableWhenTheTimedLinkCannotLoad() = runBlocking {
        val identity = BrinkFeedParser.stableId(episode.id)
        val cache = File(app.cacheDir, "transcript-v2-$identity.json")
        val html = listOf(TranscriptCue(0, 0, "Kevin 0:00 Hey Jordan."))
        try {
            BrinkTranscriptCache.write(cache, html)
            // Only an HTML link: the saved copy is the best there is, opened without a request.
            assertEquals(html, BrinkRepository(app).transcript(episode.copy(transcriptUrls = listOf("file:///page"))))
            // A timed link is tried first; when it fails (offline, gone) the saved copy still opens.
            assertEquals(html, BrinkRepository(app).transcript(episode.copy(transcriptUrls = listOf("file:///page", "file:///invalid-transcript.vtt"))))
            assertTrue(cache.exists())
        } finally {
            cache.delete()
        }
    }

    @Test fun stalePlaybackPreviewUsesTheSavedTranscriptLinkAndReportsFetchFailure() = runBlocking {
        val saved = episode.copy(transcriptUrls = listOf("file:///invalid-transcript.vtt"))
        BrinkCatalogStore.save(app, listOf(Show("show", "Show", "", "", "", 0, listOf(saved))))

        val failure = runCatching { BrinkRepository(app).transcript(episode) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("Publisher transcript could not load. Try again later.", failure?.message)
    }
}
