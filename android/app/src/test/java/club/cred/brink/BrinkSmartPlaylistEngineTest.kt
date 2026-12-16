package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkSmartPlaylistEngineTest {
    private val now = 40L * 86_400_000
    private fun episode(id: String, show: String = "show", duration: Long = 1800, published: Long = now - 1000) =
        Episode(id, show, id, show, "", "https://example.com/$id.mp3", duration, "", 0, publishedAt = published, detailsLoaded = false)
    private fun context(followed: Set<String> = setOf("show"), folders: List<BrinkFolder> = emptyList(),
        completed: Set<String> = emptySet(), inProgress: Set<String> = emptySet(), downloaded: Set<String> = emptySet(), liked: Set<String> = emptySet()) =
        BrinkSmartPlaylistContext(followed, folders, completed, inProgress, downloaded, liked, now)
    private fun query(values: List<Episode>, rules: BrinkSmartRules = BrinkSmartRules(), ctx: BrinkSmartPlaylistContext = context(), limit: Int = 50) =
        BrinkSmartPlaylistEngine.evaluate(values.asSequence(), rules, ctx, limit)

    @Test fun onlyFollowedShowsContributeAndExplicitScopeIntersectsFolder() {
        val entries = listOf(episode("a", "a"), episode("b", "b"), episode("c", "c"))
        val ctx = context(setOf("a", "b"), listOf(BrinkFolder("folder", "Folder", listOf("b", "c"))))
        assertEquals(listOf("a", "b"), query(entries, ctx = ctx).ids)
        assertEquals(listOf("b"), query(entries, BrinkSmartRules(showIds = setOf("b", "c"), folderId = "folder"), ctx).ids)
        assertTrue(query(entries, BrinkSmartRules(showIds = setOf("a"), folderId = "folder"), ctx).ids.isEmpty())
    }
    @Test fun missingFolderFailsClosedWithoutEvenScanningCatalog() {
        var visited = 0
        val source = sequence { visited++; yield(episode("a")) }
        assertTrue(BrinkSmartPlaylistEngine.evaluate(source, BrinkSmartRules(folderId = "missing"), context()).ids.isEmpty())
        assertEquals(0, visited)
    }
    @Test fun stateDownloadLikeDateAndDurationRulesAreConjunctive() {
        val entries = listOf(episode("pass"), episode("played"), episode("not-downloaded"), episode("not-liked"),
            episode("old", published = now - 8L * 86_400_000), episode("long", duration = 4000), episode("future", published = now + 1000))
        val ctx = context(completed = setOf("played"), downloaded = entries.map { it.id }.toSet() - "not-downloaded", liked = entries.map { it.id }.toSet() - "not-liked")
        val rule = BrinkSmartRules(status = BrinkSmartStatus.Unplayed, downloaded = BrinkSmartDownload.Downloaded,
            likedOnly = true, maxDurationSec = 3600, releasedWithinDays = 7)
        assertEquals(listOf("pass"), query(entries, rule, ctx).ids)
    }
    @Test fun completedWinsOverOldResumeAndUnplayedExcludesInProgress() {
        val entries = listOf(episode("complete"), episode("progress"), episode("new"))
        val ctx = context(completed = setOf("complete"), inProgress = setOf("complete", "progress"))
        assertEquals(listOf("complete"), query(entries, BrinkSmartRules(status = BrinkSmartStatus.Completed), ctx).ids)
        assertEquals(listOf("progress"), query(entries, BrinkSmartRules(status = BrinkSmartStatus.InProgress), ctx).ids)
        assertEquals(listOf("new"), query(entries, BrinkSmartRules(status = BrinkSmartStatus.Unplayed), ctx).ids)
    }
    @Test fun downloadedMembershipUsesOnlyCallerSuccessfulIds() {
        val entries = listOf(episode("saved"), episode("pending"), episode("failed"))
        val ctx = context(downloaded = setOf("saved"))
        assertEquals(listOf("saved"), query(entries, BrinkSmartRules(downloaded = BrinkSmartDownload.Downloaded), ctx).ids)
        assertEquals(listOf("failed", "pending"), query(entries, BrinkSmartRules(downloaded = BrinkSmartDownload.NotDownloaded), ctx).ids)
    }
    @Test fun genresAndUnfinishedScopeTheRankedEpisodeLimit() {
        val episodes = (1..20).map { episode("match-$it", "a", published = it.toLong()) } +
            listOf(episode("in-progress", "b", published = 25), episode("completed", "a", published = 26),
                episode("other-genre", "c", published = 27), episode("unfollowed", "d", published = 28))
        val genres = mapOf("a" to setOf("history"), "b" to setOf("news"), "c" to setOf("comedy"), "d" to setOf("history"))
        val ctx = context(followed = setOf("a", "b", "c"), completed = setOf("completed"), inProgress = setOf("in-progress"))
            .copy(genresForShow = { genres[it].orEmpty() })
        val rules = BrinkSmartRules(genres = setOf(" History ", "NEWS"), status = BrinkSmartStatus.Unfinished, resultLimit = 10)
        val saved = BrinkSmartPlaylist("id", "History and news", rules)

        assertEquals(saved, BrinkSmartPlaylistCodec.decode(BrinkSmartPlaylistCodec.encode(saved)))
        val expected = listOf("in-progress") + (20 downTo 12).map { "match-$it" }
        assertEquals(expected, query(episodes, rules, ctx).ids)
        assertEquals(10, query(episodes, rules, ctx, limit = 4).totalCount)
        assertEquals(expected.take(4), query(episodes, rules, ctx, limit = 4).ids)
        assertEquals(expected, BrinkSmartPlaylistEngine.top(episodes.asSequence(), mapOf("id" to rules), ctx, 50)
            .getValue("id").map { it.id })
        assertTrue(BrinkSmartPlaylistEngine.contains(episodes.first { it.id == "match-12" }, rules, ctx) { episodes.asSequence() })
        assertFalse(BrinkSmartPlaylistEngine.contains(episodes.first { it.id == "match-11" }, rules, ctx) { episodes.asSequence() })
        assertFalse(BrinkSmartPlaylistEngine.contains(episodes.first { it.id == "other-genre" }, rules, ctx) {
            error("Out-of-scope episodes do not need a catalog scan")
        })
    }
    @Test fun durationIsInclusiveAndUnknownDurationsDoNotPretendToBeShortEpisodes() {
        val entries = listOf(episode("min", duration = 600), episode("max", duration = 1200), episode("below", duration = 599),
            episode("above", duration = 1201), episode("unknown", duration = 0))
        assertEquals(listOf("max", "min"), query(entries, BrinkSmartRules(minDurationSec = 600, maxDurationSec = 1200)).ids)
        assertEquals(5, query(entries).totalCount)
    }
    @Test fun relativeDateUsesInjectedClockWithStrictCutoffAndExcludesUnknownOrFuture() {
        val entries = listOf(episode("at-cutoff", published = now - 86_400_000), episode("inside", published = now - 86_399_999),
            episode("at-now", published = now), episode("future", published = now + 1), episode("unknown", published = 0))
        assertEquals(listOf("at-now", "inside"), query(entries, BrinkSmartRules(releasedWithinDays = 1)).ids)
    }
    @Test fun allSortsHaveStableIdentityTieBreakAndUnknownMetadataLast() {
        val entries = listOf(episode("z", duration = 900, published = 900), episode("a", duration = 900, published = 900),
            episode("low", duration = 100, published = 100), episode("unknown", duration = 0, published = 0))
        assertEquals(listOf("a", "z", "low", "unknown"), query(entries).ids)
        assertEquals(listOf("low", "a", "z", "unknown"), query(entries, BrinkSmartRules(sort = BrinkSmartSort.Oldest)).ids)
        assertEquals(listOf("low", "a", "z", "unknown"), query(entries, BrinkSmartRules(sort = BrinkSmartSort.Shortest)).ids)
        assertEquals(listOf("a", "z", "low", "unknown"), query(entries, BrinkSmartRules(sort = BrinkSmartSort.Longest)).ids)
    }
    @Test fun topKMatchesFullOrderingPrefixesButRetainsOnlyRequestedPreviewReferences() {
        val source = (0 until 10_000).map { episode("episode-$it", published = it.toLong()) }
        val expected = source.sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }).take(100)
        val first = query(source, limit = 50)
        val second = query(source, limit = 100)
        assertEquals(10_000, first.totalCount)
        assertEquals(expected.take(50).map { it.id }, first.ids)
        assertEquals(expected.map { it.id }, second.ids)
        assertSame(expected.first(), second.episodes.first())
    }
    @Test fun largeGeneratedCatalogHasBoundedOutputAndCanBeCancelledDuringScan() {
        var visited = 0
        val source = (0 until 100_000).asSequence().map { visited++; episode("episode-$it", published = it.toLong()) }
        val result = BrinkSmartPlaylistEngine.evaluate(source, BrinkSmartRules(), context(), Int.MAX_VALUE)
        assertEquals(100_000, visited)
        assertEquals(100_000, result.totalCount)
        assertEquals(1000, result.ids.size)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            BrinkSmartPlaylistEngine.evaluate(source, BrinkSmartRules(), context(), 50) {
                if (++checks > 4) throw CancellationException("route changed")
            }
        }
        assertTrue(checks < 10)
    }
    @Test fun codecRoundTripKeepsEveryRuleAndRejectsMalformedOrUnknownReferences() {
        val value = BrinkSmartPlaylist("smart", "My playlist", BrinkSmartRules(setOf("show"), "folder", BrinkSmartStatus.InProgress,
            BrinkSmartDownload.NotDownloaded, true, 600, 1800, 14, BrinkSmartSort.Shortest))
        assertEquals(value, BrinkSmartPlaylistCodec.decode(BrinkSmartPlaylistCodec.encode(value)))
        BrinkSmartPlaylistCodec.validateRefs(value, { it == "show" }, setOf("folder"))
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylistCodec.validateRefs(value, { false }, setOf("folder")) }
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylistCodec.validateRefs(value, { true }, emptySet()) }
        val invalid = BrinkSmartPlaylistCodec.encode(value)
        invalid.getJSONObject("rules").put("minDurationSec", 1.5)
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylistCodec.decode(invalid) }
        val duplicate = BrinkSmartPlaylistCodec.encode(value)
        duplicate.getJSONObject("rules").put("showIds", JSONArray(listOf("show", "show")))
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylistCodec.decode(duplicate) }
    }
    @Test fun invalidRangesAndReleaseWindowsFailValidation() {
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartRules(minDurationSec = 1200, maxDurationSec = 600).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartRules(releasedWithinDays = 0).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartPlaylist("id", " ").validated() }
    }
}
