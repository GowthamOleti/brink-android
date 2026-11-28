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

    private fun metadata() = JSONObject().put("format", "brink-android").put("version", 1).put("createdAt", 123)
        .put("liked", JSONArray()).put("followed", JSONArray()).put("queue", JSONArray())
        .put("bookmarks", JSONArray()).put("playlists", JSONArray())
        .put("progress", JSONObject().put("history", JSONArray()).put("resumes", JSONArray())
            .put("completed", JSONArray()).put("total", 0))
}
