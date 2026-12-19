package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkLinkedLibraryTest {
    private lateinit var context: Context
    private val feed = "https://feeds.example.invalid/a"
    private val audio = "https://audio.example.invalid/Ep.mp3"
    private val time = "2026-11-25T10:11:12.000Z"

    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        BrinkRepository(context).cachedHeaders()
    }

    @After fun finish() { BrinkStorage.closeForTests() }

    private fun <T> pass(scope: String = "shared", block: BrinkLinkedLibrary.Pass.() -> T): T =
        BrinkStorage.linkedLibrary(context) { BrinkLinkedLibrary.Pass(context, it, scope).block() }

    private fun change(kind: String, id: String, operation: String, revision: String, payload: JSONObject, date: String = time) =
        JSONObject().put("entityType", kind).put("entityID", id).put("mutationID", revision)
            .put("operation", operation).put("deviceID", "iphone").put("clientModifiedAt", date).put("payload", payload)

    private fun page(cursor: Int, vararg rows: JSONObject) =
        JSONObject().put("cursor", cursor).put("changes", JSONArray(rows.toList()))

    @Test fun googleOnlyQueueMergesOfflineRemovalAndConcurrentWatchAdditionWithoutDrive() {
        val scope = "google:account"
        val store = BrinkPlaybackStore(context)
        fun row(url: String, rev: String): JSONObject {
            val key = BrinkQueueDelta.key(url)
            val wire = JSONObject().put("audioURL", url).put("title", rev).put("feedURL", feed).put("podcastTitle", "Show")
            return change("queue", "item:$key", "upsert", rev, BrinkQueueDelta.edit(key, "last", wire))
        }
        pass(scope) {
            apply(page(1, row(audio, "watch")), JSONArray())
            val initial = requireNotNull(pendingQueue())
            store.save(PlaybackSnapshot(queue = initial.episodes))
            didApplyQueue(initial.revision)
            capture(queueOnly = true)
            assertEquals(0, pending().length())
            store.detachedQueue(emptyList())
            capture(queueOnly = true)
        }
        val sent = pass(scope) { pending() }
        val removal = sent.getJSONObject(0)
        assertEquals("remove", removal.getJSONObject("payload").getString("after"))
        pass(scope) {
            capture(queueOnly = true)
            assertEquals(sent.toString(), pending().toString())
            val echo = change("queue", removal.getString("entityID"), "upsert", removal.getString("id"), removal.getJSONObject("payload"))
            apply(page(3, row(audio + "2", "other"), echo), sent)
            val result = requireNotNull(pendingQueue())
            assertEquals(audio + "2", BrinkCatalogStore.preview(context, result.episodes.single())?.audio)
            assertEquals(0, pending().length())
        }
    }

    @Test fun initialGoogleQueueSendsPublicItemsOnceAndReordersWithoutSendingMetadata() {
        val scope = "google:account"
        val store = BrinkPlaybackStore(context)
        fun episode(id: String, url: String) = Episode(id, "show", id, "Show", "", url, 60, "",
            R.drawable.brink_podcast_placeholder, feedUrl = feed)
        val items = listOf(episode("a", audio), episode("b", audio + "2"), episode("private", audio + "?token=secret"))
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.brink_podcast_placeholder, items, feed)))
        store.save(PlaybackSnapshot(queue = items.map { it.id }))
        pass(scope) {
            capture(queueOnly = true)
            val sent = pending()
            assertEquals(2, sent.length())
            assertFalse(sent.toString().contains("secret"))
            val rows = List(2) { i -> sent.getJSONObject(i).let {
                change("queue", it.getString("entityID"), "upsert", it.getString("id"), it.getJSONObject("payload"))
            } }
            apply(page(2, *rows.toTypedArray()), sent)
            val queue = requireNotNull(pendingQueue())
            assertEquals(listOf("a", "b"), queue.episodes)
            didApplyQueue(queue.revision)
            capture(queueOnly = true)
            assertEquals(0, pending().length())
            store.detachedQueue(listOf("b", "a", "private"))
            capture(queueOnly = true)
            assertEquals(1, pending().length())
            assertFalse(pending().toString().contains("audioURL"))
        }
    }

    @Test fun queueDiffPreservesOtherDevicesAdditionsAndNeverMovesADeletedEpisodeBack() {
        val original = listOf("a", "b", "c")
        val local = listOf("c", "a", "d")
        val server = mutableListOf("a", "b", "other")
        val replay = original.toMutableList()
        BrinkQueueDelta.diff(original, local) { id, after, add ->
            val edit = BrinkQueueDelta.edit(id, after, if (add) JSONObject() else null)
            BrinkQueueDelta.apply(server, edit)
            BrinkQueueDelta.apply(replay, edit)
        }
        assertEquals(local, replay)
        assertEquals(listOf("a", "other", "d"), server)
    }

    @Test fun followsUseDurableCursorAndLocalUnfollowIsRetriedWithTheSameIdentity() {
        val follow = JSONObject().put("kind", "follow").put("feedURL", feed).put("title", "A Show")
        pass { apply(page(1, change("follow", feed, "upsert", "remote-follow", follow)), JSONArray()) }
        val prefs = BrinkStorage.preferences(context, "brink-native")
        val id = prefs.getStringSet("followed", emptySet()).orEmpty().single()
        assertEquals("A Show", BrinkCatalogStore.header(context, id).getString("title"))
        assertEquals(1L, pass { cursor() })
        assertEquals(0L, pass(scope = "other-user") { cursor() })
        pass { capture(); assertEquals(0, pending().length()) }
        prefs.edit().putStringSet("followed", emptySet()).commit()
        val deletion = pass { capture(); pending().getJSONObject(0) }
        assertEquals("delete", deletion.getString("operation"))
        BrinkStorage.closeForTests()
        assertEquals(deletion.getString("id"), pass { pending().getJSONObject(0).getString("id") })
        pass { apply(page(2), JSONArray().put(deletion)); assertEquals(0, pending().length()) }
    }

    @Test fun aSentChangeCarriesWhenItWasMadeAndAnAppliedOneKeepsTheOtherPhonesTime() {
        val follow = JSONObject().put("kind", "follow").put("feedURL", feed).put("title", "A Show")
        pass { apply(page(1, change("follow", feed, "upsert", "remote-follow", follow)), JSONArray()) }
        // Applying another phone's follow is not an edit made now on this phone.
        assertEquals(Instant.parse(time).toEpochMilli(), BrinkStorage.syncEditTimes(context).getLong("followed"))
        val prefs = BrinkStorage.preferences(context, "brink-native")
        val before = System.currentTimeMillis()
        prefs.edit().putStringSet("followed", emptySet()).commit()
        val edited = BrinkStorage.syncEditTimes(context).getLong("followed")
        assertTrue(edited >= before)
        Thread.sleep(25)
        // Sent later, as when this phone comes back online, the unfollow still carries the moment it was made.
        val deletion = pass { capture(); pending().getJSONObject(0) }
        assertEquals("delete", deletion.getString("operation"))
        assertEquals(edited, Instant.parse(deletion.getString("clientModifiedAt")).toEpochMilli())
    }

    @Test fun droppingOneSpellingOfAFeedStillFollowedSendsNoUnfollow() {
        // One feed saved with and without its default port, both followed: two shared items, since the wire key keeps
        // that spelling while feed identity does not.
        fun show(id: String, url: String) = Show(id, "Lenny's Podcast", "Lenny", "Business", "", R.drawable.brink_podcast_placeholder, emptyList(), url)
        BrinkCatalogStore.save(context, listOf(show("x", "https://feeds.example.invalid/lenny"), show("y", "http://feeds.example.invalid:443/lenny")))
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putStringSet("followed", setOf("x", "y")).commit()
        pass { capture(); apply(page(1), pending()) }
        // The duplicate cleanup (or the listener) drops y while x still follows the feed. A delete for y's spelling would
        // reach phones that match both spellings to one copy and unfollow the feed there.
        prefs.edit().putStringSet("followed", setOf("x")).commit()
        assertEquals(0, pass { capture(); pending().length() })
        // Unfollowing the feed itself still reaches every phone, under both spellings.
        prefs.edit().putStringSet("followed", emptySet()).commit()
        val deletes = pass { capture(); pending() }
        assertEquals(2, deletes.length())
        assertTrue((0 until deletes.length()).all { deletes.getJSONObject(it).getString("operation") == "delete" })
    }

    @Test fun driveFreeOwnershipRejectsAnotherAccountEvenAfterRestart() {
        pass { BrinkLinkedLibrary.requireLocalOwner(context, "google-owner") }
        BrinkStorage.closeForTests()
        pass { BrinkLinkedLibrary.requireLocalOwner(context, "google-owner") }
        assertTrue(runCatching { pass { BrinkLinkedLibrary.requireLocalOwner(context, "other-owner") } }.isFailure)
    }

    @Test fun syncExcludesLocalMemberFeedsAndIgnoresLegacyRemoteMemberRows() {
        val privateFeed = "$feed?token=member-fixture"
        val privateAudio = "$audio?subscriber=member-fixture"
        val localId = "private-follow"
        val episode = Episode("private-item", localId, "Member episode", "Member show", "", privateAudio, 100,
            "", R.drawable.brink_podcast_placeholder, feedUrl = privateFeed)
        BrinkCatalogStore.upsertShow(context, Show(localId, "Member show", "", "Podcasts", "",
            R.drawable.brink_podcast_placeholder, listOf(episode), feedUrl = privateFeed))
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putStringSet("followed", setOf(localId)).commit()
        BrinkProgress(context).record(episode.id, 10_000, 0)
        pass {
            capture()
            assertEquals(0, pending().length())
        }
        assertTrue(BrinkLinkedLibrary.localOnlyEpisode(context, episode.id))
        val privateFollow = JSONObject().put("kind", "follow").put("feedURL", privateFeed).put("title", "Should stay local")
        pass { apply(page(1, change("follow", privateFeed, "delete", "old-private-follow", privateFollow)), JSONArray()) }
        assertEquals(setOf(localId), prefs.getStringSet("followed", emptySet()))
        assertEquals(10_000L, BrinkProgress(context).position(episode.id))
        assertEquals(1L, pass { cursor() })
    }

    @Test fun progressKeepsNewerRewindAndDoesNotInventListeningTime() {
        val id = "resume:" + MessageDigest.getInstance("SHA-256").digest(audio.toByteArray()).joinToString("") { "%02x".format(it) }
        val payload = JSONObject().put("kind", "linked-resume-v1").put("id", audio).put("feedURL", feed)
            .put("audioURL", audio).put("title", "Episode").put("duration", 100).put("positionMs", 84000)
        pass { apply(page(1, change("history", id, "upsert", "first", payload)), JSONArray()) }
        val progress = BrinkProgress(context)
        val episode = progress.snapshot().history.single().episodeId
        assertEquals(84000L, progress.position(episode))
        assertEquals(0L, progress.snapshot().totalMs)
        progress.acceptLinkedResume(episode, 12000, Instant.parse(time).plusSeconds(60).toEpochMilli())
        pass { apply(page(2, change("history", id, "upsert", "late-delivery", payload)), JSONArray()) }
        assertEquals(12000L, progress.position(episode))
    }

    @Test fun newerHandoffCanRewindAndCompleteWithoutReplacingTheQueueOrCountingListening() {
        val playback = BrinkPlaybackStore(context)
        val progress = BrinkProgress(context)
        val initial = PlaybackSnapshot("a", listOf("b", "c"), 70000)
        playback.save(initial)
        val stamp = System.currentTimeMillis() + 1000
        progress.acceptLinkedResume("a", 5000, stamp, false)
        progress.acceptLinkedResume("a", 80000, stamp - 1, false)
        progress.acceptLinkedResume("b", 22000, stamp + 1, false)
        assertEquals(initial.copy(positionMs = 5000), playback.snapshot())
        progress.acceptLinkedResume("a", 90000, stamp + 2, true)
        assertEquals(initial.copy(positionMs = 0), playback.snapshot())
        assertTrue("a" in progress.completedIds())
        assertEquals(0L, progress.snapshot().totalMs)
        playback.save(PlaybackSnapshot(null, listOf("b")))
        assertFalse(playback.acceptHandoff("a", 20000))
        assertNull(playback.positionFor("a"))
    }

    @Test fun deferredQueueRebasesEditsAndSkipsTheEpisodeThatStartedInTheMeantime() {
        val before = PlaybackSnapshot("playing", listOf("added", "stay", "private", "gone"))
        assertEquals(listOf("added", "stay", "new", "private"), BrinkLinkedLibrary.queueTarget(
            listOf("stay", "private", "removed", "gone"), listOf("new", "playing", "stay", "removed"), before, listOf("private")))
        assertEquals(listOf("private"), BrinkLinkedLibrary.queueTarget(before.queue, emptyList(), before, listOf("private")))
    }

    @Test fun theGoogleWatchScopeAppliesFollowsAndCompletedListeningHistory() {
        val scope = "google:account"
        val follow = JSONObject().put("kind", "follow").put("feedURL", feed).put("title", "Watch follow")
        val resume = "resume:" + MessageDigest.getInstance("SHA-256").digest(audio.toByteArray()).joinToString("") { "%02x".format(it) }
        val payload = JSONObject().put("kind", "linked-resume-v1").put("id", audio).put("audioURL", audio)
            .put("feedURL", feed).put("title", "Episode").put("positionMs", 0).put("completed", true)
        pass(scope) { apply(page(2, change("follow", feed, "upsert", "watch-follow", follow),
            change("history", resume, "upsert", "watch-played", payload)), JSONArray()) }
        assertEquals(1, BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty().size)
        val progress = BrinkProgress(context).snapshot()
        val id = progress.history.single().episodeId
        assertTrue(id in progress.completed)
        val replay = payload.put("positionMs", 2000).put("completed", false)
        pass(scope) { apply(page(3, change("history", resume, "upsert", "watch-replayed", replay,
            Instant.parse(time).plusSeconds(10).toString())), JSONArray()) }
        assertFalse(id in BrinkProgress(context).snapshot().completed)
        assertEquals(2000L, BrinkProgress(context).position(id))
        assertEquals(0L, pass { cursor() })
    }

    @Test fun aPlaylistWaitsForItsManifestAndABookmarkEditUsesTheSameMoment() {
        fun digest(value: String) = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        val revision = "aa3c97f9-a068-46cd-b66b-0cc9f0b8f909"
        val list = "remote-playlist"
        val wire = JSONObject().put("id", "episode").put("audioURL", audio).put("feedURL", feed)
            .put("title", "Episode").put("duration", 95)
        val episodes = JSONArray().put(wire).toString()
        val hash = digest(episodes)
        val chunk = JSONObject().put("kind", "linked-playlist-chunk-v1").put("revision", revision)
            .put("index", 0).put("metadataRevision", "yt1:$hash")
            .put("data", android.util.Base64.encodeToString(episodes.toByteArray(), android.util.Base64.NO_WRAP))
        val manifest = JSONObject().put("kind", "linked-playlist-v1").put("revision", revision)
            .put("metadataRevision", "yt1:$hash").put("digest", hash).put("chunkCount", 1).put("itemCount", 1)
            .put("playlistID", list).put("name", "For later")
        pass { apply(page(1, change("playlist", "linked-playlist-chunk:${digest(revision)}:0000", "upsert", "$revision.chunk.0", chunk)), JSONArray()) }
        val prefs = BrinkStorage.preferences(context, "brink-native")
        assertEquals("[]", prefs.getString("playlists", "[]"))
        pass { apply(page(2, change("playlist", "playlist:${digest(list)}", "upsert", revision, manifest)), JSONArray()) }
        val remoteList = JSONArray(prefs.getString("playlists", "[]")).getJSONObject(0)
        assertEquals("For later", remoteList.getString("name"))
        val episodeId = remoteList.getJSONArray("episodes").getString(0)
        val key = "bookmark:${digest("$audio|2000")}"
        val moment = JSONObject().put("kind", "linked-bookmark-v1").put("episode", wire)
            .put("positionMs", 2000).put("note", "Original")
        pass { apply(page(3, change("bookmark", key, "upsert", "note-1", moment)), JSONArray()) }
        pass { apply(page(4, change("bookmark", key, "upsert", "note-2", moment.put("note", "Edited"))), JSONArray()) }
        assertEquals(listOf(Bookmark(episodeId, 2000, "Edited")), BrinkBookmarksStore(context).snapshot())
        val store = BrinkBookmarksStore(context)
        pass { apply(page(5, change("bookmark", key, "upsert", "note-3", moment.put("clipSeconds", 0))), JSONArray()) }
        assertEquals(0, store.snapshot().single().clipSeconds)
        moment.remove("clipSeconds")
        pass { apply(page(6, change("bookmark", key, "upsert", "note-4", moment.put("note", "Legacy edit"))), JSONArray()) }
        assertEquals(Bookmark(episodeId, 2000, "Legacy edit", clipSeconds = 0), store.snapshot().single())
        pass { apply(page(7, change("bookmark", key, "upsert", "note-5", moment.put("clipSeconds", 120))), JSONArray()) }
        assertEquals(120, store.snapshot().single().clipSeconds)
        store.edit(store.snapshot().single(), "Android edit")
        val outgoing = pass { capture(); pending() }
        val edit = (0 until outgoing.length()).map { outgoing.getJSONObject(it) }
            .single { it.getString("entityID") == key }.getJSONObject("payload")
        assertEquals("Android edit", edit.getString("note"))
        assertEquals(120, edit.getInt("clipSeconds"))
    }

    @Test fun aMalformedPageDoesNotAdvanceOrApplyItsEarlierRows() {
        val valid = change("follow", feed, "upsert", "intro",
            JSONObject().put("kind", "follow").put("feedURL", feed).put("title", "Publisher"))
        val malformed = JSONObject().put("entityType", "queue")
        assertTrue(runCatching { pass { apply(page(10, valid, malformed), JSONArray()) } }.isFailure)
        assertEquals(0L, pass { cursor() })
        assertTrue(BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty().isEmpty())
    }
}
