package club.cred.brink

import android.app.Application
import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkGoogleSyncTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        context.noBackupFilesDir.resolve("google-sync-installation").delete()
    }

    @After fun tearDown() { BrinkStorage.closeForTests() }

    @Test fun linkedDeltaSyncsOnAnyNetwork() {
        assertTrue(BrinkGoogleSync.deltaAllowed(wifiOnly = true, metered = true, explicitlyRequested = false))
        assertTrue(BrinkGoogleSync.deltaAllowed(wifiOnly = true, metered = true, explicitlyRequested = true))
        assertTrue(BrinkGoogleSync.deltaAllowed(wifiOnly = true, metered = false, explicitlyRequested = false))
        assertTrue(BrinkGoogleSync.deltaAllowed(wifiOnly = false, metered = true, explicitlyRequested = false))
    }

    @Test fun signInRecoveryStaysWithTheSelectedAccountAndDoesNotConnectRecurringDriveBackup() = runBlocking {
        val listener = BrinkGoogleAccount("listener@example.invalid", "Listener", "Listener", null)
        BrinkGoogleAccounts.save(context, listener)
        BrinkGoogleSync.checkOnSignIn(context, listener.email)
        val drive = BrinkDriveBackup.prefs(context)
        assertEquals(listener.email, BrinkGoogleSync.recoveryAccount(context))
        assertNull(drive.getString("account", null))
        assertFalse(drive.getBoolean("automatic", false))

        val other = listener.copy(email = "other@example.invalid")
        BrinkGoogleAccounts.save(context, other)
        assertNull(BrinkGoogleSync.recoveryAccount(context))
        assertTrue(runCatching { BrinkGoogleSync.checkOnSignIn(context, listener.email) }.isFailure)
        assertNull(BrinkGoogleSync.recoveryAccount(context))
    }

    @Test fun syncReceiptTracksDurableEditsAndRollsBackWithLibrary() {
        val owner = "usr_example"
        val email = "listener@example.invalid"
        BrinkStorage.transaction(context) {
            BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show-a")).commit()
            BrinkStorage.saveGoogleSyncState(context, email, owner, "remote", -1, acknowledgeCurrent = true)
        }
        val committed = BrinkStorage.googleSyncState(context)
        assertEquals(committed.revision, committed.synced)
        runCatching {
            BrinkStorage.transaction(context) {
                BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show-b")).commit()
                BrinkStorage.saveGoogleSyncState(context, email, owner, "other", -1, acknowledgeCurrent = true)
                error("interrupted restore")
            }
        }
        assertEquals(committed, BrinkStorage.googleSyncState(context))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf("episode")).commit()
        assertTrue(BrinkStorage.googleSyncState(context).revision > committed.synced)
        context.noBackupFilesDir.resolve("google-sync-installation").delete()
        val moved = BrinkStorage.googleSyncState(context)
        assertNull(moved.baseline)
        assertEquals(-1L, moved.synced)
        assertEquals(email, moved.email)
    }

    @Test fun independentlyEditedLibraryItemsMergeWhileDeliberateDeletionsSurvive() {
        fun library(likes: List<String>, queue: List<String>, total: Long) = metadata()
            .put("liked", JSONArray(likes)).put("queue", JSONArray(queue))
            .put("progress", JSONObject().put("total", total))
            .put("playback", PlaybackSnapshot(null, queue, 0).json())
        val base = library(listOf("removed", "shared"), listOf("one"), 100)
        val a = library(listOf("shared", "local"), listOf("one"), 125)
        val b = library(listOf("removed", "shared", "remote"), listOf("two", "one"), 140)
        val merged = BrinkCloudLibraryMerge.metadata(base, a, b)
        val likes = merged.getJSONArray("liked")
        assertEquals(setOf("shared", "local", "remote"), (0 until likes.length()).map(likes::getString).toSet())
        assertEquals(listOf("two", "one"), PlaybackSnapshot.decode(merged.getJSONObject("playback")).queue)
        assertEquals(165L, merged.getJSONObject("progress").getLong("total"))
        assertEquals(140L, b.getJSONObject("progress").getLong("total"))
    }

    @Test fun listeningHereKeepsAnotherPhonesUpNextEdit() {
        fun library(queue: List<String>, position: Long) = metadata().put("queue", JSONArray(queue))
            .put("playback", PlaybackSnapshot("playing", queue, position).json())
        val base = library(listOf("e1", "e2", "e3"), 100)
        val listened = library(listOf("e1", "e2", "e3"), 500)
        val removedElsewhere = library(listOf("e1", "e3"), 100)
        val merged = BrinkCloudLibraryMerge.metadata(base, listened, removedElsewhere)
        val playback = PlaybackSnapshot.decode(merged.getJSONObject("playback"))
        assertEquals(listOf("e1", "e3"), playback.queue)
        assertEquals(500L, playback.positionMs)
        assertEquals("playing", playback.currentId)
        assertEquals(listOf("e1", "e3"), merged.getJSONArray("queue").let { rows -> List(rows.length(), rows::getString) })

        // The other way round: a queue edit here keeps the other phone's newer position.
        val reordered = library(listOf("e3", "e1", "e2"), 100)
        val listenedElsewhere = library(listOf("e1", "e2", "e3"), 900)
        val other = PlaybackSnapshot.decode(BrinkCloudLibraryMerge.metadata(base, reordered, listenedElsewhere).getJSONObject("playback"))
        assertEquals(listOf("e3", "e1", "e2"), other.queue)
        assertEquals(900L, other.positionMs)
    }

    @Test fun resavingTheSameTimelineIsNotALibraryEdit() {
        val store = BrinkPlaybackStore(context)
        store.save(PlaybackSnapshot("episode", listOf("next"), 1_000))
        val before = BrinkStorage.googleSyncState(context).revision
        store.save(PlaybackSnapshot("episode", listOf("next"), 1_000))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", emptySet()).commit()
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", emptySet()).commit()
        val unchanged = BrinkStorage.googleSyncState(context).revision
        store.save(PlaybackSnapshot("episode", listOf("next"), 2_000))
        assertTrue(BrinkStorage.googleSyncState(context).revision > unchanged)
        assertEquals(2_000L, store.snapshot().positionMs)
        // The first liked write creates the record; only the identical second write must be free.
        assertTrue(unchanged - before <= 1)
    }

    @Test fun aFeedFollowedTwiceMergesWhenPhonesFileItsEpisodesUnderDifferentCopies() {
        fun row(id: String, show: String, title: String) = JSONObject().put("id", id).put("showId", show)
            .put("title", title).put("audio", "https://example.invalid/$id.mp3")
        fun show(id: String, vararg rows: JSONObject) = JSONObject().put("id", id).put("title", "Same feed")
            .put("episodes", JSONArray(rows.toList()))
        fun document(vararg shows: JSONObject) = metadata().put("catalog", JSONArray(shows.toList())).toString()
            .byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }
        // This phone last refreshed the copy followed by URL; the other phone the copy followed from search.
        document(show("itunes-1"), show("feed-1", row("e", "feed-1", "Local"))).use { local ->
            document(show("itunes-1", row("e", "itunes-1", "Remote")), show("feed-1")).use { remote ->
                BrinkCloudLibraryMerge.prepare(context, null, local, remote, includesAudio = false) {}.use { merged ->
                    assertEquals(listOf("e"), merged.episodeIds("feed-1").toList())
                    assertEquals(emptyList<String>(), merged.episodeIds("itunes-1").toList())
                    assertEquals("feed-1", merged.episode("e")!!.getString("showId"))
                }
            }
        }
    }

    @Test fun accountQueueSurvivesOlderDriveDataWithAndWithoutAppleLink() {
        fun row(id: String) = JSONObject().put("id", id).put("showId", "s").put("title", id).put("audio", "https://example.invalid/$id.mp3")
        fun document(current: String, queue: List<String>) = metadata().put("queue", JSONArray(queue))
            .put("playback", PlaybackSnapshot(current, queue, 0).json())
            .put("catalog", JSONArray().put(JSONObject().put("id", "s").put("title", "Show")
                .put("episodes", JSONArray(listOf("a", "b", "x", "y").map(::row))))).toString()
            .byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }
        document("a", listOf("b", "x")).use { local ->
            document("x", listOf("y")).use { remote ->
                for (linked in listOf(false, true)) BrinkCloudLibraryMerge.prepare(context, null, local, remote,
                    includesAudio = false, preserveLinkedFamilies = linked, preserveQueue = true) {}.use { merged ->
                    val playback = merged.metadata.getJSONObject("playback")
                    assertEquals("x", playback.getString("current"))
                    // Up Next stays this phone's (the linked library carries it), without the episode now playing.
                    assertEquals("[\"b\"]", merged.metadata.getJSONArray("queue").toString())
                    assertEquals("[\"b\"]", playback.getJSONArray("queue").toString())
                }
            }
        }
    }

    @Test fun inboxBookkeepingIsNotALibraryEdit() {
        val native = BrinkStorage.preferences(context, "brink-native")
        check(native.edit().putStringSet("liked", setOf("seed")).commit())
        val before = BrinkStorage.googleSyncState(context).revision
        val times = BrinkStorage.syncEditTimes(context).toString()
        check(native.edit().putStringSet("inboxSeen", setOf("episode")).putBoolean("refillFeedsAfterRestore", true).commit())
        assertEquals(before, BrinkStorage.googleSyncState(context).revision)
        assertEquals(times, BrinkStorage.syncEditTimes(context).toString())
        // An unrecognised key still syncs, but dates no field: no catch-all time.
        check(native.edit().putBoolean("someNewSetting", true).commit())
        assertFalse(BrinkStorage.syncEditTimes(context).has(BrinkSyncEditTimes.ANY))
    }

    @Test fun editsSettleBeforeTheForegroundSyncUploadsTheLibraryAgain() {
        val quiet = BrinkGoogleSync.QUIET_MS
        // Nothing edited yet, or the listener tapped Sync now: go at once.
        assertEquals(0L, BrinkGoogleSync.settleDelay(now = 5_000, lastChange = Long.MIN_VALUE, requested = false))
        assertEquals(0L, BrinkGoogleSync.settleDelay(now = 5_000, lastChange = 4_000, requested = true))
        // A fresh edit waits out the quiet period; a later edit pushes it back; a settled library goes now.
        assertEquals(quiet - 1_000, BrinkGoogleSync.settleDelay(now = 5_000, lastChange = 4_000, requested = false))
        assertEquals(quiet, BrinkGoogleSync.settleDelay(now = 9_000, lastChange = 9_000, requested = false))
        assertEquals(0L, BrinkGoogleSync.settleDelay(now = 4_000 + quiet, lastChange = 4_000, requested = false))
        // A clock that went backwards never waits longer than one quiet period.
        assertEquals(quiet, BrinkGoogleSync.settleDelay(now = 0, lastChange = 90_000, requested = false))
    }

    @Test fun automaticDownloadBookkeepingIsNotALibraryEdit() {
        val automation = BrinkStorage.preferences(context, "brink-download-automation")
        automation.edit().putBoolean("enabled", false).commit()
        val before = BrinkStorage.googleSyncState(context).revision
        automation.edit().putLong("baseline:show", 1L).putLong("completed:episode", 2L).commit()
        assertEquals(before, BrinkStorage.googleSyncState(context).revision)
        automation.edit().putBoolean("enabled", true).commit()
        assertTrue(BrinkStorage.googleSyncState(context).revision > before)
    }

    @Test fun concurrentMovesLeaveAShowInOneFolder() {
        fun folder(id: String, vararg shows: String) = JSONObject().put("id", id).put("name", id)
            .put("showIds", JSONArray(shows.toList()))
        fun document(vararg folders: JSONObject) = metadata().put("folders", JSONArray(folders.toList()))
        val base = document(folder("a", "show"), folder("b"), folder("c"))
        val left = document(folder("a"), folder("b", "show"), folder("c"))
        val right = document(folder("a"), folder("b"), folder("c", "show"))
        val result = BrinkCollectionsStore.decode(BrinkCloudLibraryMerge.metadata(base, left, right))
        assertEquals(listOf("b"), result.folders.filter { "show" in it.showIds }.map { it.id })
    }

    @Test fun theNewerOfTwoConcurrentEditsWins() {
        fun folder(id: String, vararg shows: String) = JSONObject().put("id", id).put("name", id)
            .put("showIds", JSONArray(shows.toList()))
        fun playlist(name: String) = JSONArray().put(JSONObject().put("id", "p").put("name", name).put("episodes", JSONArray()))
        fun document(folder: String, name: String, folderAt: Long, playlistAt: Long) = metadata()
            .put("folders", JSONArray().put(folder("a", *listOfNotNull("show".takeIf { folder == "a" }).toTypedArray()))
                .put(folder("b", *listOfNotNull("show".takeIf { folder == "b" }).toTypedArray()))
                .put(folder("c", *listOfNotNull("show".takeIf { folder == "c" }).toTypedArray())))
            .put("playlists", playlist(name))
            .put(BrinkSyncEditTimes.FIELD, JSONObject().put("folders", folderAt).put("playlists", playlistAt))
        val base = document("a", "Old", 100, 100)
        // This phone moved the show and renamed the playlist first; the other phone did both an hour later.
        val here = document("b", "Mine", 1_000, 9_000)
        val there = document("c", "Theirs", 4_600_000, 2_000)
        val merged = BrinkCloudLibraryMerge.metadata(base, here, there)
        assertEquals(listOf("c"), BrinkCollectionsStore.decode(merged).folders.filter { "show" in it.showIds }.map { it.id })
        assertEquals("Mine", merged.getJSONArray("playlists").getJSONObject(0).getString("name"))
        val times = merged.getJSONObject(BrinkSyncEditTimes.FIELD)
        assertEquals(4_600_000, times.getLong("folders"))
        assertEquals(9_000, times.getLong("playlists"))
        // Versions from before edit times keep this phone's edit, as before.
        val untimed = BrinkCloudLibraryMerge.metadata(base.apply { remove(BrinkSyncEditTimes.FIELD) },
            JSONObject(here.toString()).apply { remove(BrinkSyncEditTimes.FIELD) }, JSONObject(there.toString()).apply { remove(BrinkSyncEditTimes.FIELD) })
        assertEquals("Mine", untimed.getJSONArray("playlists").getJSONObject(0).getString("name"))
        assertEquals(listOf("b"), BrinkCollectionsStore.decode(untimed).folders.filter { "show" in it.showIds }.map { it.id })
    }

    @Test fun aStalePhoneCannotReplaceTheOtherPhonesUpNext() {
        fun document(current: String, position: Long, queue: List<String>, queueAt: Long, playheadAt: Long) = metadata()
            .put("queue", JSONArray(queue))
            .put("playback", PlaybackSnapshot(current, queue, position).json())
            .put(BrinkSyncEditTimes.FIELD, JSONObject().put(BrinkSyncEditTimes.QUEUE, queueAt).put(BrinkSyncEditTimes.PLAYHEAD, playheadAt))
        val base = document("old", 0, listOf("a", "b", "c"), 100, 100)
        // The real phone queued x and y, finished a and is on "rogan". A stale phone started c by accident, later.
        val real = document("rogan", 140_000, listOf("x", "y", "b", "c"), 5_000, 5_000)
        val stale = document("c", 0, listOf("a", "b"), 9_000, 9_000)
        for ((here, there) in listOf(stale to real, real to stale)) {
            val merged = BrinkCloudLibraryMerge.metadata(base, here, there)
            val queue = merged.getJSONArray("queue").let { rows -> List(rows.length()) { rows.getString(it) } }
            // The stale phone's start is the newest playhead edit; the episode it displaced waits at the top of Up Next.
            assertEquals("c", merged.getJSONObject("playback").getString("current"))
            assertEquals(listOf("rogan", "b", "x", "y"), queue)
            assertEquals(queue, merged.getJSONObject("playback").getJSONArray("queue").let { rows -> List(rows.length()) { rows.getString(it) } })
        }
        // Only one phone changed Up Next: that phone's queue is taken whole, as before.
        val onlyReal = BrinkCloudLibraryMerge.metadata(base, base, real)
        assertEquals(JSONArray(listOf("x", "y", "b", "c")).toString(), onlyReal.getJSONArray("queue").toString())
    }

    @Test fun mergedQueuesKeepAdditionsDropRemovalsAndFollowTheNewerOrder() {
        val base = listOf("a", "b", "c", "d")
        assertEquals(listOf("d", "b", "e", "f"),
            BrinkCloudLibraryMerge.mergeQueues(base, listOf("d", "b", "c", "e"), listOf("b", "d", "f"), remoteFirst = false))
        assertEquals(listOf("b", "d", "f", "e"),
            BrinkCloudLibraryMerge.mergeQueues(base, listOf("d", "b", "c", "e"), listOf("b", "d", "f"), remoteFirst = true))
    }

    @Test fun aPlaylistEditedOnBothPhonesKeepsBothPhonesEpisodes() {
        fun document(episodes: List<String>, at: Long) = metadata()
            .put("playlists", JSONArray().put(JSONObject().put("id", "p").put("name", "Later").put("episodes", JSONArray(episodes))))
            .put(BrinkSyncEditTimes.FIELD, JSONObject().put("playlists", at))
        val merged = BrinkCloudLibraryMerge.metadata(document(listOf("a", "b"), 100),
            document(listOf("a", "b", "mine"), 1_000), document(listOf("b", "theirs"), 2_000))
        val episodes = merged.getJSONArray("playlists").getJSONObject(0).getJSONArray("episodes")
        assertEquals(listOf("b", "theirs", "mine"), List(episodes.length()) { episodes.getString(it) })
    }

    @Test fun playbackWritesTimeTheQueueAndPlayheadApart() {
        val store = BrinkPlaybackStore(context)
        store.save(PlaybackSnapshot("one", listOf("two"), 0))
        val first = BrinkStorage.syncEditTimes(context)
        assertTrue(first.has(BrinkSyncEditTimes.QUEUE) && first.has(BrinkSyncEditTimes.PLAYHEAD))
        Thread.sleep(25)
        store.save(PlaybackSnapshot("one", listOf("two"), 5_000))
        val moved = BrinkStorage.syncEditTimes(context)
        assertEquals(first.getLong(BrinkSyncEditTimes.QUEUE), moved.getLong(BrinkSyncEditTimes.QUEUE))
        assertTrue(moved.getLong(BrinkSyncEditTimes.PLAYHEAD) > first.getLong(BrinkSyncEditTimes.PLAYHEAD))
        Thread.sleep(25)
        store.save(PlaybackSnapshot("one", listOf("two", "three"), 5_000))
        assertTrue(BrinkStorage.syncEditTimes(context).getLong(BrinkSyncEditTimes.QUEUE) > moved.getLong(BrinkSyncEditTimes.QUEUE))
    }

    @Test fun editsAreTimedButApplyingASyncVersionKeepsItsTimes() {
        val native = BrinkStorage.preferences(context, "brink-native")
        val before = System.currentTimeMillis()
        check(native.edit().putStringSet("liked", setOf("episode")).commit())
        assertTrue(BrinkStorage.syncEditTimes(context).getLong("liked") >= before)
        BrinkStorage.transaction(context) {
            check(native.edit().putString("playlists", "[]").putStringSet("liked", setOf("episode", "other")).commit())
            BrinkStorage.replaceSyncEditTimes(context, JSONObject().put("playlists", 5L))
        }
        val times = BrinkStorage.syncEditTimes(context)
        assertEquals(5L, times.getLong("playlists"))
        assertTrue(times.getLong("liked") < System.currentTimeMillis() + 1 && times.getLong("liked") >= before)
        var published: JSONObject? = null
        kotlin.concurrent.thread { published = BrinkBackupSnapshot.persisted(context).use { it.metadata.getJSONObject(BrinkSyncEditTimes.FIELD) } }.join()
        assertEquals(5L, published?.getLong("playlists"))
    }

    @Test fun sameNameFoldersFromTwoPhonesBecomeOne() {
        fun folder(id: String, name: String, vararg shows: String) = JSONObject().put("id", id).put("name", name)
            .put("showIds", JSONArray(shows.toList()))
        val phone = metadata().put("folders", JSONArray().put(folder("phone-tech", "Technology", "a", "b")).put(folder("news", "News", "n")))
            .put("settings", JSONObject().put("folderColors", JSONObject().put("phone-tech", 3))
                .put("folderSorts", JSONObject().put("phone-tech", "title")))
        val account = metadata().put("folders", JSONArray().put(folder("account-tech", "technology ", "c", "d", "e")))
        val merged = BrinkCloudLibraryMerge.metadata(null, phone, account)
        val folders = BrinkCollectionsStore.decode(merged).folders
        assertEquals(listOf("account-tech", "news"), folders.map { it.id }.sorted())
        assertEquals(setOf("a", "b", "c", "d", "e"), folders.single { it.id == "account-tech" }.showIds.toSet())
        assertFalse(merged.toString().contains("phone-tech"))
        assertEquals(3, merged.getJSONObject("settings").getJSONObject("folderColors").getInt("account-tech"))
        assertEquals("title", merged.getJSONObject("settings").getJSONObject("folderSorts").getString("account-tech"))
    }

    @Test fun cloudAudioRejectsFileImportsAndRollsBackBytesWithCatalog() = runBlocking {
        val payload = "local audio fixture".toByteArray()
        val scratch = File(context.cacheDir, "cloud-audio-test").apply { writeBytes(payload) }
        val audio = BrinkCloudAudio.Reference("file-${UUID.randomUUID()}", "drive_audio", payload.size.toLong(),
            BrinkBackupJson.digest(scratch, "SHA-256"))
        val row = audio.portable(JSONObject().put("id", audio.episodeId).put("showId", "local-files").put("title", "Recording"))
        val backup = metadata().put("catalog", JSONArray().put(JSONObject().put("id", "local-files").put("title", "Your files")
            .put("episodes", JSONArray().put(row)))).toString().toByteArray()
        assertTrue(runCatching { BrinkPreparedBackup.fromInput(context, ByteArrayInputStream(backup)).close() }.isFailure)
        BrinkPreparedBackup.fromInput(context, ByteArrayInputStream(backup), cloudAudio = true).use { prepared ->
            val broken = BrinkDriveClient("unused", streamTransport = DriveStreamTransport { _, _, _, _, _, _, output ->
                output.write(ByteArray(payload.size))
            })
            assertTrue(runCatching { BrinkCloudAudio.download(context, broken, prepared) }.isFailure)
            assertFalse(prepared.audioStaging(audio).exists())
            assertFalse(audio.target(context).exists())
            val drive = BrinkDriveClient("unused", streamTransport = DriveStreamTransport { path, _, _, _, _, _, output ->
                assertEquals("files/drive_audio?alt=media", path)
                output.write(payload)
            })
            BrinkCloudAudio.download(context, drive, prepared)
            assertTrue(runCatching {
                BrinkStorage.transaction(context) {
                    prepared.replaceCatalog(context)
                    assertTrue(audio.target(context).isFile)
                    error("interrupted")
                }
            }.isFailure)
            assertFalse(audio.target(context).exists())
            assertTrue(prepared.audioStaging(audio).exists())
            BrinkStorage.transaction(context) { prepared.replaceCatalog(context) }
            assertEquals(payload.toList(), audio.target(context).readBytes().toList())
            val result = BrinkCatalogStore.episode(context, audio.episodeId)!!
            assertTrue(result.audio.startsWith("file:"))
            assertFalse(result.audio.contains("drive_audio"))
            BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf(audio.episodeId)).commit()
            BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf(audio.episodeId), 0))
            val otherPhone = metadata().put("catalog", JSONArray()).toString().toByteArray()
            BrinkPreparedBackup.fromInput(context, ByteArrayInputStream(otherPhone)).use { remote ->
                assertFalse(remote.containsEpisode(audio.episodeId))
                val restored = BrinkLocalAudioRestore.capture(context, remote)!!.apply(remote.metadata)
                assertEquals(audio.episodeId, restored.getJSONArray("liked").getString(0))
                assertEquals(listOf(audio.episodeId), PlaybackSnapshot.decode(restored.getJSONObject("playback")).queue)
            }
        }
        scratch.delete()
        Unit
    }

    @Test fun wifiOnlyHoldsBackAutomaticSyncButNotSignInOrSyncNow() {
        fun metered(requested: Boolean, signedIn: Boolean, current: BrinkGoogleSyncPhase, serverSync: Boolean = true) =
            BrinkGoogleSync.heldBack(wifiOnly = true, metered = true, requested = requested, signedIn = signedIn,
                serverSync = serverSync, current = current)
        assertEquals(BrinkGoogleSyncPhase.Wifi, metered(requested = false, signedIn = true, BrinkGoogleSyncPhase.Waiting))
        // Without a server session the listener can still sign in on mobile data, instead of waiting with no way forward.
        assertEquals(BrinkGoogleSyncPhase.Reconnect, metered(requested = false, signedIn = false, BrinkGoogleSyncPhase.Wifi))
        // Sync now and signing in go ahead on mobile data.
        assertNull(metered(requested = true, signedIn = true, BrinkGoogleSyncPhase.Wifi))
        assertNull(metered(requested = true, signedIn = false, BrinkGoogleSyncPhase.Reconnect))
        // A library synced in this run stays shown as synced until it changes.
        assertEquals(BrinkGoogleSyncPhase.Saved, metered(requested = false, signedIn = true, BrinkGoogleSyncPhase.Saved))
        // Reopening the app on mobile data with no edit since the last sync is synced, not waiting for Wi-Fi.
        assertEquals(BrinkGoogleSyncPhase.Saved, BrinkGoogleSync.heldBack(wifiOnly = true, metered = true, requested = false,
            signedIn = true, serverSync = true, current = BrinkGoogleSyncPhase.Off, nothingWaiting = true))
        assertEquals(BrinkGoogleSyncPhase.Wifi, BrinkGoogleSync.heldBack(wifiOnly = true, metered = true, requested = false,
            signedIn = true, serverSync = true, current = BrinkGoogleSyncPhase.Off, nothingWaiting = false))
        // A build without server sync has no sign-in to offer.
        assertEquals(BrinkGoogleSyncPhase.Wifi,
            metered(requested = false, signedIn = false, BrinkGoogleSyncPhase.Off, serverSync = false))
        // Unmetered, or Wi-Fi only off: nothing is held back.
        assertNull(BrinkGoogleSync.heldBack(wifiOnly = true, metered = false, requested = false, signedIn = true,
            serverSync = true, current = BrinkGoogleSyncPhase.Waiting))
        assertNull(BrinkGoogleSync.heldBack(wifiOnly = false, metered = true, requested = false, signedIn = true,
            serverSync = true, current = BrinkGoogleSyncPhase.Waiting))
    }

    @Test fun syncNowAsksForOneSync() {
        BrinkGoogleSync.takeRequest()
        BrinkGoogleSync.syncNow()
        assertTrue(BrinkGoogleSync.takeRequest())
        assertFalse(BrinkGoogleSync.takeRequest())
    }

    private fun metadata() = JSONObject().put("format", "brink-android").put("version", 1).put("createdAt", 123)
        .put("liked", JSONArray()).put("followed", JSONArray()).put("queue", JSONArray())
        .put("bookmarks", JSONArray()).put("playlists", JSONArray())
        .put("progress", JSONObject().put("history", JSONArray()).put("resumes", JSONArray())
            .put("completed", JSONArray()).put("total", 0))

    @Test fun sessionRenewsInItsLastWeekOrOnceExpired() {
        val now = java.time.Instant.parse("2026-12-05T00:00:00Z")
        fun session(expires: java.time.Instant) = BrinkGoogleSyncSession("user", "a@example.com", "token", expires)
        assertTrue(BrinkGoogleSyncRenewal.due(null, now))
        assertTrue(BrinkGoogleSyncRenewal.due(session(now.minusSeconds(60)), now))
        assertTrue(BrinkGoogleSyncRenewal.due(session(now.plus(java.time.Duration.ofDays(6))), now))
        assertFalse(BrinkGoogleSyncRenewal.due(session(now.plus(java.time.Duration.ofDays(8))), now))
    }

    @Test fun connectingDriveTurnsOnBackupsOnceAndKeepsTheListenersChoice() {
        val prefs = BrinkDriveBackup.prefs(context)
        prefs.edit().clear().commit()
        BrinkDriveBackup.saveConnection(context, "a@example.com")
        assertEquals("a@example.com", prefs.getString("account", null))
        assertTrue(prefs.getBoolean("automatic", false))
        prefs.edit().putBoolean("automatic", false).commit()
        BrinkDriveBackup.saveConnection(context, "A@example.com")
        assertFalse(prefs.getBoolean("automatic", true))
        assertEquals("a@example.com", prefs.getString("account", null))
        val other = runCatching { BrinkDriveBackup.saveConnection(context, "b@example.com") }
        assertTrue(other.isFailure)
        prefs.edit().clear().commit()
    }
}
