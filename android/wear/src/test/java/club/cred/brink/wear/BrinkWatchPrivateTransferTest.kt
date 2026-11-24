package club.cred.brink.wear

import club.cred.brink.wear.protocol.*
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrinkWatchPrivateTransferTest {
    private fun library() = BrinkWatchLibrary(Files.createTempDirectory("brink-private-test").toFile()).apply {
        add(BrinkRemoteEpisode("episode", "Title", "Show", 60000, ""), 1, phoneTransfer = true)
    }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private class Phone(val bytes: ByteArray) {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val offsets = mutableListOf<Long>()
        fun call(request: BrinkPeerRequest): BrinkPeerResponse = when (request) {
            is BrinkPeerRequest.FileInfo -> BrinkPeerResponse.FileInfo(request.id, bytes.size.toLong(), hash)
            is BrinkPeerRequest.Chunk -> {
                offsets += request.offset
                BrinkPeerResponse.Chunk(request.id, hash, request.offset,
                    bytes.copyOfRange(request.offset.toInt(), minOf(bytes.size, request.offset.toInt() + BrinkWearPeerProtocol.CHUNK_BYTES)))
            }
            else -> error("Unexpected request")
        }
    }

    @Test fun streamsPrivateAudioInBoundedChunksAndVerifiesBeforePublishing() = runBlocking {
        val library = library(); val entry = library.find("episode")!!
        val phone = Phone(ByteArray(70001) { (it % 251).toByte() })
        val result = BrinkWatchPrivateTransfer(library).run(entry) { phone.call(it) }
        assertEquals(BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Complete(70001)), result)
        assertEquals(listOf(0L, 32768L, 65536L), phone.offsets)
        assertFalse(library.audioFile(entry.id).exists())
        assertTrue(library.publishDownloaded(entry, 70001))
        assertArrayEquals(phone.bytes, library.audioFile(entry.id).readBytes())
        assertEquals(BrinkWatchDownloadState.Ready, library.find(entry.id)!!.state)
        assertEquals("", library.find(entry.id)!!.audioUrl)
    }

    @Test fun interruptedCopiesResumeOnlyFromTheSameVerifiedSource() = runBlocking {
        val library = library(); val phone = Phone(ByteArray(70001) { it.toByte() })
        val interrupted = BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) { request ->
            if (request is BrinkPeerRequest.Chunk && request.offset >= 32768) BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)
            else phone.call(request)
        }
        assertTrue((interrupted as BrinkWatchPrivateResult.Finished).outcome is BrinkWatchTransferOutcome.Failed)
        assertEquals(32768L, library.partFile("episode").length())
        phone.offsets.clear()
        val reopened = BrinkWatchLibrary(library.audioFile("episode").parentFile!!)
        val result = BrinkWatchPrivateTransfer(reopened).run(reopened.find("episode")!!) { phone.call(it) }
        assertEquals(BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Complete(70001)), result)
        assertEquals(listOf(32768L, 65536L), phone.offsets)
        assertArrayEquals(phone.bytes, reopened.partFile("episode").readBytes())
    }

    @Test fun aChangedSourceDiscardsTheOldPartialInsteadOfConcatenating() = runBlocking {
        val library = library()
        val stale = ByteArray(40000) { 1 }; val phone = Phone(ByteArray(50000) { 2 })
        library.partFile("episode").writeBytes(stale)
        library.update("episode") { it.copy(transferDigest = digest(stale), transferSize = stale.size.toLong()) }
        val result = BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) { phone.call(it) }
        assertEquals(BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Complete(50000)), result)
        assertEquals(0L, phone.offsets.first())
        assertArrayEquals(phone.bytes, library.partFile("episode").readBytes())
    }

    @Test fun corruptBytesNeverBecomePlayable() = runBlocking {
        val library = library(); val phone = Phone(ByteArray(70001) { it.toByte() })
        val result = BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) { request ->
            phone.call(request).let { if (it is BrinkPeerResponse.Chunk) it.copy(bytes = it.bytes.copyOf().also { bytes -> bytes[0] = (bytes[0] + 1).toByte() }) else it }
        }
        assertTrue((result as BrinkWatchPrivateResult.Finished).outcome is BrinkWatchTransferOutcome.Failed)
        assertFalse(library.audioFile("episode").exists())
        assertFalse(library.partFile("episode").exists())
    }

    @Test fun wrongOffsetsAndWrongEpisodesAreRejectedBeforeWriting() = runBlocking {
        val library = library(); val phone = Phone(ByteArray(40000))
        val result = BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) { request ->
            phone.call(request).let { if (it is BrinkPeerResponse.Chunk) it.copy(offset = 1) else it }
        }
        assertTrue((result as BrinkWatchPrivateResult.Finished).outcome is BrinkWatchTransferOutcome.Failed)
        assertEquals(0L, library.partFile("episode").length())
        val wrong = BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) {
            BrinkPeerResponse.FileInfo("other-episode", 1, phone.hash)
        }
        assertTrue((wrong as BrinkWatchPrivateResult.Finished).outcome is BrinkWatchTransferOutcome.Failed)
    }

    @Test fun removingAndResavingDuringTransferCannotTouchTheNewCopy() = runBlocking {
        val library = library(); val old = library.find("episode")!!; val phone = Phone(ByteArray(70001))
        var replaced = false
        val result = BrinkWatchPrivateTransfer(library).run(old) { request ->
            if (request is BrinkPeerRequest.Chunk && !replaced) {
                replaced = true; library.remove("episode")
                library.add(BrinkRemoteEpisode("episode", "Replacement", "Show", 60000, ""), 2, phoneTransfer = true)
                library.partFile("episode").writeBytes(byteArrayOf(9))
            }
            phone.call(request)
        }
        assertEquals(BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Stopped), result)
        assertArrayEquals(byteArrayOf(9), library.partFile("episode").readBytes())
        assertEquals("Replacement", library.find("episode")!!.title)
        assertNotEquals(old.replica, library.find("episode")!!.replica)
    }

    @Test fun longRunningCopiesYieldAndResumeFromTheDurablePartial() = runBlocking {
        val library = library(); val phone = Phone(ByteArray(70001)); var time = 0L
        val result = BrinkWatchPrivateTransfer(library) { time }.run(library.find("episode")!!) { request ->
            phone.call(request).also { if (request is BrinkPeerRequest.Chunk) time += 120001 }
        }
        assertEquals(BrinkWatchPrivateResult.Continue, result)
        assertEquals(32768L, library.partFile("episode").length())
        assertEquals(32768L, library.find("episode")!!.downloadedBytes)
        phone.offsets.clear()
        BrinkWatchPrivateTransfer(library).run(library.find("episode")!!) { phone.call(it) }
        assertEquals(32768L, phone.offsets.first())
    }
}
