package club.cred.brink.wear.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BrinkWearCodecTest {
    private fun episode(index: Int, url: String = "https://cdn.example.com/$index.mp3") =
        BrinkRemoteEpisode("ep-$index", "Episode $index", "Show", 60_000L * index, url)

    private val full = BrinkRemoteState(
        BrinkRemotePhase.Playing, episode(0), positionMs = 12_345, durationMs = 3_600_000, speed = 1.5f,
        upNext = List(BrinkWearProtocol.MAX_UP_NEXT) { episode(it + 1) }, upNextTotal = 42, offline = true,
    )

    @Test fun stateRoundTripsExactly() {
        assertEquals(full, BrinkWearCodec.decodeState(BrinkWearCodec.encodeState(full)))
        assertEquals(BrinkRemoteState.EMPTY, BrinkWearCodec.decodeState(BrinkWearCodec.encodeState(BrinkRemoteState.EMPTY)))
        val restoring = BrinkRemoteState(BrinkRemotePhase.Restoring)
        assertEquals(restoring, BrinkWearCodec.decodeState(BrinkWearCodec.encodeState(restoring)))
    }

    @Test fun commandsAndRequestsRoundTrip() {
        BrinkRemoteCommand.entries.forEach { assertEquals(it, BrinkWearCodec.decodeCommand(BrinkWearCodec.encodeCommand(it))) }
        assertTrue(BrinkWearCodec.isStateRequest(BrinkWearCodec.encodeStateRequest()))
        assertFalse(BrinkWearCodec.isStateRequest(BrinkWearCodec.encodeCommand(BrinkRemoteCommand.Play)))
        assertFalse(BrinkWearCodec.isStateRequest(ByteArray(0)))
    }

    @Test fun worstCasePayloadStaysUnderTheBudget() {
        val longText = "🎧".repeat(2_000) // emoji: 4 UTF-8 bytes per surrogate pair
        val url = "https://cdn.example.com/" + "a".repeat(BrinkWearProtocol.MAX_URL - 24)
        val heavy = BrinkRemoteEpisode("i".repeat(BrinkWearProtocol.MAX_ID), longText, longText, Long.MAX_VALUE, url)
        val state = full.copy(current = heavy, upNext = List(BrinkWearProtocol.MAX_UP_NEXT) { heavy })
        val bytes = BrinkWearCodec.encodeState(state)
        assertTrue(bytes.size <= BrinkWearProtocol.MAX_PAYLOAD_BYTES)
        val decoded = BrinkWearCodec.decodeState(bytes)
        assertEquals(BrinkWearProtocol.MAX_TITLE, decoded.current!!.title.length)
        // Truncation never leaves a lone high surrogate behind.
        assertFalse(Character.isHighSurrogate(decoded.current!!.title.last()))
        assertEquals(url, decoded.current!!.audioUrl)
    }

    @Test fun nonHttpsAudioIsDroppedOnEncode() {
        val state = full.copy(current = episode(0, "http://plain.example.com/a.mp3"),
            upNext = listOf(episode(1, "content://local/file"), episode(2, "")))
        val decoded = BrinkWearCodec.decodeState(BrinkWearCodec.encodeState(state))
        assertEquals("", decoded.current!!.audioUrl)
        assertFalse(decoded.current!!.downloadable)
        assertTrue(decoded.upNext.none { it.downloadable })
    }

    @Test fun strictDecodingRejectsMalformedInput() {
        val valid = BrinkWearCodec.encodeState(full)
        assertRejected(valid.copyOf(valid.size - 1)) // truncated
        assertRejected(valid + byteArrayOf(0)) // trailing
        assertRejected(valid.copyOf().also { it[0] = 0 }) // magic
        assertRejected(valid.copyOf().also { it[2] = 2 }) // version
        assertRejected(valid.copyOf().also { it[3] = 2 }) // kind
        assertRejected(valid.copyOf().also { it[4] = 99 }) // phase
        assertRejected(ByteArray(BrinkWearProtocol.MAX_PAYLOAD_BYTES + 1))
        val command = BrinkWearCodec.encodeCommand(BrinkRemoteCommand.Pause)
        try { BrinkWearCodec.decodeCommand(command.copyOf().also { it[4] = 77 }); fail() } catch (_: BrinkWearProtocolException) {}
        try { BrinkWearCodec.decodeCommand(valid); fail() } catch (_: BrinkWearProtocolException) {}
    }

    @Test fun rejectsPhaseWithoutMatchingEpisode() {
        // An Empty phase that still carries an episode is internally inconsistent.
        val bytes = BrinkWearCodec.encodeState(full).copyOf().also { it[4] = 0 }
        assertRejected(bytes)
    }

    @Test fun projectionAdvancesOnlyWhilePlayingAndIsBounded() {
        assertEquals(12_345 + 3_000L, full.projectedPosition(2_000))
        assertEquals(12_345L, full.copy(phase = BrinkRemotePhase.Paused).projectedPosition(10_000))
        assertEquals(12_345L, full.projectedPosition(-5))
        assertEquals(12_345 + 90_000L, full.projectedPosition(10_000_000)) // capped at 60s × 1.5
        assertEquals(3_600_000L, full.copy(positionMs = 3_599_000).projectedPosition(30_000))
    }

    @Test fun httpsCheckIsStrict() {
        assertTrue(BrinkWearText.isHttpsUrl("https://a.example/x.mp3"))
        assertFalse(BrinkWearText.isHttpsUrl("https://a.example/x y.mp3"))
        assertFalse(BrinkWearText.isHttpsUrl("ftp://a.example/x.mp3"))
        assertFalse(BrinkWearText.isHttpsUrl("https://"))
    }

    private fun assertRejected(bytes: ByteArray) {
        try { BrinkWearCodec.decodeState(bytes); fail("Accepted malformed payload") } catch (_: BrinkWearProtocolException) {}
    }
}
