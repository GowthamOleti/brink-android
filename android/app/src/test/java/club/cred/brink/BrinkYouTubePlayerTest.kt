package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkYouTubePlayerTest {

    private fun samplePlayback(startMs: Long = 12_000L, speed: Float = 1.25f): BrinkYouTubePlayback {
        val episode = Episode(
            id = "yt-ep-1",
            showId = "yt-show-1",
            title = "Sample Video Episode",
            showTitle = "Sample Show",
            description = "Description",
            audio = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            durationSeconds = 600L,
            date = "2026-12-25",
            artwork = 0,
        )
        return BrinkYouTubePlayback(episode, "dQw4w9WgXcQ", startMs, speed)
    }

    private data class ReloadCall(val gen: Long, val startMs: Long, val speed: Float, val autoplay: Boolean)

    @Test
    fun silentLoadTimeoutRetriesOnceThenFails() {
        val session = BrinkYouTubeSession(samplePlayback(startMs = 30_000L, speed = 1.5f))
        val reloads = mutableListOf<ReloadCall>()
        session.onReload = { gen, startMs, speed, autoplay -> reloads += ReloadCall(gen, startMs, speed, autoplay) }

        assertTrue(session.onLoadTimeout(generation = 1L, visible = true))
        assertEquals(2L, session.pageGeneration)
        assertTrue(session.automaticRetryUsed)
        assertFalse(session.failed)
        assertTrue(session.buffering)
        assertEquals(listOf(ReloadCall(2L, 30_000L, 1.5f, true)), reloads)

        // Second timeout on generation 2 fails instead of retrying forever.
        assertFalse(session.onLoadTimeout(generation = 2L, visible = true))
        assertTrue(session.failed)
        assertFalse(session.buffering)
        assertFalse(session.playing)
        assertEquals(1, reloads.size)
    }

    @Test
    fun staleGenerationCallbacksAreIgnored() {
        val session = BrinkYouTubeSession(samplePlayback(startMs = 10_000L))
        session.onReload = { _, _, _, _ -> }
        assertTrue(session.onLoadTimeout(generation = 1L, visible = true))
        assertEquals(2L, session.pageGeneration)

        session.noteStartupProgress(generation = 1L)
        assertFalse(session.startupProgressSeen)

        session.noteReady(generation = 1L)
        assertFalse(session.ready)

        session.report(timeSeconds = 99.0, durationSeconds = 500.0, state = YOUTUBE_STATE_PLAYING, generation = 1L)
        assertEquals(10_000L, session.position.longValue)
        assertFalse(session.playing)
        assertFalse(session.hasPlayedOnPage)

        session.reportError(generation = 1L)
        assertFalse(session.failed)

        assertFalse(session.onLoadTimeout(generation = 1L, visible = true))
    }

    @Test
    fun firstBufferTimeoutSharesAutomaticRetryBudget() {
        val session = BrinkYouTubeSession(samplePlayback(startMs = 5_000L))
        val reloads = mutableListOf<ReloadCall>()
        session.onReload = { gen, startMs, speed, autoplay -> reloads += ReloadCall(gen, startMs, speed, autoplay) }

        session.noteReady(generation = 1L)
        assertTrue(session.ready)
        assertTrue(session.buffering)

        // First buffer stalls -> triggers single automatic retry.
        assertTrue(session.onFirstBufferTimeout(generation = 1L, visible = true))
        assertEquals(2L, session.pageGeneration)
        assertTrue(session.automaticRetryUsed)
        assertEquals(1, reloads.size)

        // Generation 2 also becomes ready and stalls -> fails because retry budget is spent.
        session.noteReady(generation = 2L)
        assertFalse(session.onFirstBufferTimeout(generation = 2L, visible = true))
        assertTrue(session.failed)
        assertFalse(session.buffering)
        assertEquals(1, reloads.size)
    }

    @Test
    fun firstBufferTimeoutSkippedWhenProgressAdvancesOrAfterPlaying() {
        val session = BrinkYouTubeSession(samplePlayback(startMs = 5_000L))
        val reloads = mutableListOf<ReloadCall>()
        session.onReload = { gen, startMs, speed, autoplay -> reloads += ReloadCall(gen, startMs, speed, autoplay) }

        session.noteReady(generation = 1L)
        session.report(timeSeconds = 6.0, durationSeconds = 600.0, state = YOUTUBE_STATE_BUFFERING, generation = 1L)
        assertFalse(session.onFirstBufferTimeout(generation = 1L, visible = true))
        assertTrue(reloads.isEmpty())

        // Once playback starts, rebuffering must not trigger a startup retry.
        session.report(timeSeconds = 7.0, durationSeconds = 600.0, state = YOUTUBE_STATE_PLAYING, generation = 1L)
        assertTrue(session.hasPlayedOnPage)
        assertTrue(session.playing)
        session.report(timeSeconds = 8.0, durationSeconds = 600.0, state = YOUTUBE_STATE_BUFFERING, generation = 1L)
        assertFalse(session.onFirstBufferTimeout(generation = 1L, visible = true))
        assertTrue(reloads.isEmpty())
    }

    @Test
    fun pauseBeforeReadySuppressesRetryAndPausesOnReady() {
        val session = BrinkYouTubeSession(samplePlayback())
        val commands = mutableListOf<String>()
        session.script = { commands += it }
        val reloads = mutableListOf<ReloadCall>()
        session.onReload = { gen, startMs, speed, autoplay -> reloads += ReloadCall(gen, startMs, speed, autoplay) }

        session.pause()
        assertFalse(session.wantsPlayback)
        assertFalse(session.onLoadTimeout(generation = 1L, visible = true))
        assertTrue(reloads.isEmpty())

        commands.clear()
        session.noteReady(generation = 1L)
        assertTrue(session.ready)
        assertTrue(commands.any { it.contains("brinkPause") })
    }

    @Test
    fun manualRetryResetsBudgetAndReloadsFromCurrentPosition() {
        val session = BrinkYouTubeSession(samplePlayback(startMs = 15_000L))
        val reloads = mutableListOf<ReloadCall>()
        session.onReload = { gen, startMs, speed, autoplay -> reloads += ReloadCall(gen, startMs, speed, autoplay) }

        assertTrue(session.onLoadTimeout(generation = 1L, visible = true))
        assertFalse(session.onLoadTimeout(generation = 2L, visible = true))
        assertTrue(session.failed)

        session.seek(45_000L)
        session.retry()

        assertFalse(session.failed)
        assertFalse(session.automaticRetryUsed)
        assertTrue(session.buffering)
        assertTrue(session.wantsPlayback)
        assertEquals(3L, session.pageGeneration)
        assertEquals(ReloadCall(3L, 45_000L, 1.25f, true), reloads.last())
    }

    @Test
    fun embedHtmlIncludesGenerationStartupProgressReadyAndAutoplayFlag() {
        val html = youTubeEmbedHtml(samplePlayback(), generation = 7L, startMs = 20_000L, speed = 1.5f, autoplay = false)
        assertTrue(html.contains("var brinkGeneration = 7;"))
        assertTrue(html.contains("brinkNoteStartupProgress"))
        assertTrue(html.contains("brinkPost({ ready: true });"))
        assertTrue(html.contains("if (false) event.target.playVideo();"))
        assertTrue(html.contains("onload=\"brinkNoteStartupProgress()\""))
    }
}
