package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkShowEpisodeQueryTest {
    private fun episode(id: String, title: String = id, date: Long = 1, duration: Long = 1, season: Int? = null) =
        Episode(id, "show", title, "Show", "Preview", "https://example.com/$id.mp3", duration, "Date", 0,
            publishedAt = date, detailsLoaded = false, seasonNumber = season)
    private fun loader(rows: List<Episode>, generation: Long = 11) = { offset: Int, limit: Int ->
        assertTrue(limit in 1..128)
        val page = rows.drop(offset).take(limit)
        BrinkEpisodePreviewPage(page, offset + page.size, rows.size, generation)
    }
    private fun request(sort: BrinkShowEpisodeSort = BrinkShowEpisodeSort.Newest,
        grouping: BrinkShowEpisodeGrouping = BrinkShowEpisodeGrouping.None, filter: String = "Episodes", token: String = "request") =
        BrinkShowEpisodeQuery(filter, BrinkShowDisplaySettings(sort, grouping), token)
    private fun page(rows: List<Episode>, request: BrinkShowEpisodeQuery = request(), context: BrinkShowEpisodeQueryContext = BrinkShowEpisodeQueryContext()) =
        BrinkShowEpisodeQueries.page(request, context = context, readPreviewPage = loader(rows))

    @Test fun allSixSortsAreExactAndUnknownMetadataStaysLastInBothDirections() {
        val rows = listOf(episode("b", "Alpha", 30, 30), episode("a", "beta", 10, 10),
            episode("c", "ALPHA", 20, 20), episode("z", "", 0, 0))
        val expected = mapOf(
            BrinkShowEpisodeSort.Newest to listOf("b", "c", "a", "z"),
            BrinkShowEpisodeSort.Oldest to listOf("a", "c", "b", "z"),
            BrinkShowEpisodeSort.TitleAscending to listOf("b", "c", "a", "z"),
            BrinkShowEpisodeSort.TitleDescending to listOf("a", "b", "c", "z"),
            BrinkShowEpisodeSort.Shortest to listOf("a", "c", "b", "z"),
            BrinkShowEpisodeSort.Longest to listOf("b", "c", "a", "z"),
        )
        for ((sort, ids) in expected) assertEquals(sort.name, ids, page(rows.reversed(), request(sort)).episodes.map { it.id })
    }

    @Test fun equalSortValuesAlwaysTieBreakByStableId() {
        val rows = listOf(episode("b", "SAME", 5, 5), episode("a", "same", 5, 5))
        for (sort in BrinkShowEpisodeSort.entries)
            assertEquals(sort.name, listOf("a", "b"), page(rows, request(sort)).episodes.map { it.id })
    }

    @Test fun groupingPartitionsAllEligibleEpisodesRatherThanFilteringThem() {
        val rows = listOf(episode("a", season = 3), episode("b", season = 1), episode("c"))
        val context = BrinkShowEpisodeQueryContext(completed = setOf("c"), archived = setOf("a", "b", "c"),
            liked = setOf("a", "c"), downloaded = setOf("b"))
        val expected = mapOf(
            BrinkShowEpisodeGrouping.None to listOf<String?>(null),
            BrinkShowEpisodeGrouping.Downloaded to listOf("Downloaded", "Not downloaded"),
            BrinkShowEpisodeGrouping.Unplayed to listOf("Unplayed", "Completed"),
            BrinkShowEpisodeGrouping.Season to listOf("Season 1", "Season 3", "No season"),
            BrinkShowEpisodeGrouping.Liked to listOf("Liked", "Not liked"),
        )
        for ((grouping, labels) in expected) {
            val result = page(rows, request(grouping = grouping, filter = "Archived"), context)
            assertEquals(grouping.name, labels, result.groups.map { it.label })
            assertEquals(3, result.matchingCount)
            assertEquals(setOf("a", "b", "c"), result.groups.flatMap { it.episodes }.map { it.id }.toSet())
        }
    }

    @Test fun largestKnownSeasonStillPrecedesUnknownSeasons() {
        val result = page(listOf(episode("unknown"), episode("largest", season = Int.MAX_VALUE), episode("first", season = 1)), request(grouping = BrinkShowEpisodeGrouping.Season))
        assertEquals(listOf("first", "largest", "unknown"), result.episodes.map { it.id })
    }

    @Test fun completedTabIncludesAutoArchivedCompletionsAndOtherTabsKeepExistingRules() {
        val rows = listOf(episode("new"), episode("started"), episode("done"), episode("hidden"))
        val context = BrinkShowEpisodeQueryContext(completed = setOf("done"), archived = setOf("done", "hidden"),
            liked = setOf("done", "started"), inProgress = setOf("started", "done"))
        assertEquals(listOf("new", "started"), page(rows, context = context).episodes.map { it.id })
        assertEquals(listOf("done"), page(rows, request(filter = "Completed"), context).episodes.map { it.id })
        assertEquals(listOf("started"), page(rows, request(filter = "In progress"), context).episodes.map { it.id })
        assertEquals(listOf("started"), page(rows, request(filter = "Liked"), context).episodes.map { it.id })
        assertEquals(listOf("done", "hidden"), page(rows, request(filter = "Archived"), context).episodes.map { it.id })
    }

    @Test fun laterInputPagesCanSupplyTheEntireFirstOutputPage() {
        val rows = (0 until 300).map { episode("id-$it", date = it + 1L) }
        var calls = 0
        val result = BrinkShowEpisodeQueries.page(request(), context = BrinkShowEpisodeQueryContext(), readPreviewPage = { offset, limit ->
            calls++; loader(rows)(offset, limit)
        })
        assertEquals(3, calls)
        assertEquals((299 downTo 260).map { "id-$it" }, result.episodes.map { it.id })
        assertEquals(300, result.matchingCount)
        assertEquals(40, result.episodes.size)
        assertNotNull(result.nextCursor)
    }

    @Test fun groupedKeysetPaginationHasNoGapsOrDuplicatesAcrossInputPageBoundaries() {
        val rows = (0 until 331).map { episode("id-$it", date = (it * 73 % 331) + 1L, season = (it % 4).takeIf { it > 0 }) }.reversed()
        val request = request(grouping = BrinkShowEpisodeGrouping.Season)
        val expected = rows.sortedWith(compareBy<Episode> { it.seasonNumber ?: Int.MAX_VALUE }.thenByDescending { it.publishedAt }.thenBy { it.id }).map { it.id }
        val actual = ArrayList<String>()
        var cursor: BrinkShowEpisodeCursor? = null
        do {
            val result = BrinkShowEpisodeQueries.page(request, cursor, BrinkShowEpisodeQueryContext(), loader(rows))
            assertTrue(result.episodes.size <= 40)
            assertEquals(331, result.matchingCount)
            actual += result.episodes.map { it.id }
            cursor = result.nextCursor
        } while (cursor != null)
        assertEquals(expected, actual)
        assertEquals(actual.size, actual.distinct().size)
    }

    @Test fun indexedPagesKeepExactGroupedOrderWithoutRescanning() {
        val rows = (0 until 420).map { episode("id-$it", date = (it * 73 % 420) + 1L, season = it % 4 + 1) }
        val request = request(grouping = BrinkShowEpisodeGrouping.Season)
        val context = BrinkShowEpisodeQueryContext(archived = setOf("id-5", "id-103"))
        var checks = 0
        val index = requireNotNull(BrinkShowEpisodeQueries.index(request, rows, context, 11) { checks++ })
        val afterIndexing = checks
        var cursor: BrinkShowEpisodeCursor? = null
        do {
            val fromIndex = index.page(cursor)
            val fromScan = BrinkShowEpisodeQueries.page(request, cursor, context, loader(rows))
            assertEquals(fromScan, fromIndex)
            cursor = fromIndex.nextCursor
        } while (cursor != null)
        assertEquals(afterIndexing, checks)
    }

    @Test fun compactBrowseIndexPreservesKeysAndFiltersAcrossPages() {
        val rows = List(135) { n -> episode("row-$n", title = if (n % 7 == 0) "" else "Title ${n % 5}",
            date = (n % 13).toLong(), duration = (n % 11).toLong(), season = (n % 4).takeIf { it > 0 }) }
        val context = BrinkShowEpisodeQueryContext(completed = setOf("row-3"), archived = setOf("row-4"),
            liked = setOf("row-5", "row-127"), inProgress = setOf("row-6"), downloaded = setOf("row-99"))
        val keys = rows.map { BrinkEpisodeBrowseKey(it.id, it.title, it.publishedAt, it.durationSeconds, it.seasonNumber, it.audio, it.guid) }
        for (sort in BrinkShowEpisodeSort.entries) for (grouping in BrinkShowEpisodeGrouping.entries) {
            for (filter in listOf("Episodes", "All episodes", "In progress", "Liked", "Completed", "Archived")) {
                val request = request(sort, grouping, filter)
                val full = BrinkShowEpisodeQueries.index(request, rows, context, 1) {}
                val compact = BrinkShowEpisodeQueries.browseIndex(request, keys.asSequence(), context, 1) {}
                assertEquals(rows.size, compact.sourceCount)
                assertEquals(full.count, compact.count)
                assertEquals(full.rowCount(minOf(full.count, 40)), compact.rowCount(minOf(compact.count, 40)))
                for (row in 0 until full.rowCount(full.count)) {
                    assertEquals(full.rowKey(row), compact.rowKey(row))
                    assertEquals(full.rowLabel(row), compact.rowLabel(row))
                    full.rowEpisode(row)?.let { assertEquals(it.id, compact.idAt(compact.episodePosition(row))) }
                }
            }
        }
    }

    @Test fun largeShowAppendsWithStableRowsAndOneHeaderPerSeason() {
        val rows = (0 until 15_000).map { n -> episode("episode-$n", date = n + 1L, season = n / 73 + 1) }
        val query = request(grouping = BrinkShowEpisodeGrouping.Season)
        var visits = 0
        val ordered = BrinkShowEpisodeQueries.index(query, rows, BrinkShowEpisodeQueryContext(), 1) { visits++ }
        val checks = visits
        assertEquals(15_000, ordered.count)
        assertEquals(41, ordered.rowCount(40))
        assertEquals(82, ordered.rowCount(80))
        val originalKeys = (0 until ordered.rowCount(40)).map(ordered::rowKey)
        val expandedKeys = (0 until ordered.rowCount(80)).map(ordered::rowKey)
        assertEquals(originalKeys, expandedKeys.take(originalKeys.size))
        assertEquals("Season 1", ordered.rowLabel(0))
        assertEquals("Season 2", ordered.rowLabel(74))
        assertSame(rows[72], ordered.rowEpisode(1))
        assertSame(rows[145], ordered.rowEpisode(75))
        assertEquals(checks, visits)
    }

    @Test fun titleAndDurationKeysetPaginationDoNotDependOnPublisherDateOrder() {
        val rows = (0 until 150).map { episode("id-$it", title = "Title ${it % 9}", date = it + 1L, duration = (it % 11).toLong()) }
        for (sort in listOf(BrinkShowEpisodeSort.TitleAscending, BrinkShowEpisodeSort.TitleDescending, BrinkShowEpisodeSort.Shortest, BrinkShowEpisodeSort.Longest)) {
            val expected = when (sort) {
                BrinkShowEpisodeSort.TitleAscending -> rows.sortedWith(compareBy<Episode> { it.title }.thenBy { it.id })
                BrinkShowEpisodeSort.TitleDescending -> rows.sortedWith(compareByDescending<Episode> { it.title }.thenBy { it.id })
                BrinkShowEpisodeSort.Shortest -> rows.sortedWith(compareBy<Episode> { it.durationSeconds <= 0 }.thenBy { it.durationSeconds }.thenBy { it.id })
                else -> rows.sortedWith(compareBy<Episode> { it.durationSeconds <= 0 }.thenByDescending { it.durationSeconds }.thenBy { it.id })
            }.map { it.id }
            val actual = ArrayList<String>()
            val request = request(sort)
            var cursor: BrinkShowEpisodeCursor? = null
            do {
                val result = BrinkShowEpisodeQueries.page(request, cursor, BrinkShowEpisodeQueryContext(), loader(rows))
                actual += result.episodes.map { it.id }; cursor = result.nextCursor
            } while (cursor != null)
            assertEquals(sort.name, expected, actual)
        }
    }

    @Test fun staleMembershipTokensSettingsAndCatalogueGenerationsAreRejected() {
        val rows = (0 until 50).map { episode("$it") }
        val initial = page(rows).nextCursor!!
        assertTrue(runCatching { BrinkShowEpisodeQueries.page(request(token = "changed-membership"), initial, BrinkShowEpisodeQueryContext(), loader(rows)) }.isFailure)
        assertTrue(runCatching { BrinkShowEpisodeQueries.page(request(BrinkShowEpisodeSort.Oldest), initial, BrinkShowEpisodeQueryContext(), loader(rows)) }.isFailure)
        assertTrue(runCatching { BrinkShowEpisodeQueries.page(request(), initial, BrinkShowEpisodeQueryContext(), loader(rows, 12)) }.isFailure)
        val many = (0 until 200).map { episode("$it") }
        assertTrue(runCatching { BrinkShowEpisodeQueries.page(request(), context = BrinkShowEpisodeQueryContext(), readPreviewPage = { offset, limit -> loader(many, if (offset == 0) 11 else 12)(offset, limit) }) }.isFailure)
    }

    @Test fun cancellationInterruptsPreviewScanAndComparisons() {
        val rows = (0 until 200).map { episode("$it") }
        var checks = 0
        try {
            BrinkShowEpisodeQueries.page(request(), context = BrinkShowEpisodeQueryContext(), readPreviewPage = loader(rows), checkActive = {
                if (++checks == 30) throw CancellationException()
            })
            fail("Expected cancellation")
        } catch (_: CancellationException) { assertEquals(30, checks) }
    }

    @Test fun richBodiesAndNonAdvancingLoadersAreRejected() {
        assertTrue(runCatching { page(listOf(episode("rich").copy(detailsLoaded = true, notesHtml = "Rich notes"))) }.isFailure)
        assertTrue(runCatching { BrinkShowEpisodeQueries.page(request(), context = BrinkShowEpisodeQueryContext(), readPreviewPage = { _, _ -> BrinkEpisodePreviewPage(emptyList(), 0, 5, 11) }) }.isFailure)
        val empty = page(emptyList())
        assertTrue(empty.episodes.isEmpty()); assertNull(empty.nextCursor); assertEquals(0, empty.matchingCount)
    }
}
