package club.cred.brink.wear

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkWatchTransferTest {
    private val audio = ByteArray(200_000) { (it % 251).toByte() }
    private fun part(): File = File(Files.createTempDirectory("brink-transfer").toFile(), "a.part")
    private fun transfer(max: Long = 1_000_000, space: Boolean = true, stopAfter: Int = Int.MAX_VALUE): BrinkWatchTransfer {
        var checks = 0
        return BrinkWatchTransfer(max, stopped = { ++checks > stopAfter }, hasSpace = { space }, progress = { _, _ -> })
    }
    private fun full(code: Int = 200, length: Long = audio.size.toLong()) =
        BrinkWatchResponse(code, length, -1, ByteArrayInputStream(audio))
    private fun ranged(from: Long, start: Long = from) =
        BrinkWatchResponse(206, audio.size - from, start, ByteArrayInputStream(audio, from.toInt(), audio.size - from.toInt()))

    @Test fun downloadsFromScratch() {
        val file = part()
        val requested = mutableListOf<Long>()
        val outcome = transfer().run(file) { requested += it; full() }
        assertEquals(BrinkWatchTransferOutcome.Complete(audio.size.toLong()), outcome)
        assertEquals(listOf(0L), requested)
        assertArrayEquals(audio, file.readBytes())
    }

    @Test fun resumesFromPartialFileWithRange() {
        val file = part().also { it.writeBytes(audio.copyOf(70_000)) }
        val requested = mutableListOf<Long>()
        val outcome = transfer().run(file) { requested += it; ranged(it) }
        assertEquals(listOf(70_000L), requested)
        assertEquals(BrinkWatchTransferOutcome.Complete(audio.size.toLong()), outcome)
        assertArrayEquals(audio, file.readBytes())
    }

    @Test fun serverIgnoringRangeRestartsCleanly() {
        val file = part().also { it.writeBytes(ByteArray(5_000) { 9 }) }
        assertEquals(BrinkWatchTransferOutcome.Complete(audio.size.toLong()), transfer().run(file) { full() })
        assertArrayEquals(audio, file.readBytes())
    }

    @Test fun mismatchedRangeAndStalePartsAreDiscarded() {
        val file = part().also { it.writeBytes(audio.copyOf(70_000)) }
        assertTrue(transfer().run(file) { ranged(60_000) } is BrinkWatchTransferOutcome.Failed)
        assertFalse(file.exists())
        file.writeBytes(audio.copyOf(10))
        assertTrue(transfer().run(file) { BrinkWatchResponse(416, 0, -1, ByteArrayInputStream(ByteArray(0))) } is BrinkWatchTransferOutcome.Failed)
        assertFalse(file.exists())
    }

    @Test fun enforcesSizeLimitWithAndWithoutContentLength() {
        val announced = part()
        assertEquals(BrinkWatchTransferOutcome.TooLarge, transfer(max = 1_000).run(announced) { full() })
        assertFalse(announced.exists())
        val unknown = part()
        assertEquals(BrinkWatchTransferOutcome.TooLarge, transfer(max = 50_000).run(unknown) { full(length = -1) })
        assertFalse(unknown.exists())
    }

    @Test fun stopsOnSpaceCancellationAndShortBodies() {
        assertEquals(BrinkWatchTransferOutcome.NoSpace, transfer(space = false).run(part()) { full() })
        val stopped = part()
        assertEquals(BrinkWatchTransferOutcome.Stopped, transfer(stopAfter = 2).run(stopped) { full() })
        assertTrue(stopped.length() in 1 until audio.size) // kept for resume
        assertEquals(BrinkWatchTransferOutcome.Failed("Download ended early"),
            transfer().run(part()) { full(length = audio.size + 10L) })
        assertEquals(BrinkWatchTransferOutcome.Failed("Server returned 404"), transfer().run(part()) { full(code = 404) })
    }

    @Test fun rejectsPlaylistsEvenWhenTheServerReportsAnOpaqueMimeType() {
        val manifest = "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()
        val fromScratch = part()
        val typed = part()
        val resumed = part().also { it.writeBytes(manifest) }
        assertEquals(BrinkWatchTransferOutcome.StreamOnly, transfer().run(fromScratch) {
            BrinkWatchResponse(200, manifest.size.toLong(), -1, ByteArrayInputStream(manifest), "application/octet-stream")
        })
        assertEquals(BrinkWatchTransferOutcome.StreamOnly, transfer().run(typed) {
            BrinkWatchResponse(200, audio.size.toLong(), -1, ByteArrayInputStream(audio), "application/vnd.apple.mpegurl; charset=UTF-8")
        })
        assertEquals(BrinkWatchTransferOutcome.StreamOnly, transfer().run(resumed) { ranged(it) })
        assertFalse(fromScratch.exists() || typed.exists() || resumed.exists())
        assertFalse(BrinkWatchDownloadPolicy.retryable(BrinkWatchTransferOutcome.StreamOnly, 0))
    }

    @Test fun parsesContentRange() {
        assertEquals(100L, BrinkWatchResponse.rangeStart("bytes 100-199/1000"))
        assertEquals(0L, BrinkWatchResponse.rangeStart("bytes 0-9/*"))
        assertEquals(-1L, BrinkWatchResponse.rangeStart("items 1-2/3"))
        assertEquals(-1L, BrinkWatchResponse.rangeStart(null))
    }

    @Test fun retryPolicyIsBounded() {
        val transient = BrinkWatchTransferOutcome.Failed("Server returned 503")
        assertTrue(BrinkWatchDownloadPolicy.retryable(transient, 0))
        assertFalse(BrinkWatchDownloadPolicy.retryable(transient, BrinkWatchDownloadPolicy.MAX_ATTEMPTS - 1))
        assertFalse(BrinkWatchDownloadPolicy.retryable(BrinkWatchTransferOutcome.TooLarge, 0))
        assertFalse(BrinkWatchDownloadPolicy.retryable(BrinkWatchTransferOutcome.NoSpace, 0))
        assertTrue(BrinkWatchDownloadPolicy.retryable(BrinkWatchTransferOutcome.Stopped, 99))
        assertEquals("Too large for the watch", BrinkWatchDownloadPolicy.failureText(BrinkWatchTransferOutcome.TooLarge))
    }
}
