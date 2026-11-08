package club.cred.brink

import android.app.DownloadManager
import club.cred.brink.thirdparty.*
import org.junit.Assert.*
import org.junit.Test

class PocketCastsDownloadsBookmarksTest {
    private fun download(status: Int, reason: Int = 0, total: Long = -1, uri: String? = null) =
        OfflineDownload("episode", 42, status, .4f, uri, 400, reason, total)
    private fun episode(id: String, title: String = id) = Episode(id, "show", title, "Podcast", "", "https://example.invalid/audio", 60, "", 0)

    @Test fun queuedAndWaitingDownloadsRemainCancellableRatherThanFailed() {
        val queued = presentDownload(download(DownloadManager.STATUS_PENDING))
        assertEquals(PocketDownloadPhase.Queued, queued.phase)
        assertTrue(queued.phase.cancellable)
        assertTrue(queued.phase.pending)
        assertEquals(PocketDownloadPhase.WaitingForWifi, presentDownload(download(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_QUEUED_FOR_WIFI)).phase)
        assertEquals(PocketDownloadPhase.WaitingForNetwork, presentDownload(download(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_FOR_NETWORK)).phase)
        assertEquals(PocketDownloadPhase.WaitingToRetry, presentDownload(download(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_TO_RETRY)).phase)
    }
    @Test fun unknownTransferLengthNeverPretendsToHaveDeterminateProgress() {
        assertNull(presentDownload(download(DownloadManager.STATUS_RUNNING)).progress)
        assertEquals(.4f, presentDownload(download(DownloadManager.STATUS_RUNNING, total = 1000)).progress!!, 0f)
    }
    @Test fun missingOfflineFileIsRetryableAndNeverListedAsAvailableOffline() {
        val missing = presentDownload(download(DownloadManager.STATUS_SUCCESSFUL))
        assertEquals(PocketDownloadPhase.Failed, missing.phase)
        assertFalse(PocketDownloadFilter.Offline.includes(missing))
        val available = presentDownload(download(DownloadManager.STATUS_SUCCESSFUL, uri = "content://downloads/42"))
        assertTrue(PocketDownloadFilter.Offline.includes(available))
        assertFalse(available.phase.cancellable)
    }
    @Test fun failedStorageAndPublisherResponsesHaveActionableDescriptions() {
        assertTrue(presentDownload(download(DownloadManager.STATUS_FAILED, DownloadManager.ERROR_INSUFFICIENT_SPACE)).detail.contains("storage"))
        assertTrue(presentDownload(download(DownloadManager.STATUS_FAILED, DownloadManager.ERROR_HTTP_DATA_ERROR)).detail.contains("publisher"))
        val failed = presentDownload(download(DownloadManager.STATUS_FAILED))
        assertTrue(PocketDownloadFilter.Failed.includes(failed))
        assertFalse(PocketDownloadFilter.Active.includes(failed))
    }
    @Test fun bookmarksKeepExactMillisecondsAndUseResolvedReferenceOnlyWhenAvailable() {
        assertEquals(123_456L, bookmarkPlaybackTimeMs(123_456))
        assertEquals(333_444L, bookmarkPlaybackTimeMs(123_456, 333_444))
        assertEquals(0L, bookmarkPlaybackTimeMs(-1))
    }
    @Test fun bookmarkSearchCoversNotesEpisodeAndShowWithoutDiscardingMissingMetadata() {
        val episodes = mapOf("one" to episode("one", "A thoughtful conversation"))
        val bookmarks = listOf(Bookmark("one", 1234, "Keep this idea"), Bookmark("missing", 5678, "Still my note"))
        assertEquals(1, bookmarkEntries(bookmarks, episodes, "THOUGHTFUL", false, PocketBookmarkSort.Newest).size)
        assertEquals(1, bookmarkEntries(bookmarks, episodes, "podcast", false, PocketBookmarkSort.Newest).size)
        assertEquals("missing", bookmarkEntries(bookmarks, episodes, "still", false, PocketBookmarkSort.Newest).single().bookmark.episodeId)
        assertEquals(2, bookmarkEntries(bookmarks, episodes, "", false, PocketBookmarkSort.Newest).size)
    }
    @Test fun bookmarkSortUsesSavedOrderOrEpisodePositionAndStableDuplicateKeys() {
        val episodes = mapOf("one" to episode("one"))
        val bookmarks = listOf(Bookmark("one", 3000), Bookmark("one", 1000, "note"), Bookmark("one", 1000, "duplicate point"))
        val recent = bookmarkEntries(bookmarks, episodes, "", false, PocketBookmarkSort.Newest)
        assertEquals(listOf(2, 1, 0), recent.map { it.sourceIndex })
        assertEquals(3, recent.map { it.key }.toSet().size)
        assertEquals(listOf(0, 1, 2), bookmarkEntries(bookmarks, episodes, "", false, PocketBookmarkSort.Oldest).map { it.sourceIndex })
        assertEquals(listOf(1000L, 1000L, 3000L), bookmarkEntries(bookmarks, episodes, "", false, PocketBookmarkSort.Timestamp).map { it.bookmark.positionMs })
        assertEquals(2, bookmarkEntries(bookmarks, episodes, "", true, PocketBookmarkSort.Timestamp).size)
    }
}
