package club.cred.brink

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** iPhone settings parity: headphone chapter steps, Auto Add limit and filters, badge, digest, bedtime and folder history. */
class BrinkSettingsAutomationTest {
    private fun episode(id: String, type: String = "", season: Int? = null) =
        Episode(id, "show", id, "Show", "", "https://example.com/$id.mp3", 60, "", 0, episodeType = type, seasonNumber = season)

    private val timeline = BrinkChapterTimeline(listOf(Chapter(0, "Intro"), Chapter(60_000, "Main"), Chapter(120_000, "End")), 180_000)

    @Test fun headphoneNextChapterJumpsToTheNextStart() {
        assertEquals(60_000L, BrinkHeadphoneChapterPolicy.target(timeline, 10_000, next = true))
        assertNull(BrinkHeadphoneChapterPolicy.target(timeline, 130_000, next = true))
    }

    @Test fun headphonePreviousChapterRestartsThenStepsBack() {
        assertEquals(60_000L, BrinkHeadphoneChapterPolicy.target(timeline, 70_000, next = false))
        assertEquals(0L, BrinkHeadphoneChapterPolicy.target(timeline, 61_000, next = false))
        assertNull(BrinkHeadphoneChapterPolicy.target(BrinkChapterTimeline(emptyList(), 0), 5_000, next = false))
    }

    @Test fun headphoneActionsKeepSavedNamesAndOnlySkipsSeek() {
        assertEquals(listOf("SkipBack", "SkipForward", "AddBookmark"), BrinkHeadphoneAction.entries.take(3).map { it.name })
        assertEquals(setOf(BrinkHeadphoneAction.SkipBack, BrinkHeadphoneAction.SkipForward), BrinkHeadphoneAction.entries.filter { it.seeks }.toSet())
    }

    @Test fun autoAddLimitOffIsTheOldCeilingAndOlderValuesStaySelectable() {
        assertEquals(500, BrinkAutoQueueSettings.OFF)
        assertTrue(BrinkAutoQueueSettings(BrinkAutoQueueSettings.OFF).validated().off)
        assertEquals(listOf(500, 10, 25, 50, 100, 250), BrinkAutoQueueSettings.choices(100))
        assertTrue(200 in BrinkAutoQueueSettings.choices(200))
        assertFalse(BrinkAutoQueueSettings(200).validated().off)
    }

    @Test fun autoAddSkipsTrailersAndBonusUnlessIncluded() {
        assertFalse(BrinkAutoQueueFilter.admits(null, episode("t", BrinkFeedMetadata.TRAILER), null))
        assertFalse(BrinkAutoQueueFilter.admits(null, episode("b", BrinkFeedMetadata.BONUS), null))
        assertTrue(BrinkAutoQueueFilter.admits(null, episode("full"), null))
        assertTrue(BrinkAutoQueueFilter.admits(BrinkAutoQueueFilter(includeTrailers = true), episode("t", BrinkFeedMetadata.TRAILER), null))
    }

    @Test fun currentSeasonOnlySkipsOlderSeasons() {
        val filter = BrinkAutoQueueFilter(currentSeasonOnly = true)
        val season = BrinkAutoQueueFilter.currentSeason(listOf(episode("a", season = 2), episode("b", season = 3), episode("c")))
        assertEquals(3, season)
        assertFalse(filter.passes(episode("old", season = 2), season))
        assertTrue(filter.passes(episode("new", season = 3), season))
        assertTrue(filter.passes(episode("unnumbered"), season))
    }

    @Test fun episodeTypeFiltersSurviveTheirJson() {
        val filter = BrinkAutoQueueFilter(includeTrailers = true, currentSeasonOnly = true)
        assertEquals(filter, BrinkAutoQueueFilter.decode(filter.json()))
        assertTrue(filter.hasFilters)
    }

    @Test fun badgeNumberFollowsStyle() {
        val base = BrinkPlaybackSettings()
        assertEquals(0, BrinkReleaseBadgePolicy.number(base, 3))
        assertEquals(1, BrinkReleaseBadgePolicy.number(base.copy(releaseBadge = true), 3))
        assertEquals(3, BrinkReleaseBadgePolicy.number(base.copy(releaseBadge = true, releaseBadgeCount = true), 3))
    }

    @Test fun digestCountsEachShowOnce() {
        val day = java.time.LocalDate.of(2026, 12, 15)
        val schedule = BrinkReleaseSchedule(
            releasedToday = listOf(BrinkReleaseRow("a", "A", 0, ""), BrinkReleaseRow("b", "B", 0, "")),
            expectedToday = listOf(BrinkReleaseRow("b", "B", 0, ""), BrinkReleaseRow("c", "C", 0, "")),
            expectedTomorrow = emptyList(), day = day)
        assertEquals(3, BrinkReleaseDigest.count(schedule))
    }

    @Test fun bedtimeReminderIsLateNightAndEveryFewNights() {
        val late = LocalDateTime.of(2026, 12, 15, 23, 30)
        val afterMidnight = LocalDateTime.of(2026, 12, 16, 1, 0)
        assertEquals(BrinkBedtimeReminderPolicy.night(late), BrinkBedtimeReminderPolicy.night(afterMidnight))
        assertTrue(BrinkBedtimeReminderPolicy.due(late, null, enabled = true, playing = true, timerOn = false))
        assertFalse(BrinkBedtimeReminderPolicy.due(LocalDateTime.of(2026, 12, 15, 15, 0), null, true, true, false))
        assertFalse(BrinkBedtimeReminderPolicy.due(late, null, true, true, timerOn = true))
        val shown = BrinkBedtimeReminderPolicy.night(late)
        assertFalse(BrinkBedtimeReminderPolicy.due(afterMidnight, shown, true, true, false))
        assertFalse(BrinkBedtimeReminderPolicy.due(late.plusDays(2), shown, true, true, false))
        assertTrue(BrinkBedtimeReminderPolicy.due(late.plusDays(3), shown, true, true, false))
    }

    @Test fun folderHistoryKeepsTenNewestAndRoundTrips() {
        val entries = (0 until 14).map { BrinkFolderHistory.Entry(it.toLong(), listOf(BrinkFolder("f$it", "Folder $it", listOf("s$it")))) }
        val kept = BrinkFolderHistory.trimmed(entries)
        assertEquals(BrinkFolderHistory.LIMIT, kept.size)
        assertEquals(0L, kept.first().savedAt)
        assertEquals(kept, BrinkFolderHistory.decode(JSONArray(BrinkFolderHistory.encode(kept).toString())))
    }

    @Test fun folderRestoreDropsUnknownShowsAndKeepsSmartPlaylistFolders() {
        val entry = BrinkFolderHistory.Entry(1, listOf(BrinkFolder("old", "Old", listOf("a", "gone", "b"))))
        val current = listOf(BrinkFolder("smart-source", "Source", listOf("b", "c")), BrinkFolder("other", "Other", listOf("d")))
        val restored = BrinkFolderHistory.restorable(entry, current, setOf("smart-source")) { it != "gone" }
        assertEquals(listOf(BrinkFolder("old", "Old", listOf("a", "b")), BrinkFolder("smart-source", "Source", listOf("c"))), restored)
    }
}
