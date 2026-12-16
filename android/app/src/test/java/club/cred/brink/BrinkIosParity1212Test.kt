package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** Logic ported from the iPhone 12-11/12-12 changes: Auto Add filters, chapter steps, resume clamp, settings search. */
class BrinkIosParity1212Test {
    private fun episode(id: String, title: String = id, seconds: Long = 0, publishedAt: Long = 0) =
        Episode(id, "show", title, "Show", "", "https://example.com/$id.mp3", seconds, "", 0, publishedAt = publishedAt)

    @Test fun filterNormalizesReversedBoundsAndClamps() {
        val filter = BrinkAutoQueueFilter(minMinutes = 90, maxMinutes = 10, dailyLimit = 500).normalized()
        assertEquals(10, filter.minMinutes)
        assertEquals(90, filter.maxMinutes)
        assertEquals(BrinkAutoQueueFilter.MAX_DAILY_LIMIT, filter.dailyLimit)
        assertEquals(BrinkAutoQueueFilter.MAX_MINUTES, BrinkAutoQueueFilter(minMinutes = 9_999).normalized().minMinutes)
    }

    @Test fun filterLengthBoundsLetUnknownLengthsThrough() {
        val filter = BrinkAutoQueueFilter(minMinutes = 20, maxMinutes = 60)
        assertFalse(filter.passes(episode("short", seconds = 10 * 60)))
        assertTrue(filter.passes(episode("fits", seconds = 30 * 60)))
        assertFalse(filter.passes(episode("long", seconds = 90 * 60)))
        assertTrue(filter.passes(episode("unknown", seconds = 0)))
    }

    @Test fun filterTitleWordsIncludeAnyAndExcludeEvery() {
        val filter = BrinkAutoQueueFilter(titleIncludes = "Interview, deep", titleExcludes = "trailer bonus")
        assertTrue(filter.passes(episode("a", "An INTERVIEW with Ada")))
        assertTrue(filter.passes(episode("b", "Deep dive")))
        assertFalse(filter.passes(episode("c", "News roundup")))
        assertFalse(filter.passes(episode("d", "Interview trailer")))
        assertFalse(filter.passes(episode("e", "Deep bonus")))
    }

    @Test fun filterRoundTripsThroughJsonAndDropsEmpty() {
        val filter = BrinkAutoQueueFilter(5, 45, "talk", "ads", 3)
        assertEquals(filter, BrinkAutoQueueFilter.decode(filter.json()))
        assertNull(BrinkAutoQueueFilter.decode(BrinkAutoQueueFilter().json()))
        assertNull(BrinkAutoQueueFilter.decode("not json"))
    }

    @Test fun dailyBudgetAdmitsNewestIntoRemainingSlots() {
        val candidates = listOf(episode("old", publishedAt = 1), episode("mid", publishedAt = 2), episode("new", publishedAt = 3))
        assertEquals(listOf("mid", "new"), BrinkAutoQueueDailyBudget.admit(candidates, 2, emptySet()).map(Episode::id))
        assertEquals(listOf("new"), BrinkAutoQueueDailyBudget.admit(candidates, 2, setOf("earlier")).map(Episode::id))
        assertTrue(BrinkAutoQueueDailyBudget.admit(candidates, 1, setOf("earlier")).isEmpty())
        assertEquals(3, BrinkAutoQueueDailyBudget.admit(candidates, null, setOf("earlier")).size)
    }

    @Test fun dailyBudgetForgetsAnotherDay() {
        val today = BrinkAutoQueueDailyBudget.day(86_400_000L * 3, ZoneOffset.UTC)
        val raw = BrinkAutoQueueDailyBudget.encode(today, listOf("a", "b"))
        assertEquals(setOf("a", "b"), BrinkAutoQueueDailyBudget.usedToday(raw, today))
        assertTrue(BrinkAutoQueueDailyBudget.usedToday(raw, BrinkAutoQueueDailyBudget.day(86_400_000L * 4, ZoneOffset.UTC)).isEmpty())
        assertTrue(BrinkAutoQueueDailyBudget.usedToday("{broken", today).isEmpty())
    }

    @Test fun chapterStepsSkipChaptersTheListenerSkipped() {
        val timeline = BrinkChapterTimeline(listOf(Chapter(0, "A"), Chapter(60_000, "Ad"), Chapter(120_000, "B"), Chapter(180_000, "C")), 240_000)
        val (previous, next) = timeline.stepTargets(2, setOf(60_000L))
        assertEquals("A", previous?.title)
        assertEquals("C", next?.title)
        val (_, afterFirst) = timeline.stepTargets(0, setOf(60_000L, 120_000L))
        assertEquals("C", afterFirst?.title)
        assertNull(timeline.stepTargets(3, emptySet()).second)
    }

    @Test fun resumeAtTheVeryEndBacksUpThirtySeconds() {
        assertEquals(570_000L, BrinkPlaybackActionPolicy.clampResume(598_000, 600_000))
        assertNull(BrinkPlaybackActionPolicy.clampResume(500_000, 600_000))
        assertNull(BrinkPlaybackActionPolicy.clampResume(59_000, 60_000))
    }

    @Test fun autoAddOnlyQueuesReleasesFromTheLastTwoWeeks() {
        val now = BrinkAutoQueuePolicy.MAX_RELEASE_AGE_MS * 3
        val stale = episode("stale", publishedAt = now - BrinkAutoQueuePolicy.MAX_RELEASE_AGE_MS - 1)
        val fresh = episode("fresh", publishedAt = now - 1_000)
        val baseline = BrinkAutoQueuePolicy.releases(null, listOf(episode("seed", publishedAt = 1)), now).ledger
        val releases = BrinkAutoQueuePolicy.releases(baseline, listOf(stale, fresh), now)
        assertEquals(listOf("fresh"), releases.releases.map(Episode::id))
        assertTrue(releases.ledger.watermark >= fresh.publishedAt)
    }

    private fun search(query: String) = BrinkSettingsSearch.matching(query, { it.name to "" })

    @Test fun settingsSearchToleratesTyposAndFindsSynonyms() {
        assertEquals(BrinkSettingsCategory.Playback, search("autoply").firstOrNull())
        assertTrue(search("too quiet").isNotEmpty())
        assertTrue(search("free space").isNotEmpty())
        assertTrue(search("random order").isNotEmpty())
        assertTrue(search("wifi").isNotEmpty())
    }

    @Test fun settingsSearchNeedsEveryWordInOnePage() {
        assertTrue(search("playback storage").isEmpty())
        assertTrue(BrinkSettingsSearch.fold("Café-Mode").contains("cafemode"))
    }
}
