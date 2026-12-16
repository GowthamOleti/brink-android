package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BrinkWatchLibraryTest {
    private fun remote(id: String, url: String = "https://cdn.example.com/$id.mp3") = BrinkRemoteEpisode(id, "Title $id", "Show", 1_800_000, url)
    private fun directory(): File = Files.createTempDirectory("brink-watch").toFile()

    @Test fun homeResumesReadyPhoneCopiesAndLeavesConflictsForReview() {
        val ready = BrinkWatchEpisode("a", "Title", "Show", 90_000, "", BrinkWatchDownloadState.Ready, positionMs = 15_000)
        val saved = listOf(ready, ready.copy(id = "b", completed = true),
            ready.copy(id = "c", state = BrinkWatchDownloadState.Downloading),
            ready.copy(id = "d", syncStatus = club.cred.brink.wear.protocol.BrinkPeerStatus.Conflict),
            ready.copy(id = "resume:standalone"))
        assertEquals(WatchResume("a", "Title", 15_000, ready.replica), watchResume(null, saved, null))
        assertNull(watchResume(null, saved, "a"))
    }

    @Test fun admissionIsBoundedAndHttpsOnly() {
        val library = BrinkWatchLibrary(directory())
        repeat(BrinkWatchStoragePolicy.MAX_EPISODES) { assertEquals(BrinkWatchStoragePolicy.Admission.Added, library.add(remote("e$it"), it.toLong())) }
        assertEquals(BrinkWatchStoragePolicy.Admission.AlreadySaved, library.add(remote("e0"), 9))
        assertEquals(BrinkWatchStoragePolicy.Admission.Full, library.add(remote("extra"), 9))
        library.remove("e0")
        assertEquals(BrinkWatchStoragePolicy.Admission.NotDownloadable, library.add(remote("plain", "http://x.example/a.mp3"), 9))
        assertEquals(BrinkWatchStoragePolicy.MAX_EPISODES - 1, library.entries.value.size)
    }

    @Test fun survivesReopenAndResumesInterruptedDownloads() {
        val dir = directory()
        BrinkWatchLibrary(dir).apply {
            add(remote("a"), 1); add(remote("b"), 2)
            update("a") { it.copy(state = BrinkWatchDownloadState.Downloading, downloadedBytes = 10, totalBytes = 100) }
            update("b") { it.copy(state = BrinkWatchDownloadState.Ready) }
            savePosition("b", 42_000)
        }
        val reopened = BrinkWatchLibrary(dir)
        assertEquals(BrinkWatchDownloadState.Queued, reopened.find("a")!!.state)
        assertEquals(10L, reopened.find("a")!!.downloadedBytes)
        assertEquals(42_000L, reopened.find("b")!!.positionMs)
        assertEquals(listOf("a"), reopened.pending().map { it.id })
    }

    @Test fun corruptIndexIsMovedAsideNotDeleted() {
        val dir = directory()
        File(dir, "library.bin").writeBytes(byteArrayOf(1, 2, 3))
        val library = BrinkWatchLibrary(dir)
        assertTrue(library.entries.value.isEmpty())
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("library.bin.corrupt-") })
    }

    @Test fun removeDeletesFilesAndUpdatesOfRemovedEntriesAreIgnored() {
        val library = BrinkWatchLibrary(directory())
        library.add(remote("a"), 1)
        library.audioFile("a").writeBytes(ByteArray(10)); library.partFile("a").writeBytes(ByteArray(5))
        assertEquals(10L, library.savedBytes())
        library.remove("a")
        assertFalse(library.audioFile("a").exists() || library.partFile("a").exists())
        assertFalse(library.update("a") { it.copy(positionMs = 5) })
        assertNull(library.find("a"))
    }

    @Test fun completionReplaysFromStartAndRetryOnlyTouchesFailures() {
        val library = BrinkWatchLibrary(directory())
        library.add(remote("a"), 1)
        library.savePosition("a", 99_000)
        library.markCompleted("a")
        assertEquals(0L, library.find("a")!!.resumeMs)
        library.retry("a")
        assertEquals(BrinkWatchDownloadState.Queued, library.find("a")!!.state)
        library.update("a") { it.copy(state = BrinkWatchDownloadState.Failed, failure = "Server returned 500") }
        library.retry("a")
        assertEquals("", library.find("a")!!.failure)
        assertEquals(BrinkWatchDownloadState.Queued, library.find("a")!!.state)
    }
    @Test fun phoneResumeIsSavedOnceAndReplayingClearsCompletion() {
        val dir = directory()
        val library = BrinkWatchLibrary(dir)
        library.add(remote("a"), 1, 42_000)
        assertEquals(42_000L, BrinkWatchLibrary(dir).find("a")!!.resumeMs)
        library.add(remote("a"), 2, 99_000)
        assertEquals(42_000L, library.find("a")!!.resumeMs)
        library.add(remote("b"), 3, Long.MAX_VALUE)
        assertEquals(1_800_000L, library.find("b")!!.resumeMs)
        library.markCompleted("a"); library.beginPlayback("a")
        assertFalse(library.find("a")!!.completed)
        library.savePosition("a", 8_000)
        assertEquals(8_000L, BrinkWatchLibrary(dir).find("a")!!.resumeMs)
    }

    @Test fun codecRejectsTamperedInput() {
        val bytes = BrinkWatchLibraryCodec.encode(listOf(BrinkWatchEpisode("a", "t", "s", 1, "https://x.example/a.mp3")))
        assertEquals("a", BrinkWatchLibraryCodec.decode(bytes).single().id)
        listOf(bytes + byteArrayOf(0), bytes.copyOf(bytes.size - 2), bytes.copyOf().also { it[4] = 9 }).forEach {
            try { BrinkWatchLibraryCodec.decode(it); fail() } catch (_: BrinkWatchLibraryException) {}
        }
        val twice = BrinkWatchEpisode("a", "t", "s", 1, "https://x.example/a.mp3")
        try { BrinkWatchLibraryCodec.decode(BrinkWatchLibraryCodec.encode(listOf(twice, twice))); fail() } catch (_: BrinkWatchLibraryException) {}
    }

    @Test fun storageAndFileNamesStayBounded() {
        val mb = 1024L * 1024
        assertTrue(BrinkWatchStoragePolicy.allows(100 * mb, 0, 2_000 * mb))
        assertFalse(BrinkWatchStoragePolicy.allows(100 * mb, 0, 300 * mb)) // would eat the free-space reserve
        assertFalse(BrinkWatchStoragePolicy.allows(300 * mb, 1_000 * mb, 10_000 * mb)) // over the total budget
        assertFalse(BrinkWatchStoragePolicy.allows(-1, 0, 10_000 * mb))
        val stem = BrinkWatchStoragePolicy.fileStem("https://feeds.example/ep?id=../../etc")
        assertEquals(32, stem.length)
        assertTrue(stem.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(stem, BrinkWatchStoragePolicy.fileStem("https://feeds.example/ep?id=../../etc"))
    }
}
