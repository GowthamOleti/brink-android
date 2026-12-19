package club.cred.brink

import android.app.Application
import android.content.Context
import android.net.Uri
import club.cred.brink.thirdparty.*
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
class BrinkEpisodeToolsTest {
    private lateinit var app: Context
    @Before fun start() {
        app = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        app.deleteDatabase("brink-library.db")
    }
    @After fun stop() = BrinkStorage.closeForTests()

    private fun save(duration: Long = 0) {
        val episodes = (0..4).map {
            Episode("id$it", "show", "Title $it", "Show", "rich notes", "https://example.org/$it", duration, "", 0)
        }
        BrinkCatalogStore.save(app, listOf(Show("show", "Show", "", "", "", 0, episodes)))
    }

    @Test fun recoverOnlyUnknownDurationsForMatchingAudio() {
        assertNull(PocketCastsDuration.missing(1) { error("already known") })
        assertNull(PocketCastsDuration.missing(0) { 0 })
        save()
        BrinkCatalogStore.fillDuration(app, "id0", "https://example.org/changed", 20)
        assertEquals(0L, BrinkCatalogStore.preview(app, "id0")?.durationSeconds)
        BrinkCatalogStore.fillDuration(app, "id0", "https://example.org/0", 21)
        BrinkCatalogStore.fillDuration(app, "id0", "https://example.org/0", 34)
        assertEquals(21L, BrinkCatalogStore.preview(app, "id0")?.durationSeconds)
        assertEquals(21L, BrinkCatalogStore.episode(app, "id0")?.durationSeconds)
        assertEquals(0L, BrinkCatalogStore.preview(app, "id1")?.durationSeconds)
    }

    @Test fun recoveredDurationSurvivesRefreshUntilPublisherSuppliesOne() {
        save()
        BrinkCatalogStore.fillDuration(app, "id0", "https://example.org/0", 21)
        val episode = requireNotNull(BrinkCatalogStore.episode(app, "id0"))
        fun refresh(seconds: Long) = BrinkCatalogStore.upsertShow(app,
            Show("show", "Show", "", "", "", 0, listOf(episode.copy(durationSeconds = seconds))))
        refresh(0)
        assertEquals(21L, BrinkCatalogStore.preview(app, "id0")?.durationSeconds)
        refresh(42)
        assertEquals(42L, BrinkCatalogStore.preview(app, "id0")?.durationSeconds)
    }

    @Test fun cacheReaderFallsBackToDeviceAndSkipsDistantCues() {
        val bookmark = Bookmark("quoted", 50000, note = "private")
        val file = BrinkDeviceTranscriptStore.finished(app, bookmark.episodeId)
        try {
            BrinkTranscriptCache.write(file, listOf(TranscriptCue(0, 500, "old"),
                TranscriptCue(49000, 50100, "Here"), TranscriptCue(60000, 61000, "future")))
            assertEquals("Here", BrinkTranscriptCache.passage(app, bookmark))
            assertEquals("Here future", BrinkTranscriptCache.passage(app, bookmark, bookmark.clipSeconds))
        } finally { file.delete() }
    }

    @Test fun onlyWarnOnTransitionOncePerEpisode() {
        val cost = PocketCastsMeteredSwitch()
        assertFalse(cost.changed(true, "one", true))
        assertFalse(cost.changed(false, "one", true))
        assertFalse(cost.changed(true, "one", false))
        cost.changed(false, "one", true)
        assertTrue(cost.changed(true, "one", true))
        cost.changed(false, "one", true)
        assertFalse(cost.changed(true, "one", true))
        cost.changed(false, "two", true)
        assertTrue(cost.changed(true, "two", true))
    }

    @Test fun boundedShareTimesAndRangesRoundTrip() {
        fun parse(t: String) = BrinkShareLinks.parse(Uri.parse("brink://episode?feed=https://example.org/f&guid=g&t=$t"))
        val request = requireNotNull(parse("01:02:03.5,1h3m"))
        assertEquals(3723500L, request.startMs)
        assertEquals(3780000L, request.endMs)
        assertEquals(request, BrinkShareLinks.parse(BrinkShareLinks.uri(request)))
        assertEquals(250L, parse("0.25")?.startMs)
        assertEquals(BrinkLinkedPlayback("id", 0, 12500), BrinkLinkedPlayback.from("id", requireNotNull(parse("0,12.5"))))
        assertNull(BrinkLinkedPlayback.from("id", requireNotNull(parse("0"))))
        assertNull(parse("20,30&end=40"))
        assertNull(parse("20,10")?.endMs)
        listOf("1:99", "2m60s", "360000.001", "999999999999999999999999h", "1,2,3", "-1").forEach {
            assertNull(it, parse(it))
        }
    }

    @Test fun speakerCleanupKeepsTimestampsAndSearchTextAligned() {
        val cues = listOf(TranscriptCue(0, 1000, "Sam:  Hello"), TranscriptCue(1000, 2000, "Sam: there"),
            TranscriptCue(2000, 3000, "Lee: Hi"))
        val document = BrinkTranscriptPresentation.build(cues)
        assertEquals(listOf("Sam: Hello", "there", "Lee: Hi"), document.paragraphs.flatMap { it.phrases }.map { it.text })
        assertEquals(1, document.activeCueAt(1200))
        val match = BrinkTranscriptSearch.find(document, "there").matches.single()
        assertEquals(1, match.cueIndex)
        assertEquals(1000L, match.startMs)
        assertEquals(1, BrinkTranscriptSearch.find(document, "Sam:").matches.size)
        assertEquals("Sam: there", cues[1].text)
    }

    @Test fun boundedPassageAroundBookmark() {
        val cues = listOf(TranscriptCue(0, 2000, "Old"), TranscriptCue(29000, 30000, "First"),
            TranscriptCue(31000, 33000, "Second"), TranscriptCue(40000, 41000, "Late"))
        assertEquals("First Second", PocketCastsPassage.window(cues, 30000))
        assertEquals(4000, PocketCastsPassage.window(listOf(TranscriptCue(0, 500, "x".repeat(5000))), 300).length)
    }

    @Test fun coldAndLiveWidgetRowsAreBoundedAndExcludeCurrent() {
        save(80)
        BrinkStorage.write(app, "playback", PlaybackSnapshot("id0", listOf("id1", "id2", "id3", "id4")).json().toString())
        assertEquals(0, BrinkWidgetStateReader.rows(159))
        assertEquals(1, BrinkWidgetStateReader.rows(160))
        assertEquals(3, BrinkWidgetStateReader.rows(400))
        assertEquals(BrinkWidgetStateReader.LARGE_QUEUE_LIMIT, BrinkWidgetStateReader.rows(1200))
        assertEquals(listOf("id1", "id2", "id3", "id4"), BrinkWidgetStateReader.read(app, null, rowCount = 12).upcoming.map { it.id })
        val live = BrinkWidgetLiveState(episodeId = "id2", upcoming = listOf("id2", "id4"))
        assertEquals(listOf(BrinkWidgetEpisode("id4", "Title 4", 80000, artworkRes = BrinkArtworkFallback.forShow("show"))),
            BrinkWidgetStateReader.read(app, live, rowCount = 2).upcoming)
        assertTrue(BrinkWidgetStateReader.read(app, live).upcoming.isEmpty())
        assertNotEquals(BrinkWidgetIntents.target(app, 1, BrinkWidgetAction.Queue, "id1"),
            BrinkWidgetIntents.target(app, 1, BrinkWidgetAction.Queue, "id2"))
    }
}
