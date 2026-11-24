package club.cred.brink.wear.protocol

import org.junit.Assert.*
import org.junit.Test

class BrinkWearPeerCodecTest {
    private fun stamp(position: Long = 100, token: String = "a".repeat(64), complete: Boolean = false,
        generation: String = "generation") = BrinkPeerStamp(generation, token, position, complete)
    private fun change(position: Long = 150) = BrinkPeerChange("episode", "replica-1", 2, position, false, 50, 0, stamp(), true)

    @Test fun syncRoundTripsEveryFieldAndKeepsPrivateAudioOffTheWire() {
        val request = BrinkPeerRequest.Sync(listOf(change()))
        assertEquals(request, BrinkWearPeerCodec.request(BrinkWearPeerCodec.request(request)))
        val reply = BrinkPeerResponse.Sync(listOf(BrinkPeerProgress("episode", "replica-1", 2, BrinkPeerStatus.Ok, stamp(150),
            BrinkRemoteEpisode("episode", "Title", "Show", 1000, "content://private/audio"))))
        val decoded = BrinkWearPeerCodec.response(BrinkWearPeerCodec.response(reply)) as BrinkPeerResponse.Sync
        assertEquals("", decoded.entries.single().episode!!.audioUrl)
        assertEquals(stamp(150), decoded.entries.single().stamp)
        assertEquals(2L, decoded.entries.single().sequence)
    }

    @Test fun fileFramesAreBoundedAndCorrelated() {
        val info = BrinkPeerRequest.FileInfo("episode")
        assertEquals(info, BrinkWearPeerCodec.request(BrinkWearPeerCodec.request(info)))
        val request = BrinkPeerRequest.Chunk("episode", "b".repeat(64), 32768)
        assertEquals(request, BrinkWearPeerCodec.request(BrinkWearPeerCodec.request(request)))
        val chunk = BrinkPeerResponse.Chunk(request.id, request.digest, request.offset, ByteArray(32768) { it.toByte() })
        val frame = BrinkWearPeerCodec.response(chunk)
        assertTrue(frame.size < BrinkWearProtocol.MAX_PAYLOAD_BYTES)
        val decoded = BrinkWearPeerCodec.response(frame) as BrinkPeerResponse.Chunk
        assertEquals(request.offset, decoded.offset)
        assertEquals(request.digest, decoded.digest)
        assertArrayEquals(chunk.bytes, decoded.bytes)
        assertThrows(IllegalArgumentException::class.java) { chunk.copy(bytes = ByteArray(32769)) }
        assertThrows(IllegalArgumentException::class.java) { BrinkPeerResponse.FileInfo("episode", 0, request.digest) }
    }

    @Test fun rejectsWrongKindsTruncationTrailingDataOversizeAndInvalidUtf8() {
        val bytes = BrinkWearPeerCodec.request(BrinkPeerRequest.FileInfo("a"))
        val invalidUtf8 = bytes.copyOf().also { it[it.lastIndex] = 0xff.toByte() }
        for (bad in listOf(bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0), ByteArray(50000), invalidUtf8,
            bytes.copyOf().also { it[4] = 2 }, bytes.copyOf().also { it[5] = 99 })) {
            assertThrows(BrinkWearProtocolException::class.java) { BrinkWearPeerCodec.request(bad) }
        }
        assertThrows(BrinkWearProtocolException::class.java) { BrinkWearPeerCodec.response(bytes) }
        val sync = BrinkWearPeerCodec.request(BrinkPeerRequest.Sync(listOf(change())))
        assertThrows(BrinkWearProtocolException::class.java) { BrinkWearPeerCodec.request(sync.copyOf().also { it[it.lastIndex] = 2 }) }
    }

    @Test fun rejectsDuplicateIdsAndUnboundedCounters() {
        assertThrows(IllegalArgumentException::class.java) { BrinkPeerRequest.Sync(listOf(change(), change())) }
        assertThrows(IllegalArgumentException::class.java) { BrinkPeerRequest.Sync(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { change().copy(sequence = -1) }
        assertThrows(IllegalArgumentException::class.java) { change().copy(baseListenedMs = 51) }
        assertThrows(IllegalArgumentException::class.java) { change().copy(positionMs = Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { BrinkPeerRequest.FileInfo("../x\n") }
    }

    @Test fun unchangedBaselineAllowsARewindButConcurrentRewindsNeedAChoice() {
        val rewind = change(10)
        assertEquals(BrinkPeerStatus.Ok, BrinkPeerMerge.decide(rewind, stamp(), false))
        assertEquals(10L to false, BrinkPeerMerge.merged(rewind, stamp()))
        assertEquals(BrinkPeerStatus.Conflict, BrinkPeerMerge.decide(rewind, stamp(200, "b".repeat(64)), false))
    }

    @Test fun concurrentForwardListeningMergesWithoutMovingEitherDeviceBackward() {
        val remote = stamp(200, "b".repeat(64))
        assertEquals(BrinkPeerStatus.Ok, BrinkPeerMerge.decide(change(), remote, false))
        assertEquals(200L to false, BrinkPeerMerge.merged(change(), remote))
        assertEquals(BrinkPeerStatus.Busy, BrinkPeerMerge.decide(change(), remote, true))
    }

    @Test fun restoreOrUnknownBaselineConflictsUntilAnExplicitChoice() {
        val restored = stamp(generation = "after-restore")
        assertEquals(BrinkPeerStatus.Conflict, BrinkPeerMerge.decide(change(), restored, false))
        assertEquals(BrinkPeerStatus.Conflict, BrinkPeerMerge.decide(change().copy(base = null), stamp(), false))
        val chosen = change(10).copy(force = true)
        assertEquals(BrinkPeerStatus.Ok, BrinkPeerMerge.decide(chosen, restored, false))
        assertEquals(10L to false, BrinkPeerMerge.merged(chosen, restored))
        assertEquals(BrinkPeerStatus.Busy, BrinkPeerMerge.decide(chosen, restored, true))
        assertEquals(BrinkPeerStatus.Ok, BrinkPeerMerge.decide(change().copy(dirty = false), restored, true))
    }
}
