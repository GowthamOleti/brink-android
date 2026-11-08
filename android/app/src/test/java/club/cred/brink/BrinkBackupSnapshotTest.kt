package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkBackupSnapshotTest {
    @Test fun sharedSnapshotExcludesDeviceAudioAndItsLibraryReferences() {
        val remote = Episode("ep", "show", "Episode", "Show", "", "https://example.com/audio.mp3", 60, "Today", R.drawable.vergecast)
        val local = remote.copy(id = "file-ep", showId = "local-files", audio = "file:///private/audio/clip")
        val shows = listOf(Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, listOf(remote)),
            Show("local-files", "Files", "", "Files", "", R.drawable.vergecast, listOf(local)))
        val state = BrinkState(shows = shows, liked = setOf(remote.id, local.id), followed = setOf("show", "local-files"),
            queue = listOf(local.id, remote.id), bookmarks = listOf(Bookmark(local.id, 100), Bookmark(remote.id, 200, "Keep this")),
            playlists = listOf(Playlist("p", "Saved", listOf(local.id, remote.id))), speed = 1.5f, meteredDownloads = false)
        val progress = JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0)
        val document = BrinkBackupSnapshot.create(state, progress, JSONObject())
        BrinkBackup.validateDocument(document, File("/tmp/brink-snapshot-test"))
        assertEquals(1, document.getJSONArray("catalog").length())
        for (key in listOf("liked", "queue")) assertEquals(listOf("ep"), document.getJSONArray(key).let { listOf(it.getString(0)) })
        assertEquals(1, document.getJSONArray("bookmarks").length())
        assertEquals("Keep this", document.getJSONArray("bookmarks").getJSONObject(0).getString("note"))
        assertEquals("ep", document.getJSONArray("playlists").getJSONObject(0).getJSONArray("episodes").getString(0))
        assertEquals(1.5, document.getDouble("speed"), 0.0)
        assertFalse(document.getBoolean("meteredDownloads"))
        assertFalse(document.toString().contains("file:///"))
    }
    @Test fun playbackPreferencesAreValidatedBeforeRestore() {
        val progress = JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0)
        for (speed in listOf<Any>("fast", -1, 0, 10)) {
            val document = BrinkBackupSnapshot.create(BrinkState(), progress, JSONObject()).put("speed", speed)
            assertTrue(runCatching { BrinkBackup.validateDocument(document, File("/tmp/brink-snapshot-test")) }.isFailure)
        }
        val document = BrinkBackupSnapshot.create(BrinkState(), progress, JSONObject()).put("meteredDownloads", "true")
        assertTrue(runCatching { BrinkBackup.validateDocument(document, File("/tmp/brink-snapshot-test")) }.isFailure)
    }
}
