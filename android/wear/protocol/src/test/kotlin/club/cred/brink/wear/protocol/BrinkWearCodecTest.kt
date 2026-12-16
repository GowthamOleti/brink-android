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

    @Test fun queuedEpisodeRequestsAndResultsAreStrictAndDoNotChangeV1TransportFrames() {
        val detached = BrinkWearPlayEpisode("queued", "")
        assertEquals(detached, BrinkWearCodec.decodePlayEpisode(BrinkWearCodec.encodePlayEpisode(detached)))
        assertTrue(runCatching { BrinkWearPlayEpisode("queued", " ") }.isFailure)
        val request = BrinkWearPlayEpisode("queued", "current")
        val bytes = BrinkWearCodec.encodePlayEpisode(request)
        assertEquals(request, BrinkWearCodec.decodePlayEpisode(bytes))
        assertTrue(runCatching { BrinkWearCodec.decodePlayEpisode(bytes + byteArrayOf(1)) }.isFailure)
        assertTrue(runCatching { BrinkWearCodec.decodePlayEpisode(bytes.copyOf(bytes.size - 1)) }.isFailure)
        assertTrue(runCatching { BrinkWearPlayEpisode("", "current") }.isFailure)
        assertTrue(runCatching { BrinkWearPlayEpisode("x".repeat(513), "current") }.isFailure)
        val result = BrinkWearResult(false, "Queue changed")
        assertEquals(result, BrinkWearCodec.decodeResult(BrinkWearCodec.encodeResult(result)))
        assertTrue(BrinkWearCodec.isStateRequest(BrinkWearCodec.encodeStateRequest()))
    }

    @Test fun handoffRejectsOutOfRangeOrMalformedPositions() {
        val handoff = BrinkWearHandoff("saved", 123_000)
        val bytes = BrinkWearCodec.encodeHandoff(handoff)
        assertEquals(handoff, BrinkWearCodec.decodeHandoff(bytes))
        listOf(bytes + byteArrayOf(0), bytes.copyOf(bytes.size - 1), BrinkWearCodec.encodeCommand(BrinkRemoteCommand.Play)).forEach {
            assertTrue(runCatching { BrinkWearCodec.decodeHandoff(it) }.isFailure)
        }
        assertTrue(runCatching { BrinkWearHandoff("saved", -1) }.isFailure)
        assertTrue(runCatching { BrinkWearHandoff("saved", 360_000_001) }.isFailure)
        assertTrue(runCatching { BrinkWearHandoff("saved\n", 0) }.isFailure)
    }

    @Test fun browsePagesAreCorrelatedBoundedAndStrict() {
        val request = BrinkWearBrowseRequest(42, BrinkWearProtocol.BROWSE_ROOT, 4)
        assertEquals(request, BrinkWearCodec.decodeBrowseRequest(BrinkWearCodec.encodeBrowseRequest(request)))
        val page = BrinkWearBrowsePage(request, listOf(BrinkWearBrowseEntry("folder", "Podcasts"), BrinkWearBrowseEntry(episode = episode(1))), 8)
        val bytes = BrinkWearCodec.encodeBrowsePage(page)
        assertEquals(page, BrinkWearCodec.decodeBrowsePage(bytes))
        listOf(bytes + byteArrayOf(0), bytes.copyOf(bytes.size - 1), BrinkWearCodec.encodeStateRequest()).forEach {
            assertTrue(runCatching { BrinkWearCodec.decodeBrowsePage(it) }.isFailure)
        }
        assertTrue(runCatching { BrinkWearBrowseRequest(1, "root", -1) }.isFailure)
        assertTrue(runCatching { BrinkWearBrowseRequest(1, "root", 51) }.isFailure)
        assertTrue(runCatching { BrinkWearBrowsePage(request, page.entries, 4) }.isFailure)
        assertTrue(runCatching { BrinkWearBrowseEntry("folder", episode = episode(1)) }.isFailure)
        assertTrue(runCatching { BrinkWearBrowsePage(request, List(5) { BrinkWearBrowseEntry("folder", "Title") }) }.isFailure)
        val heavy = episode(1).copy(id = "界".repeat(512), title = "界".repeat(200), showTitle = "界".repeat(160),
            audioUrl = "https://a.example/" + "界".repeat(2000))
        val worst = BrinkWearBrowsePage(BrinkWearBrowseRequest(1, "界".repeat(1024)), List(4) { BrinkWearBrowseEntry(episode = heavy) })
        assertTrue(BrinkWearCodec.encodeBrowsePage(worst).size < BrinkWearProtocol.MAX_PAYLOAD_BYTES)
    }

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
