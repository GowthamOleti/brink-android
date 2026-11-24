package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class BrinkInboxPolicyTest {
    private fun episode(id: String, show: String = "show", date: Long = 1) = Episode(id, show, "Episode $id", "Show", "Notes", "https://example.com/$id.mp3", 60, "Date", 0, publishedAt = date)
    private fun entry(id: String, position: Long, at: Long) = ListeningEntry(id, position, position, at)

    @Test fun inboxUsesFollowedShowsOnlyAndDeduplicatesStableEpisodeIds() {
        val a = episode("A", date = 10)
        val b = episode("B", date = 20)
        val hidden = episode("hidden", "other", 30)
        val shows = listOf(Show("show", "Show", "", "", "", 0, listOf(a, b, a)), Show("other", "Other", "", "", "", 0, listOf(hidden)))
        assertEquals(listOf("B", "A"), BrinkInboxPolicy.followedEpisodes(shows, setOf("show")).map { it.id })
        assertTrue(BrinkInboxPolicy.followedEpisodes(shows, emptySet()).isEmpty())
    }

    @Test fun carouselOnlyShowsFreshUnstartedLatestReleasesInDateOrder() {
        val now = 1_800_000_000_000L
        val episodes = listOf(episode("older", "one", now - 10), episode("new", "one", now - 1),
            episode("done", "two", now - 2), episode("started", "three", now - 3),
            episode("backlog", "three", now - 4), episode("other", "four", now - 5))
        val result = BrinkInboxPolicy.carousel(episodes, mapOf("started" to entry("started", 100, 1)), setOf("done"), now)
        assertEquals(listOf("new", "backlog", "other", "older"), result.map { it.id })
    }

    @Test fun carouselRejectsOldUnknownAndFutureReleasesAndDoesNotPad() {
        val now = 1_800_000_000_000L
        val cutoff = now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS
        val episodes = listOf(episode("old", "one", cutoff - 1), episode("unknown", "two", 0),
            episode("future", "three", now + 1), episode("boundary", "four", cutoff))
        assertEquals(listOf("boundary"), BrinkInboxPolicy.carousel(episodes, emptyMap(), emptySet(), now).map { it.id })
        assertTrue(BrinkInboxPolicy.carousel(episodes, emptyMap(), setOf("boundary"), now).isEmpty())
    }

    @Test fun carouselIsBoundedAndDateTiesAreStable() {
        val now = 1_800_000_000_000L
        val episodes = (0..30).map { episode("%02d".format(it), "show-$it", now) }.reversed()
        assertEquals((0..5).map { "%02d".format(it) }, BrinkInboxPolicy.carousel(episodes, emptyMap(), emptySet(), now).map { it.id })
    }

    @Test fun homeCarouselTakesNewestSixFromFollowedShowsAfterExclusions() {
        val now = 1_800_000_000_000L
        val firstFeed = (1..10).map { episode("daily-$it", "daily", now - it) }.reversed()
        val secondFeed = listOf(episode("weekly", "weekly", now - 5))
        val otherFeed = listOf(episode("unfollowed", "other", now))
        val shows = listOf(
            Show("daily", "Daily", "", "", "", 0, firstFeed),
            Show("weekly", "Weekly", "", "", "", 0, secondFeed),
            Show("other", "Other", "", "", "", 0, otherFeed),
        )
        val releases = BrinkInboxPolicy.followedEpisodes(shows, setOf("daily", "weekly"))
        val hero = BrinkInboxPolicy.carousel(releases, mapOf("daily-2" to entry("daily-2", 100, 1)),
            setOf("daily-4"), now, archived = setOf("daily-1"))
        assertEquals(listOf("daily-3", "daily-5", "weekly", "daily-6", "daily-7", "daily-8"), hero.map { it.id })
    }

    @Test fun continueListeningUsesDurableResumeBankAndKeepsCurrentFirst() {
        val episodes = (0..510).map { episode("$it") }
        val resumes = episodes.associate { it.id to entry(it.id, 100, it.id.toLong()) }
        val result = BrinkInboxPolicy.continueListening(episodes, resumes, setOf("510"), "0", 1)
        assertEquals("0", result.first().id)
        assertEquals(8, result.size)
        assertEquals("509", result[1].id)
        assertFalse(result.any { it.id == "510" })
    }

    @Test fun missingOrUnstartedResumeEntriesDoNotProducePlaceholderCards() {
        val resumes = mapOf("missing" to entry("missing", 100, 3), "A" to entry("A", 0, 2))
        assertTrue(BrinkInboxPolicy.continueListening(listOf(episode("A")), resumes, emptySet(), null, 0).isEmpty())
    }

    @Test fun datesUseDeviceZoneAndUnknownPublicationDatesStayInEarlierReleases() {
        val today = LocalDate.of(2026, 11, 8)
        val zone = ZoneId.of("Asia/Kolkata")
        val midnight = ZonedDateTime.of(2026, 11, 8, 0, 15, 0, 0, zone).toInstant().toEpochMilli()
        val yesterday = midnight - 60 * 60 * 1000
        val result = BrinkInboxPolicy.groups(listOf(episode("unknown", date = 0), episode("yesterday", date = yesterday), episode("today", date = midnight)), today, zone, Locale.ENGLISH)
        assertEquals(listOf("Today", "Yesterday", "Earlier releases"), result.map { it.label })
        assertEquals(listOf("today", "yesterday", "unknown"), result.flatMap { it.episodes }.map { it.id })
    }

    @Test fun olderDatesRemainDistinctDayGroupsAndAreNotTruncated() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 11, 8)
        val episodes = (0..30).map { day -> episode("$day", date = today.minusDays(day.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()) }
        val result = BrinkInboxPolicy.groups(episodes.reversed(), today, zone, Locale.ENGLISH)
        assertEquals(31, result.size)
        assertEquals("Today", result.first().label)
        assertEquals("30", result.last().episodes.single().id)
    }
    @Test fun inboxDateFiltersRespectLocalMidnightAndExcludeOtherDays() {
        val today = LocalDate.of(2026, 11, 9)
        val zone = ZoneId.of("Asia/Kolkata")
        val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val episodes = listOf(episode("unknown", date = 0), episode("yesterday", date = midnight - 1),
            episode("today", date = midnight), episode("tomorrow", date = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()))
        assertEquals(listOf("today"), BrinkInboxPolicy.filter(episodes, "Today", emptySet(), today, zone).map { it.id })
        assertEquals(listOf("yesterday"), BrinkInboxPolicy.filter(episodes, "Yesterday", emptySet(), today, zone).map { it.id })
        assertEquals(episodes, BrinkInboxPolicy.filter(episodes, "All", emptySet(), today, zone))
    }

    @Test fun thisWeekUsesLocaleCalendarAndDstSafeBoundaries() {
        val today = LocalDate.of(2026, 11, 1)
        val zone = ZoneId.of("America/New_York")
        val episodes = listOf(episode("saturday", date = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()),
            episode("sunday", date = today.atTime(23, 30).atZone(zone).toInstant().toEpochMilli()))
        assertEquals(listOf("sunday"), BrinkInboxPolicy.filter(episodes, "This week", emptySet(), today, zone, Locale.US).map { it.id })
        assertEquals(listOf("saturday", "sunday"), BrinkInboxPolicy.filter(episodes, "This week", emptySet(), today, zone, Locale.UK).map { it.id })
    }

    @Test fun priorityFilterOnlyIncludesEpisodesFromPriorityShows() {
        val episodes = listOf(episode("regular", "regular"), episode("priority", "priority"))
        assertEquals(listOf("priority"), BrinkInboxPolicy.filter(episodes, "Priority", setOf("priority"),
            LocalDate.of(2026, 11, 9), ZoneId.of("UTC")).map { it.id })
    }

}
