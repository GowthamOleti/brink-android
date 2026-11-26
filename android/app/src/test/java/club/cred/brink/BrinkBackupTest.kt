package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkBackupTest {
    private fun fixture(audio: String = "https://example.com/audio.mp3"): JSONObject {
        val episode = JSONObject().put("id", "ep").put("showId", "show").put("title", "Episode").put("audio", audio)
        val show = JSONObject().put("id", "show").put("title", "Show").put("episodes", JSONArray().put(episode))
        return JSONObject().put("format", "brink-android").put("version", 1).put("catalog", JSONArray().put(show))
            .put("liked", JSONArray().put("ep")).put("followed", JSONArray().put("show")).put("queue", JSONArray())
            .put("bookmarks", JSONArray()).put("playlists", JSONArray())
            .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
    }
    private fun validate(json: JSONObject) = BrinkBackup.validateDocument(json, File(System.getProperty("java.io.tmpdir"), "brink-backup-test-audio"))
    @Test fun validRemoteCatalogAndUnknownHistoryAreAccepted() {
        val data = fixture()
        data.getJSONObject("progress").getJSONArray("history").put(JSONObject().put("id", "old-removed-episode").put("position", 100).put("listened", 100).put("at", 1))
        validate(data)
    }
    @Test fun dangerousAudioSchemesAndPrivateFilesAreRejected() {
        for (audio in listOf("http://example.com/audio.mp3", "content://settings/system", "intent://launch", "file:///etc/passwd", "https://user:password@example.com/a", "javascript:alert(1)")) {
            assertTrue(audio, runCatching { validate(fixture(audio)) }.isFailure)
        }
    }
    @Test fun malformedPlaylistFailsBeforeRestoreWrites() {
        val data = fixture().put("playlists", JSONArray().put(JSONObject().put("id", "list").put("name", "Saved").put("episodes", JSONArray().put("missing"))))
        assertTrue(runCatching { validate(data) }.exceptionOrNull()?.message.orEmpty().contains("missing"))
    }
    @Test fun negativeProgressAndStringBooleansAreRejected() {
        val negative = fixture().apply { getJSONObject("progress").put("total", -1) }
        assertTrue(runCatching { validate(negative) }.isFailure)
        assertTrue(runCatching { validate(fixture().put("haptics", "true")) }.isFailure)
    }
    @Test fun duplicateIdsAndNonStringReferencesAreRejected() {
        val duplicate = fixture().apply { getJSONArray("catalog").put(getJSONArray("catalog").getJSONObject(0)) }
        assertTrue(runCatching { validate(duplicate) }.isFailure)
        assertTrue(runCatching { validate(fixture().put("liked", JSONArray().put(12))) }.isFailure)
    }
    @Test fun localAudioMustExistAndRemainInsideAudioDirectory() {
        val root = java.nio.file.Files.createTempDirectory("brink-backup-paths").toFile()
        try {
            val audio = File(root, "clip.audio").apply { writeText("fixture") }
            BrinkBackup.validateDocument(fixture(audio.toURI().toString()), root)
            val absent = File(root, "missing.audio")
            assertTrue(runCatching { BrinkBackup.validateDocument(fixture(absent.toURI().toString()), root) }.isFailure)
            val outside = File(root.parentFile, "outside-${root.name}.audio").apply { writeText("private fixture") }
            try {
                val link = File(root, "linked.audio")
                java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
                assertTrue(runCatching { BrinkBackup.validateDocument(fixture(link.toURI().toString()), root) }.isFailure)
            } finally { outside.delete() }
        } finally { root.deleteRecursively() }
    }
    @Test fun invalidExtrasAreRejectedBeforeLibraryMutation() {
        val data = fixture().put("extras", JSONObject().put("displayName", "Listener").put("topics", JSONArray().put(42)))
        assertTrue(runCatching { validate(data) }.isFailure)
    }
    @Test fun actualCatalogEncoderProducesAValidBackup() {
        val episode = Episode("ep", "show", "Episode", "Show", "", "https://example.com/audio.mp3", 60, "Oct 25", R.drawable.vergecast,
            transcriptUrls = listOf("https://example.com/text.vtt"), chapters = listOf(Chapter(0, "Intro")))
        val show = Show("show", "Show", "Publisher", "Tech", "", R.drawable.vergecast, listOf(episode), "https://example.com/feed", "https://example.com/image.jpg")
        validate(fixture().put("catalog", JSONArray().put(BrinkRepository.writeShow(show))))
    }
    @Test fun validationDoesNotChangeTheDocument() {
        val data = fixture()
        val before = data.toString()
        validate(data)
        assertEquals(before, data.toString())
    }
    @Test fun optionalChapterArtworkIsValidatedWithoutBreakingLegacyBackups() {
        val data = fixture()
        val chapter = JSONObject().put("start", 0).put("title", "Intro").put("url", "https://example.com/article")
        data.getJSONArray("catalog").getJSONObject(0).getJSONArray("episodes").getJSONObject(0).put("chapters", JSONArray().put(chapter))
        validate(data)
        chapter.put("artworkUrl", "https://example.com/cover.jpg"); validate(data)
        chapter.put("artworkUrl", "file:///private/image.jpg")
        assertTrue(runCatching { validate(data) }.isFailure)
    }

    @Test fun portableBackupValidatesEachPublisherVideoTransport() {
        val data = fixture()
        val episode = data.getJSONArray("catalog").getJSONObject(0).getJSONArray("episodes").getJSONObject(0)
        episode.put("mimeType", "application/x-mpegurl").put("publisherHlsUrl", "https://video.example.com/stream")
        validate(data)
        episode.put("mimeType", "audio/mpegurl")
        validate(data)
        for (url in listOf("http://video.example.com/stream", "file:///private/manifest", "https://user@video.example.com/stream")) {
            episode.put("publisherHlsUrl", url)
            assertTrue(url, runCatching { validate(data) }.isFailure)
        }
    }

}
