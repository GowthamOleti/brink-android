package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class BrinkBookmarkFeaturesTest {
    private fun episode(id: String) = Episode(id, "show", "Episode $id", "Show", "", "https://example.com/$id.mp3", 3600, "", 0,
        feedUrl = "https://example.com/feed", detailsLoaded = false)

    @Test fun bookmarkRowsWithoutTitleOrCreationTimeStillDecode() {
        val old = Bookmark.fromJson(JSONObject().put("episode", "e").put("position", 5_000L).put("note", "n"))
        assertEquals(Bookmark("e", 5_000L, "n"), old)
        val titled = Bookmark("e", 5_000L, "n", "x", title = "A title", createdAt = 42)
        assertEquals(titled, Bookmark.fromJson(titled.toJson()))
        assertFalse(old.toJson().has("title"))
        assertFalse(old.toJson().has("createdAt"))
        val long = Bookmark.fromJson(JSONObject().put("episode", "e").put("position", 1L).put("title", "a".repeat(500)))
        assertEquals(Bookmark.TITLE_MAX, long.title.length)
    }

    @Test fun titlerDropsFillersAndSpeakerLabels() {
        assertEquals("The real reason inflation matters is wages",
            BrinkSmartBookmarkTitler.title("Um, so the real reason inflation matters is wages. Next point"))
        assertEquals("We should talk about sleep debt", BrinkSmartBookmarkTitler.title("HOST: We should talk about sleep debt."))
        assertEquals("This one is real", BrinkSmartBookmarkTitler.title("Okay yeah. [laughs] This one is real."))
        assertNull(BrinkSmartBookmarkTitler.title("Yeah. Right. Okay."))
    }

    @Test fun titlerKeepsNineWordsAtMost() {
        val title = BrinkSmartBookmarkTitler.title("one two three four five six seven eight nine ten eleven twelve")!!
        assertEquals("One two three four five six seven eight nine…", title)
        assertTrue(title.length <= BrinkSmartBookmarkTitler.MAX_TITLE_CHARACTERS + 1)
    }

    @Test fun titlerReadsOnlyTheMomentsWindow() {
        val cues = listOf(
            TranscriptCue(0, 4_000, "Earlier talk that should never be counted here."),
            TranscriptCue(20_000, 25_000, "The best habit is writing every morning."),
            TranscriptCue(26_000, 30_000, "That is the whole trick."),
        )
        assertEquals("The best habit is writing every morning", BrinkSmartBookmarkTitler.suggestion(cues, 22_000))
        // As on iPhone, a line that starts beyond the look-ahead is not the moment's.
        assertNull(BrinkSmartBookmarkTitler.suggestion(listOf(TranscriptCue(100_000, 104_000, "A line long after the moment.")), 1_000))
        assertNull(BrinkSmartBookmarkTitler.suggestion(emptyList(), 1_000))
    }

    @Test fun exportWritesSchemaTwoJsonNewestFirst() {
        val records = listOf(
            BrinkBookmarkExport.record(Bookmark("a", 1_500, "note a", createdAt = 1_000), episode("a"), null),
            BrinkBookmarkExport.record(Bookmark("b", 2_000, "", "quoted", title = "Titled", createdAt = 2_000), episode("b"), "Ideas"),
        )
        val json = JSONObject(BrinkBookmarkExport.encode(records, BrinkBookmarkExport.Format.Json, now = 3_000))
        assertEquals(2, json.getInt("schemaVersion"))
        val rows = json.getJSONArray("bookmarks")
        assertEquals("b@2000", rows.getJSONObject(0).getString("bookmarkID"))
        assertEquals("Titled", rows.getJSONObject(0).getString("bookmarkTitle"))
        assertEquals("quoted", rows.getJSONObject(0).getString("capturedText"))
        assertEquals("Ideas", rows.getJSONObject(0).getString("folder"))
        assertEquals(1.5, rows.getJSONObject(1).getDouble("timestampSeconds"), 0.0)
        assertFalse(rows.getJSONObject(1).has("bookmarkTitle"))
    }

    @Test fun markdownEscapesUserTextAndMarksUnknownSaveTimes() {
        val record = BrinkBookmarkExport.record(Bookmark("a", 61_000, "*bold* <b>"), episode("a"), null)
        val text = BrinkBookmarkExport.encode(listOf(record), BrinkBookmarkExport.Format.Markdown, now = 0)
        assertTrue(text.contains("\\*bold\\* &lt;b&gt;"))
        assertTrue(text.contains("- Saved: unrecorded"))
        assertTrue(text.contains("- Position: 0:01:01"))
        assertThrows(IllegalArgumentException::class.java) { BrinkBookmarkExport.encode(emptyList(), BrinkBookmarkExport.Format.Json) }
    }

    @Test fun weeklyReviewPrefersRevisitsThenLeastRecentlyReviewed() {
        val day = 86_400_000L
        val now = 30 * day
        val bookmarks = (1..10).map { Bookmark("e$it", 0, createdAt = it * 1_000L) }
        val records = mapOf(
            "e1@0" to BrinkReviewRecord(now - day, revisit = true, applicationNote = ""),
            "e2@0" to BrinkReviewRecord(now - day, revisit = false, applicationNote = ""),
            "e3@0" to BrinkReviewRecord(now - 20 * day, revisit = false, applicationNote = ""),
        )
        val weekly = BrinkWeeklyReviewPolicy.weekly(bookmarks, records, now, ZoneOffset.UTC)
        assertEquals(BrinkWeeklyReviewPolicy.LIMIT, weekly.size)
        assertEquals("e1", weekly[0].episodeId)
        assertFalse(weekly.any { it.episodeId == "e2" })
        // Never reviewed (no record) sorts before an old review, then newest saved first.
        assertEquals(listOf("e10", "e9", "e8", "e7", "e6", "e5"), weekly.drop(1).map { it.episodeId })
        assertTrue(BrinkWeeklyReviewPolicy.weekly(bookmarks.take(2), records, now, ZoneOffset.UTC).map { it.episodeId } == listOf("e1"))
    }
}
