package club.cred.brink

import club.cred.brink.BrinkDuplicateFollowMerge.Decision
import club.cred.brink.BrinkDuplicateFollowMerge.EpisodeKey
import club.cred.brink.BrinkDuplicateFollowMerge.KeptEpisodes
import club.cred.brink.BrinkDuplicateFollowMerge.Match
import club.cred.brink.BrinkDuplicateFollowMerge.Tier
import club.cred.brink.BrinkFeedIdentity.DuplicateFollow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkDuplicateFollowMergeTest {
    private val https = "https://api.substack.com/feed/podcast/10845.rss"
    private val http = "http://API.substack.com/feed/podcast/10845.rss/"

    /** Episode IDs the way the feed parser mints them: a hash of the show's feed spelling and the guid. */
    private fun id(feed: String, guid: String) = BrinkFeedParser.stableId("$feed|$guid")
    private fun key(id: String, guid: String = "", audio: String = "", title: String = "", at: Long = 0) = EpisodeKey(id, guid, audio, title, at)
    private fun kept(vararg episodes: EpisodeKey) = KeptEpisodes().apply { episodes.forEach(::add) }
    private fun merge(decision: Decision) = (decision as Decision.Merge).plan
    private fun show(id: String, feed: String, artwork: String = "") =
        Show(id, "Lenny's Podcast", "Lenny", "Business", if (artwork.isEmpty()) "" else "About",
            R.drawable.brink_podcast_placeholder, emptyList(), feed, artwork)

    @Test fun aKeeperThatLagsTheFeedIsRefreshedBeforeTheMergeGivesUp() {
        // The dropped copy was refreshed later and has a newer episode the listener already played.
        val newest = key(id(http, "g374"), guid = "g374")
        val stale = kept(key(id(https, "g1"), guid = "g1"))
        val first = BrinkDuplicateFollowMerge.decide("itunes-1", mapOf("feed-z" to listOf(newest)), stale)
        assertEquals(Decision.LeaveAlone(newest.id, Match.Missing), first)
        assertTrue(BrinkDuplicateFollowMerge.refreshKeeperFirst(first))
        // After the keeper's feed is fetched again it has that episode, and the feed merges.
        stale.add(key(id(https, "g374"), guid = "g374"))
        val second = BrinkDuplicateFollowMerge.decide("itunes-1", mapOf("feed-z" to listOf(newest)), stale)
        assertEquals(mapOf(newest.id to id(https, "g374")), merge(second).moves)
        assertTrue(!BrinkDuplicateFollowMerge.refreshKeeperFirst(second))
        // Ambiguity is the feed's own data and a missing record waits for the save: neither fetches.
        assertTrue(!BrinkDuplicateFollowMerge.refreshKeeperFirst(Decision.LeaveAlone("x", Match.Ambiguous)))
        assertTrue(!BrinkDuplicateFollowMerge.refreshKeeperFirst(null))
    }

    @Test fun differentlySpelledFeedsAreOneFeedWithDifferentEpisodeIds() {
        val bare = show("feed-z", http)
        val full = show("itunes-1", https, artwork = "https://img/a.jpg")
        val merges = BrinkFeedIdentity.duplicateFollows(listOf(bare, full), setOf("feed-z", "itunes-1")) { false }
        // The smallest ID is kept, whatever artwork each copy's header has.
        assertEquals(listOf(DuplicateFollow("feed-z", listOf("itunes-1"))), merges)
        // The same publisher episode has two IDs, which is why the old shared-ID check never merged Lenny's Podcast.
        assertTrue(id(https, "g1") != id(http, "g1"))
        val plan = merge(BrinkDuplicateFollowMerge.decide("itunes-1",
            mapOf("feed-z" to listOf(key(id(http, "g1"), guid = "g1"))), kept(key(id(https, "g1"), guid = "g1"))))
        assertEquals(mapOf(id(http, "g1") to id(https, "g1")), plan.moves)
        assertEquals(listOf("feed-z"), plan.drop)
    }

    @Test fun guidWinsOverAudioAndTitle() {
        val index = kept(key("k1", guid = "g1", audio = "https://cdn/one.mp3", title = "One", at = 10),
            key("k2", guid = "g2", audio = "https://cdn/two.mp3", title = "Two", at = 20))
        // The guid names k1 even though the audio and title point at k2 (a publisher re-used a file).
        assertEquals(Match.Found("k1", Tier.Guid), index.match(key("d", guid = " g1 ", audio = "https://cdn/two.mp3", title = "Two", at = 20)))
        assertEquals(Match.Found("k2", Tier.SameId), index.match(key("k2")))
    }

    @Test fun audioUrlIsTheFallbackSpelledLikeFeeds() {
        val index = kept(key("k1", guid = "g1", audio = "https://cdn.example.com/ep/1.mp3?id=7"))
        // No guid, or a guid the kept copy doesn't have: the enclosure decides, ignoring http/https and host case.
        assertEquals(Match.Found("k1", Tier.Audio), index.match(key("d1", audio = "http://CDN.example.com/ep/1.mp3?id=7")))
        assertEquals(Match.Found("k1", Tier.Audio), index.match(key("d2", guid = "other", audio = "https://cdn.example.com:443/ep/1.mp3?id=7")))
        // A different query is a different file.
        assertEquals(Match.Missing, index.match(key("d3", audio = "https://cdn.example.com/ep/1.mp3?id=8")))
    }

    @Test fun titleAndDateOnlyAsALastResortAndOnlyWhenUnambiguous() {
        val index = kept(key("k1", title = "Episode  One", at = 1_000), key("k2", title = "Two", at = 2_000),
            key("k3", title = "Two", at = 2_000))
        assertEquals(Match.Found("k1", Tier.TitleAndDate), index.match(key("d1", title = "episode one", at = 1_000)))
        assertEquals(Match.Missing, index.match(key("d1", title = "Episode One", at = 1_001)))
        assertEquals(Match.Missing, index.match(key("d1", title = "Episode One")))
        assertEquals(Match.Missing, index.match(key("d1", title = "Untitled episode", at = 1_000)))
        assertEquals(Match.Ambiguous, index.match(key("d2", title = "Two", at = 2_000)))
        // Two stateful episodes of one copy landing on one kept episode by title alone: leave the feed.
        val decision = BrinkDuplicateFollowMerge.decide("keep",
            mapOf("drop" to listOf(key("d1", title = "Episode One", at = 1_000), key("d9", title = "episode one", at = 1_000))), index)
        assertEquals(Decision.LeaveAlone("d9", Match.Ambiguous), decision)
    }

    @Test fun oneEpisodeSavedTwiceOnTheKeptCopyIsNotAmbiguous() {
        // Lenny's Podcast: the kept copy held one publisher episode under two IDs with the same guid, audio and title.
        val audio = "https://pscrb.fm/rss/p/api.substack.com/feed/podcast/224503136/a.mp3"
        fun copy(id: String) = key(id, guid = "substack:post:224503136", audio = audio, title = "First principles", at = 1_000)
        val index = kept(copy("k-old"), copy("k-new"), key("k3", guid = "g3", audio = "https://cdn/3.mp3"))
        // The smallest ID takes the state, so every phone picks the same row.
        assertEquals(Match.Found("k-new", Tier.Guid), index.match(copy("d1")))
        assertEquals(mapOf("d1" to "k-new"), merge(BrinkDuplicateFollowMerge.decide("keep", mapOf("drop" to listOf(copy("d1"))), index)).moves)
        // A reused guid on two different episodes (different audio) is still a collision.
        val reused = kept(key("k1", guid = "g1", audio = "https://cdn/1.mp3"), key("k2", guid = "g1", audio = "https://cdn/2.mp3"))
        assertEquals(Match.Ambiguous, reused.match(key("d1", guid = "g1", audio = "https://cdn/9.mp3")))
    }

    @Test fun anAmbiguousOrMissingMatchLeavesTheWholeFeedAlone() {
        val index = kept(key("k1", guid = "g1"), key("k2", guid = "g1"), key("k3", guid = "g3"))
        assertEquals(Match.Ambiguous, index.match(key("d1", guid = "g1")))
        val ambiguous = BrinkDuplicateFollowMerge.decide("keep",
            mapOf("drop" to listOf(key("d3", guid = "g3"), key("d1", guid = "g1"))), index)
        assertEquals(Decision.LeaveAlone("d1", Match.Ambiguous), ambiguous)
        val missing = BrinkDuplicateFollowMerge.decide("keep", mapOf("drop" to listOf(key("d4", guid = "g4"))), index)
        assertEquals(Decision.LeaveAlone("d4", Match.Missing), missing)
        // A feed whose dropped copies hold no state merges with nothing to move.
        assertEquals(emptyMap<String, String>(), merge(BrinkDuplicateFollowMerge.decide("keep", mapOf("drop" to emptyList()), index)).moves)
    }

    @Test fun stateOnSeveralCopiesLandsOnTheKeptEpisode() {
        val index = kept(key("k1", guid = "g1"), key("k2", guid = "g2"))
        val plan = merge(BrinkDuplicateFollowMerge.decide("keep", mapOf(
            "a" to listOf(key("a1", guid = "g1"), key("k2", guid = "g2")),
            "b" to listOf(key("b1", guid = "g1"), key("b2", audio = "", guid = "g2"))), index))
        assertEquals(mapOf("a1" to "k1", "b1" to "k1", "b2" to "k2"), plan.moves)
        assertEquals(setOf("k2"), plan.shared)
        assertEquals(setOf("k1", "x"), BrinkDuplicateFollowMerge.moveIds(setOf("a1", "b1", "x"), plan.moves))

        val snapshot = ListeningSnapshot(
            history = listOf(ListeningEntry("b1", 9_000, 60_000, 300), ListeningEntry("k1", 1_000, 10_000, 200),
                ListeningEntry("a1", 5_000, 30_000, 100)),
            completed = setOf("a1", "b2"), totalMs = 100_000)
        val moved = BrinkDuplicateFollowMerge.moveProgress(snapshot, plan.moves)
        // The most recent position wins and every copy's listening time is kept.
        assertEquals(ListeningEntry("k1", 9_000, 100_000, 300), moved.resumes["k1"])
        assertEquals(listOf("k1"), moved.history.map { it.episodeId })
        assertEquals(moved.resumes["k1"], moved.history.single())
        assertEquals(setOf("k1", "k2"), moved.completed)
        assertEquals(100_000, moved.totalMs)
        // Idempotent: a retry or a second phone making the same move changes nothing.
        assertSame(moved, BrinkDuplicateFollowMerge.moveProgress(moved, plan.moves))
    }

    @Test fun upNextKeepsItsOrderAndNeverListsTheCurrentEpisode() {
        val moves = mapOf("d1" to "k1", "d2" to "k2", "d3" to "k3")
        assertEquals(listOf("x", "k1", "k2", "y"), BrinkDuplicateFollowMerge.moveQueue(listOf("x", "d1", "k1", "d2", "y", "k2"), null, moves))
        assertEquals(listOf("k1", "y"), BrinkDuplicateFollowMerge.moveQueue(listOf("d3", "d1", "y"), "k3", moves))
        val untouched = listOf("x", "y")
        assertSame(untouched, BrinkDuplicateFollowMerge.moveQueue(untouched, null, moves))
        assertEquals(listOf("k3", "k1"), BrinkDuplicateFollowMerge.moveOrdered(listOf("k3", "d3", "d1"), moves))
    }

    @Test fun bookmarksMoveWithTheirNotesAndNeverCollapseDifferentNotes() {
        val rows = listOf(Bookmark("k1", 5_000, "kept note"), Bookmark("d1", 5_000, "dropped note"),
            Bookmark("d1", 7_000, "same"), Bookmark("k1", 7_000, "same"), Bookmark("other", 1, "x"))
        val plan = BrinkDuplicateFollowMerge.moveBookmarks(rows, mapOf("d1" to "k1"))!!
        assertEquals(listOf(Bookmark("k1", 5_000, "kept note"), Bookmark("k1", 5_001, "dropped note"),
            Bookmark("k1", 7_000, "same"), Bookmark("other", 1, "x")), plan.rows)
        // Folder memberships follow each moved bookmark, including onto an identical kept one.
        assertEquals(listOf(BrinkDuplicateFollowMerge.BookmarkMove(Bookmark("d1", 5_000, "dropped note"), Bookmark("k1", 5_001, "dropped note")),
            BrinkDuplicateFollowMerge.BookmarkMove(Bookmark("d1", 7_000, "same"), Bookmark("k1", 7_000, "same"))), plan.moved)
        assertNull(BrinkDuplicateFollowMerge.moveBookmarks(plan.rows, mapOf("d1" to "k1")))
    }

    @Test fun archiveTakesTheLaterDecision() {
        val kept = BrinkArchiveEntry("k1", archived = false, seen = 50, played = 70, interaction = 10)
        val dropped = BrinkArchiveEntry("d1", archived = true, seen = 20, downloaded = 90, interaction = 30)
        assertEquals(BrinkArchiveEntry("k1", archived = true, seen = 20, played = 70, downloaded = 90, interaction = 30),
            BrinkDuplicateFollowMerge.mergeArchive(kept, dropped, "k1"))
        assertEquals(dropped.copy(id = "k1"), BrinkDuplicateFollowMerge.mergeArchive(null, dropped, "k1"))
        val explicitKeep = kept.copy(excludeLimit = true, interaction = 40)
        assertTrue(BrinkDuplicateFollowMerge.mergeArchive(explicitKeep, dropped, "k1").let { !it.archived && it.excludeLimit })
    }

    @Test fun followEditMovesTheDateAndOrderAndNeverDropsTheLastCopy() {
        val merge = DuplicateFollow("keep", listOf("a", "b"))
        val edit = BrinkDuplicateFollowMerge.followEdit(setOf("keep", "a", "b", "other"),
            mapOf("keep" to 300, "a" to 100, "b" to 200), listOf("other", "b", "a"), listOf(merge))
        assertEquals(setOf("keep", "other"), edit.followed)
        assertEquals(mapOf("keep" to 100L), edit.followedAt)
        assertEquals(listOf("other", "keep"), edit.order)
        // The keeper was unfollowed while the merge was planned: dropping its copies would leave the feed unfollowed.
        val unchanged = BrinkDuplicateFollowMerge.followEdit(setOf("a", "b"), emptyMap(), emptyList(), listOf(merge))
        assertEquals(setOf("a", "b"), unchanged.followed)
    }

    @Test fun twoPhonesKeepingDifferentCopiesNeverUnfollowTheFeed() {
        val feeds = mapOf("x" to "lenny", "y" to "lenny", "z" to "lenny", "o" to "other")
        val identity = { id: String -> feeds[id] }
        // Phone A kept X, phone B kept Y; the set merge took both removals.
        assertEquals(setOf("x", "y", "o"), BrinkDuplicateFollowMerge.guardFollowed(setOf("x", "o"), setOf("y", "o"), setOf("o"), identity))
        // One phone unfollowed the feed outright: that is a real unfollow.
        assertEquals(setOf("o"), BrinkDuplicateFollowMerge.guardFollowed(setOf("o"), setOf("y", "o"), setOf("o"), identity))
        // Still followed under some copy: nothing to add.
        assertEquals(setOf("z", "o"), BrinkDuplicateFollowMerge.guardFollowed(setOf("x", "o"), setOf("y", "o"), setOf("z", "o"), identity))
    }

    @Test fun theSyncMergeKeepsAFeedBothPhonesStillFollow() {
        fun document(vararg followed: String) = JSONObject().put("followed", JSONArray(followed.toList())).put("queue", JSONArray())
        val base = document("x", "y", "o")
        val phoneA = document("x", "o")
        val phoneB = document("y", "o")
        val feeds = mapOf("x" to "lenny", "y" to "lenny", "o" to "other")
        val unguarded = BrinkCloudLibraryMerge.metadata(base, phoneA, phoneB).getJSONArray("followed")
        assertEquals(setOf("o"), List(unguarded.length(), unguarded::getString).toSet())
        val guarded = BrinkCloudLibraryMerge.metadata(base, phoneA, phoneB) { feeds[it] }.getJSONArray("followed")
        assertEquals(setOf("x", "y", "o"), List(guarded.length(), guarded::getString).toSet())
        // The merged version then has the feed followed twice, and each phone's next cleanup picks the same keeper.
        val shows = listOf(show("x", https, artwork = "https://img/a.jpg"), show("y", http))
        assertEquals(listOf(DuplicateFollow("x", listOf("y"))), BrinkFeedIdentity.duplicateFollows(shows, setOf("x", "y")) { false })
        assertEquals(listOf(DuplicateFollow("x", listOf("y"))), BrinkFeedIdentity.duplicateFollows(shows.reversed(), setOf("y", "x")) { false })
    }
}
