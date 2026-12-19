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

    @Test fun hidingTheOpeningFilterKeepsAnAccessibleInbox() {
        val pinned = BrinkInboxScope.Priority
        val settings = BrinkInboxSettings(defaultScope = pinned, firstScope = pinned)
        assertEquals(settings, settings.withScopeVisible(BrinkInboxScope.All, false))
        val hidden = settings.withScopeVisible(pinned, false).validated()
        assertEquals(BrinkInboxScope.All, hidden.defaultScope)
        assertNull(hidden.firstScope)
        assertTrue(pinned in hidden.hiddenScopes)
        assertEquals(settings.hiddenScopes, hidden.withScopeVisible(pinned, true).hiddenScopes)
        assertEquals(pinned, settings.withScopeVisible(BrinkInboxScope.Today, false).defaultScope)
    }
    @Test fun continueListeningCardBodyOpensDetailsAndOnlyResumePlays() {
        val episode = episode("partly-played")
        val opened = mutableListOf<String>()
        val played = mutableListOf<Episode>()
        val actions = BrinkContinueCardActions(episode, { opened += it }, { played += it })

        actions.openDetails()
        assertEquals(listOf(episode.id), opened)
        assertTrue(played.isEmpty())

        actions.resumePlayback()
        assertEquals(listOf(episode.id), opened)
        assertEquals(listOf(episode), played)
    }

    @Test fun inboxUsesFollowedShowsOnlyAndDeduplicatesStableEpisodeIds() {
        val a = episode("A", date = 10)
        val b = episode("B", date = 20)
        val hidden = episode("hidden", "other", 30)
        val shows = listOf(Show("show", "Show", "", "", "", 0, listOf(a, b, a)), Show("other", "Other", "", "", "", 0, listOf(hidden)))
        assertEquals(listOf("B", "A"), BrinkInboxPolicy.followedEpisodes(shows, setOf("show")).map { it.id })
        assertTrue(BrinkInboxPolicy.followedEpisodes(shows, emptySet()).isEmpty())
    }

    @Test fun carouselShowsUnfinishedRecentReleasesInDateOrder() {
        val now = 1_800_000_000_000L
        val episodes = listOf(episode("older", "one", now - 10), episode("new", "one", now - 1),
            episode("done", "two", now - 2), episode("started", "three", now - 3),
            episode("backlog", "three", now - 4), episode("other", "four", now - 5))
        val result = BrinkInboxPolicy.carousel(episodes, setOf("done"), now)
        assertEquals(listOf("new", "started", "backlog", "other", "older"), result.map { it.id })
    }


    @Test fun recentRepeatListeningAndLikesBringPreferredShowsForward() {
        val now = 1_800_000_000_000L
        val hour = 3_600_000L
        val history = listOf(
            ListeningEntry("repeat-a", 0, 60_000, now - hour),
            ListeningEntry("repeat-b", 200_000, 120_000, now - 3 * hour),
            ListeningEntry("liked", 30_000, 60_000, now - hour),
            ListeningEntry("sampled", 30_000, 31_000, now - hour),
        )
        val owners = mapOf("repeat-a" to "favorite", "repeat-b" to "favorite", "liked" to "liked-show", "sampled" to "one-play")
        val affinity = BrinkInboxPolicy.carouselAffinity(history, setOf("liked"), owners.values.toSet(), emptySet(), now, owners::get)
        assertEquals(mapOf("favorite" to 4, "liked-show" to 3, "one-play" to 2), affinity)
        val releases = listOf(
            episode("latest", "other", now - hour),
            episode("one-play-release", "one-play", now - 4 * hour),
            episode("liked-release", "liked-show", now - 4 * hour),
            episode("favorite-release", "favorite", now - 5 * hour),
        )

        assertEquals(listOf("latest", "liked-release", "one-play-release", "favorite-release"),
            BrinkInboxPolicy.carousel(releases, emptySet(), now).map { it.id })
        assertEquals(listOf("favorite-release", "latest", "liked-release", "one-play-release"),
            BrinkInboxPolicy.carousel(releases, emptySet(), now, affinity = affinity).map { it.id })
    }

    @Test fun listeningAffinityIgnoresStatusEditsAndStaleMissingOrExcludedHistory() {
        val now = 1_800_000_000_000L
        val day = 86_400_000L
        val owners = mapOf("status" to "show", "preview" to "show", "future" to "show", "stale" to "show",
            "recent" to "show", "less-recent" to "show", "hidden" to "hidden", "local" to "local-files", "unfollowed" to "other")
        val history = listOf(
            ListeningEntry("status", 600_000, 0, now),
            ListeningEntry("preview", 5_000, 5_000, now),
            ListeningEntry("recent", 0, 30_000, now),
            ListeningEntry("recent", 120_000, 120_000, now - 1),
            ListeningEntry("less-recent", 0, 300_000, now - 20 * day),
            ListeningEntry("stale", 0, 300_000, now - 31 * day),
            ListeningEntry("future", 0, 300_000, now + 1),
        ) + listOf("missing", "hidden", "local", "unfollowed").map { ListeningEntry(it, 0, 120_000, now) }
        assertEquals(mapOf("show" to 3), BrinkInboxPolicy.carouselAffinity(history, setOf("status"),
            setOf("show", "hidden", "local-files"), setOf("hidden"), now, owners::get))
    }

    @Test fun listeningAffinityCapsBothLookupsAndAProlificShowBoost() {
        val now = 1_800_000_000_000L
        val history = (1..100).map { ListeningEntry(it.toString(), 0, 100_000, now - it) }.reversed()
        val lookedUp = mutableListOf<String>()
        val affinity = BrinkInboxPolicy.carouselAffinity(history, emptySet(), setOf("show"), emptySet(), now) {
            lookedUp.add(it)
            "show"
        }
        assertEquals((1..48).map(Int::toString), lookedUp)
        assertEquals(mapOf("show" to 6), affinity)
    }

    @Test fun personalizationPreservesFreshnessManualPriorityAndExclusions() {
        val now = 1_800_000_000_000L
        val hour = 3_600_000L
        val releases = listOf(
            episode("current", "regular", now),
            episode("priority", "starred", now - 3 * hour),
            episode("favorite", "favorite", now - 3 * 24 * hour),
            episode("played", "favorite", now),
            episode("archived", "favorite", now),
            episode("hidden", "hidden", now),
            episode("future", "favorite", now + 1),
            episode("undated", "favorite", 0),
            episode("stale", "favorite", now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS - 1),
        )
        val affinity = mapOf("favorite" to 6, "hidden" to 6)
        val result = BrinkInboxPolicy.carousel(releases, setOf("played"), now, archived = setOf("archived"),
            hiddenShows = setOf("hidden"), priorities = setOf("starred"), affinity = affinity)
        assertEquals(listOf("priority", "current", "favorite"), result.map { it.id })
        assertEquals("Even the maximum boost cannot put a three-day-old release before today's release", "current",
            BrinkInboxPolicy.carousel(releases, setOf("played"), now, archived = setOf("archived"),
                hiddenShows = setOf("hidden"), affinity = affinity).first().id)
    }

    @Test fun personalizedCarouselReservesTheNewestReleaseAndVariesASingleShowHeavyFront() {
        val now = 1_800_000_000_000L
        val favorites = (1..16).map { episode("favorite-$it", "favorite", now - it) }
        val releases = favorites + episode("new", "new", now) +
            episode("weekly", "weekly", now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS + 1)
        val ranked = BrinkInboxPolicy.carousel(releases, emptySet(), now, affinity = mapOf("favorite" to 6),
            olderAlternatives = { represented ->
                assertEquals(setOf("new", "favorite", "weekly"), represented)
                sequenceOf(episode("monthly", "monthly", now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS - 1))
            })
        assertEquals(listOf("favorite-1", "new", "weekly", "monthly") + (2..9).map { "favorite-$it" }, ranked.map { it.id })
    }

    @Test fun arrivingEpisodeTakesFocusEvenWhenAnOlderFavoriteStillRanksFirst() {
        val old = episode("old", "favorite", 1000)
        val fresh = episode("fresh", "other", 1100)
        val earlier = episode("earlier", "third", 800)
        val previous = listOf(old, earlier)
        val next = BrinkInboxPolicy.carousel(previous + fresh, emptySet(), 1100, affinity = mapOf("favorite" to 6))
        assertEquals(listOf("old", "fresh", "earlier"), next.map { it.id })
        fun anchor(id: String, source: BrinkCarouselSource = BrinkCarouselSource.NewEpisodes) =
            BrinkInboxPolicy.updatedCarouselAnchor(previous, next, id, source)
        assertEquals("fresh", anchor("old"))
        assertEquals("fresh", anchor("old", BrinkCarouselSource.Starred))
        assertEquals("earlier", anchor("earlier"))
        assertEquals("old", anchor("old", BrinkCarouselSource.UpNext))
        assertEquals(0, BrinkInboxPolicy.carouselSelectionIndex(next.map { it.id }, "old", anchor("old"), 1))
        assertEquals("old", BrinkInboxPolicy.updatedCarouselAnchor(next, next.reversed(), "old", BrinkCarouselSource.NewEpisodes))
    }

    @Test fun foregroundChecksRotateAndRespectAvailabilityAndCooldowns() {
        val shows = (1..10).map { Show("$it", "Show", "", "", "", 0, emptyList(), "https://example.org/$it") }
        val state = BrinkState(loaded = true, shows = shows, followed = shows.map { it.id }.toSet() - "1",
            loadingShows = setOf("2"), librarySettings = BrinkLibrarySettings(inbox = BrinkInboxSettings(hiddenShows = setOf("3"))))
        val checks = BrinkHomeReleaseChecks()
        val refreshed = mapOf("4" to 0L)
        assertEquals(listOf("5", "6"), checks.take(state, refreshed, 0, metered = true))
        checks.recordAttempt("5", 0)
        // Leaving Home interrupted the second feed. Only the first gets the full cooldown.
        assertTrue(checks.take(state, refreshed, 1000, metered = true).isEmpty())
        val next = checks.take(state, refreshed, 60_000, metered = false)
        assertEquals(listOf("7", "8", "9", "10", "6"), next)
        next.forEach { checks.recordAttempt(it, 60_000) }
        assertTrue(checks.take(state, refreshed, 120_000, metered = false).isEmpty())
        assertEquals(listOf("4", "5"), checks.take(state, refreshed, 300_000, metered = false))
        assertFalse(BrinkHomeReleaseChecks.eligible(state.copy(refreshing = true), "5"))
        assertFalse(BrinkHomeReleaseChecks.eligible(state.copy(restoring = true), "5"))
        assertFalse(BrinkHomeReleaseChecks.eligible(state.copy(librarySettings = BrinkLibrarySettings(backgroundRefresh = false)), "5"))
        assertFalse(BrinkHomeReleaseChecks.eligible(state.copy(librarySettings = BrinkLibrarySettings(
            inbox = BrinkInboxSettings(carouselSource = BrinkCarouselSource.UpNext))), "5"))
    }

    @Test fun carouselKeepsThePlayerEpisodeCenteredAfterTheRailReorders() {
        val ids = listOf("new", "earlier", "playing")
        assertEquals(2, BrinkInboxPolicy.carouselSelectionIndex(ids, "playing", "earlier", 1))
        assertEquals(2, BrinkInboxPolicy.carouselSelectionIndex(ids, null, "playing", 1))
    }

    @Test fun carouselKeepsItsSelectionWhenThePlayerEpisodeIsOutsideTheRail() {
        val ids = listOf("new", "earlier")
        assertEquals(1, BrinkInboxPolicy.carouselSelectionIndex(ids, "outside", "earlier", 0))
        assertEquals(1, BrinkInboxPolicy.carouselSelectionIndex(ids, "outside", "removed", 4))
        assertNull(BrinkInboxPolicy.carouselSelectionIndex(emptyList(), "outside", "removed", 4))
    }

    @Test fun diverseReleasesKeepDateOrderEvenWithPriorityShows() {
        val now = 1_800_000_000_000L
        val episodes = listOf(episode("fresh", "one", now - 1), episode("regular", "two", now - 10),
            episode("starred-old", "fav", now - 50), episode("starred-new", "fav", now - 20))
        assertEquals(listOf("fresh", "regular", "starred-new", "starred-old"),
            BrinkInboxPolicy.carousel(episodes, emptySet(), now, priorities = setOf("fav")).map { it.id })
        assertEquals("no priorities, plain date order", listOf("fresh", "regular", "starred-new", "starred-old"),
            BrinkInboxPolicy.carousel(episodes, emptySet(), now).map { it.id })
    }

    @Test fun refreshAdmitsNewReleasesEvenWhenPriorityShowsFillTheCarousel() {
        val now = 1_800_000_000_000L
        val cached = (1..12).map { episode("priority-$it", "fav", now - 100 - it) }
        val refreshed = cached + episode("newest", "other", now - 1)
        assertEquals(listOf("newest") + (1..11).map { "priority-$it" },
            BrinkInboxPolicy.carousel(refreshed, emptySet(), now, priorities = setOf("fav")).map { it.id })
    }

    @Test fun groupsFollowTheOldestFirstSort() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 11, 28)
        fun at(day: LocalDate) = day.atStartOfDay(zone).plusHours(12).toInstant().toEpochMilli()
        val episodes = listOf(episode("old", date = at(today.minusDays(3))), episode("new", date = at(today)))
        val newest = BrinkInboxPolicy.displayGroups(episodes.reversed(), BrinkInboxGrouping.Day, today, zone, Locale.UK)
        assertEquals("Today", newest.first().label)
        val oldest = BrinkInboxPolicy.displayGroups(episodes, BrinkInboxGrouping.Day, today, zone, Locale.UK, BrinkInboxSort.Oldest)
        assertEquals(listOf("old", "new"), oldest.flatMap { it.episodes }.map { it.id })
        assertEquals("Today", oldest.last().label)
    }

    @Test fun carouselRejectsOldUnknownAndFutureReleasesAndDoesNotPad() {
        val now = 1_800_000_000_000L
        val cutoff = now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS
        val episodes = listOf(episode("old", "one", cutoff - 1), episode("unknown", "two", 0),
            episode("future", "three", now + 1), episode("boundary", "four", cutoff))
        assertEquals(listOf("boundary"), BrinkInboxPolicy.carousel(episodes, emptySet(), now).map { it.id })
        assertTrue(BrinkInboxPolicy.carousel(episodes, setOf("boundary"), now).isEmpty())
    }

    @Test fun carouselIsBoundedAndDateTiesAreStable() {
        val now = 1_800_000_000_000L
        val episodes = (0..30).map { episode("%02d".format(it), "show-$it", now) }.reversed()
        assertEquals((0..11).map { "%02d".format(it) }, BrinkInboxPolicy.carousel(episodes, emptySet(), now).map { it.id })
    }

    @Test fun homeCarouselTakesNewestTwelveFromFollowedShowsAfterExclusions() {
        val now = 1_800_000_000_000L
        val firstFeed = (1..16).map { episode("daily-$it", "daily", now - it) }.reversed()
        val secondFeed = listOf(episode("weekly", "weekly", now - 5))
        val otherFeed = listOf(episode("unfollowed", "other", now))
        val shows = listOf(
            Show("daily", "Daily", "", "", "", 0, firstFeed),
            Show("weekly", "Weekly", "", "", "", 0, secondFeed),
            Show("other", "Other", "", "", "", 0, otherFeed),
        )
        val releases = BrinkInboxPolicy.followedEpisodes(shows, setOf("daily", "weekly"))
        val hero = BrinkInboxPolicy.carousel(releases, setOf("daily-4"), now, archived = setOf("daily-1"))
        assertEquals(listOf("daily-2", "weekly", "daily-3") + (5..13).map { "daily-$it" }, hero.map { it.id })
    }

    @Test fun dominantFeedGivesOtherFollowedShowsOneSlotBeforeDateOrderResumes() {
        val now = 1_800_000_000_000L
        val cutoff = now - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS
        val frequent = (1..16).map { episode("daily-$it", "daily", now - it) }
        val weekly = episode("weekly", "weekly", cutoff - 1)
        val older = episode("older", "monthly", cutoff - 100)
        val hero = BrinkInboxPolicy.carousel(frequent + weekly, emptySet(), now,
            olderAlternatives = { represented ->
                assertEquals(setOf("daily", "weekly"), represented)
                sequenceOf(older, episode("duplicate", "monthly", cutoff - 110))
            })
        assertEquals(listOf("daily-1", "weekly", "older") + (2..10).map { "daily-$it" }, hero.map { it.id })
    }

    @Test fun continueListeningUsesDurableResumeBankAndExcludesTheCurrentEpisode() {
        val episodes = (0..510).map { episode("$it") }
        val resumes = episodes.associate { it.id to entry(it.id, 100, it.id.toLong()) }
        val catalog = episodes.associateBy(Episode::id)
        val result = BrinkInboxPolicy.continueListening(resumes, setOf("510"), setOf("508"), "509", catalog,
            BrinkInboxPolicy.CONTINUE_RAIL_LIMIT)
        assertEquals("507", result.first().id)
        assertEquals(8, result.size)
        val full = BrinkInboxPolicy.continueListening(resumes, setOf("510"), setOf("508"), "509", catalog)
        assertEquals(result, full.take(8))
        assertFalse(full.any { it.id in setOf("508", "509", "510") })
        assertTrue(full.any { it.id == "0" })
    }

    @Test fun missingOrUnstartedResumeEntriesDoNotProducePlaceholderCards() {
        val resumes = mapOf("missing" to entry("missing", 100, 3), "A" to entry("A", 0, 2))
        assertTrue(BrinkInboxPolicy.continueListening(resumes, emptySet(), emptySet(), null, mapOf("A" to episode("A"))).isEmpty())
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

    @Test fun contentFacetsUseActualLengthAndShowGenreWithinTheCurrentScope() {
        val short = episode("short", "tech").copy(durationSeconds = 1_799)
        val long = episode("long", "news").copy(durationSeconds = 1_800)
        val unknown = episode("unknown", "tech").copy(durationSeconds = 0)
        val genres = mapOf("tech" to BrinkInboxFacet.Technology, "news" to BrinkInboxFacet.News)
        val rows = listOf(short, long, unknown)
        assertEquals(linkedMapOf(BrinkInboxFacet.Short to 1, BrinkInboxFacet.Long to 1,
            BrinkInboxFacet.Technology to 2, BrinkInboxFacet.News to 1), BrinkInboxPolicy.facets(rows, genres))
        assertTrue(BrinkInboxPolicy.facets(listOf(short, unknown), genres).isEmpty())
        val starred = BrinkInboxPolicy.refine(rows, BrinkInboxRefinement.Starred, BrinkInboxFacet.Technology,
            genres, emptySet(), setOf("long", "unknown"), emptyMap(), BrinkInboxSort.Shortest)
        assertEquals(listOf("unknown"), starred.map { it.id })
    }

    @Test fun inboxWindowAndHiddenShowsLeaveTheUnderlyingCatalogUntouched() {
        val today = LocalDate.of(2026, 11, 26)
        val zone = ZoneId.of("Asia/Kolkata")
        val newest = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val rows = listOf(episode("hidden", "hidden", newest), episode("played", date = newest),
            episode("queued", date = newest), episode("playing", date = newest), episode("started", date = newest),
            episode("archived", date = newest), episode("earlier", date = newest - 5 * 86_400_000),
            episode("old", date = newest - 15 * 86_400_000))
        val settings = BrinkInboxSettings(windowDays = 7, hiddenShows = setOf("hidden"))
        val window = BrinkInboxPolicy.window(rows, settings.windowDays, today, zone)
        val available = BrinkInboxPolicy.available(window, settings, setOf("archived"), setOf("played"),
            setOf("queued", "playing"), "playing")
        val resumes = mapOf("playing" to entry("playing", 1_000, 1), "started" to entry("started", 20_000, 1))
        // iPhone 12-13: a hand-queued release leaves the Inbox; the playing and started episodes stay.
        assertEquals(listOf("playing", "started", "earlier"), available.map { it.id })
        val autoAdded = BrinkInboxPolicy.available(window, settings, setOf("archived"), setOf("played"),
            setOf("queued", "playing"), "playing", autoAdded = setOf("queued"))
        assertEquals("An Auto Add row stays until the listener acts", listOf("queued", "playing", "started", "earlier"), autoAdded.map { it.id })
        val unplayed = BrinkInboxPolicy.refine(available, BrinkInboxRefinement.Unplayed, null,
            emptyMap(), setOf("played"), emptySet(), resumes, BrinkInboxSort.Newest)
        assertEquals(listOf("earlier"), unplayed.map { it.id })
        val archivable = autoAdded.filter { BrinkInboxPolicy.canArchiveWithGroup(it.id, "playing", resumes) }
        assertEquals(listOf("queued", "earlier"), archivable.map { it.id })
        assertEquals(8, rows.size)
    }

    @Test fun genreGroupsKeepFirstAppearanceOrderAndPutUnknownGenresLast() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 15)
        val rows = listOf(episode("a", "news", 5), episode("b", "plain", 4), episode("c", "tech", 3), episode("d", "news", 2))
        val genres = mapOf("news" to BrinkInboxFacet.News, "tech" to BrinkInboxFacet.Technology)
        val groups = BrinkInboxPolicy.displayGroups(rows, BrinkInboxGrouping.Genre, today, zone, Locale.UK, genres = genres)
        assertEquals(listOf("News", "Technology", "Other"), groups.map { it.label })
        assertEquals(listOf("a", "d"), groups.first().episodes.map { it.id })
    }

    @Test fun inboxSearchMatchesEveryWordAcrossTitleShowAndNotes() {
        val rows = listOf(episode("Café talk", "s", 1).copy(showTitle = "Morning Brew"), episode("Other", "s", 2))
        assertEquals(listOf("Café talk"), BrinkInboxPolicy.search(rows, "cafe brew").map { it.id })
        assertEquals(rows, BrinkInboxPolicy.search(rows, "  "))
        assertTrue(BrinkInboxPolicy.search(rows, "brew missing").isEmpty())
    }

    @Test fun dayHeadingsNameTheWeekdayInsideTheLastWeek() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 15) // Tuesday
        fun at(day: LocalDate) = day.atStartOfDay(zone).plusHours(12).toInstant().toEpochMilli()
        val rows = listOf(episode("t", date = at(today)), episode("y", date = at(today.minusDays(1))),
            episode("w", date = at(today.minusDays(3))), episode("o", date = at(today.minusDays(9))))
        val labels = BrinkInboxPolicy.displayGroups(rows, BrinkInboxGrouping.Day, today, zone, Locale.UK).map { it.label }
        assertEquals(listOf("Today", "Yesterday", "Saturday", "Sun, 6 Dec"), labels)
    }

    @Test fun expectedReleasesUseStableWeekdaysAndKeepReleasedEpisodesSeparate() {
        val today = LocalDate.of(2026, 11, 26)
        val zone = ZoneId.of("Asia/Kolkata")
        fun show(id: String, vararg daysAgo: Long): Show {
            val episodes = daysAgo.map { day ->
                episode("$id-$day", id, today.minusDays(day).atTime(8, 0).atZone(zone).toInstant().toEpochMilli())
            }
            return Show(id, id, "", "", "", 0, episodes)
        }
        val shows = listOf(
            show("today", 7, 14, 21, 28), show("released", 0, 7, 14, 21),
            show("tomorrow", 6, 13, 20, 27), show("sparse", 7, 7, 14, 14),
            show("stale", 49, 56, 63, 70), show("unfollowed", 7, 14, 21, 28),
        )
        val now = today.atTime(10, 0).atZone(zone).toInstant()
        val result = BrinkExpectedReleasePolicy.schedule(shows, shows.map { it.id }.toSet() - "unfollowed", now, zone)
        assertEquals(listOf("today"), result.expectedToday.map { it.showId })
        assertEquals(today.atTime(8, 0).atZone(zone).toInstant(), result.expectedToday.single().estimatedAt)
        assertEquals(listOf("released-0"), result.releasedToday.map { it.episodeId })
        assertEquals(listOf("tomorrow"), result.expectedTomorrow.map { it.showId })
    }

    @Test fun nextReleasePrefersUpcomingTimesAndFallsBackToAnUnconfirmedShow() {
        val today = LocalDate.of(2026, 11, 26)
        val zone = ZoneId.of("Asia/Kolkata")
        fun weekly(id: String, vararg hours: Int) = Show(id, id, "", "", "", 0, hours.mapIndexed { index, hour ->
            episode("$id-$index", id, today.minusWeeks(index + 1L).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli())
        })
        val now = today.atTime(10, 0).atZone(zone)
        val shows = listOf(weekly("later", 19, 19, 19, 19), weekly("earliest", 13, 13, 13, 13),
            weekly("uncertain", 2, 8, 14, 20), weekly("overdue", 6, 6, 6, 6))
        val schedule = BrinkExpectedReleasePolicy.schedule(shows, shows.mapTo(mutableSetOf()) { it.id }, now.toInstant(), zone)
        assertEquals("earliest", schedule.nextPendingToday(now)?.showId)
        assertEquals("later", schedule.nextPendingToday(now.withHour(17))?.showId)
        assertEquals("uncertain", schedule.nextPendingToday(now.withHour(20))?.showId)
        assertNull(schedule.nextPendingToday(now.plusDays(1)))
        assertNull(schedule.expectedToday.single { it.showId == "uncertain" }.estimatedAt)
        assertEquals("overdue", schedule.copy(expectedToday = schedule.expectedToday.filter { it.estimatedAt != null })
            .nextPendingToday(now.withHour(20))?.showId)
    }

    @Test fun aWeekdayFeedDoesNotPredictAnUnseenWeekend() {
        val saturday = LocalDate.of(2026, 11, 28)
        val zone = ZoneId.of("UTC")
        val episodes = (1L..5L).map { day ->
            episode("news-$day", "news", saturday.minusDays(day).atStartOfDay(zone).toInstant().toEpochMilli())
        }
        val news = Show("news", "News", "", "", "", 0, episodes)
        val result = BrinkExpectedReleasePolicy.schedule(listOf(news), setOf("news"), saturday.atStartOfDay(zone).toInstant(), zone)
        assertTrue(result.expectedToday.isEmpty())
        assertTrue(result.expectedTomorrow.isEmpty())
    }

    @Test fun expectedReleasesExcludeYouTubeFeedsAndWatchEpisodes() {
        val today = LocalDate.of(2026, 11, 26)
        val zone = ZoneId.of("UTC")
        val now = today.atTime(10, 0).atZone(zone).toInstant()
        val episodes = (0L..3L).map { week ->
            episode("video-$week", "video", now.minusSeconds(week * 7 * 86_400).toEpochMilli())
        }
        val feed = Show("channel", "Channel", "", "", "", 0, episodes,
            feedUrl = BrinkYouTubeFeedUrl.feedUrlForChannel("UC0123456789012345678901"))
        val mixed = Show("mixed", "Mixed feed", "", "", "", 0, episodes.map {
            it.copy(showId = "mixed", audio = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        } + episode("podcast", "mixed", now.toEpochMilli() - 1))
        val schedule = BrinkExpectedReleasePolicy.schedule(listOf(feed, mixed), setOf(feed.id, mixed.id), now, zone)
        assertEquals(listOf("podcast"), schedule.releasedToday.map { it.episodeId })
        assertTrue(schedule.expectedToday.isEmpty())
        assertTrue(schedule.expectedTomorrow.isEmpty())
    }

}
