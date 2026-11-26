package club.cred.brink

import android.app.DownloadManager
import org.junit.Assert.*
import org.junit.Test

class BrinkMediaSourcePolicyTest {
    private val remote = "https://example.com/episode.mp3"
    private fun copy(status: Int = DownloadManager.STATUS_SUCCESSFUL, id: String = "episode", uri: String = "content://downloads/1") =
        OfflineDownload(id, 1, status, localUri = uri)

    @Test fun aCompletedReadableOwnedCopyReplacesThePublisherSource() {
        assertEquals("content://downloads/1", BrinkMediaSourcePolicy.resolve(remote, "episode", copy()) { true })
    }
    @Test fun pendingFailedMissingOrUnreadableDownloadsKeepThePublisherSource() {
        listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_FAILED).forEach { status ->
            assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, "episode", copy(status)) { error("Must not probe incomplete files") })
        }
        assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, "episode", null) { true })
        assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, "episode", copy()) { false })
    }
    @Test fun anotherEpisodesCopyAndNonLocalCandidatesAreNeverUsed() {
        assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, "episode", copy(id = "another")) { error("Wrong episode") })
        assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, "episode", copy(uri = "https://other.example/file.mp3")) { true })
        assertEquals(remote, BrinkMediaSourcePolicy.resolve(remote, null, copy()) { true })
    }
    @Test fun importedAudioRetainsItsExistingSource() {
        val imported = "file:///private/imported.audio"
        assertEquals(imported, BrinkMediaSourcePolicy.resolve(imported, "episode", copy()) { error("Imported audio must not query downloads") })
    }
    @Test fun hlsManifestNeverUsesTheProgressiveDownload() {
        val manifest = "https://example.com/manifest.m3u8?token=abc"
        assertEquals(manifest, BrinkMediaSourcePolicy.resolve(manifest, "episode", copy()) { error("Wrong transport") })
    }
}
