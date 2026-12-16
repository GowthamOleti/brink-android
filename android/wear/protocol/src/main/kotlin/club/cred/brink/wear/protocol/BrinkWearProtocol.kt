package club.cred.brink.wear.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.util.Base64

/**
 * Data Layer contract between the Brink phone app and the Brink watch app.
 *
 * The watch is a remote for the phone's single playback service: it asks for a small snapshot and
 * sends transport commands. There is no library sync here; the snapshot carries at most
 * [BrinkWearProtocol.MAX_UP_NEXT] queued episodes so payloads stay far below the Data Layer message limit.
 */
object BrinkWearProtocol {
    const val VERSION = 1
    const val STATE_REQUEST_PATH = "/brink/wear/v1/state-request"
    const val STATE_PATH = "/brink/wear/v1/state"
    const val COMMAND_PATH = "/brink/wear/v1/command"
    const val QUEUE_CAPABILITY = "brink_phone_queue_v2"
    const val NEXT_PATH = "/brink/wear/v1/queue-next"
    const val REMOVE_PATH = "/brink/wear/v1/queue-remove"
    const val PLAY_EPISODE_PATH = "/brink/wear/v1/play-episode"
    const val HANDOFF_PATH = "/brink/wear/v1/handoff"
    const val RESULT_PATH = "/brink/wear/v1/result"
    const val BROWSE_REQUEST_PATH = "/brink/wear/v1/browse-request"
    const val BROWSE_PAGE_PATH = "/brink/wear/v1/browse-page"
    /** Declared by the phone app (res/values/wear.xml) so the watch only talks to nodes running Brink. */
    const val PHONE_CAPABILITY = "brink_phone_remote"
    const val TAKEOVER_PATH = "/brink/wear/v2/takeover"
    const val TAKEOVER_CAPABILITY = "brink_phone_takeover_v2"
    const val PHONE_ACTIONS_CAPABILITY = "brink_phone_actions_v1"
    const val PHONE_BROWSE_CAPABILITY = "brink_phone_browse_v1"
    const val PHONE_SEARCH_CAPABILITY = "brink_phone_search_v1"
    const val BROWSE_ROOT = "brink:auto:v1:root"
    const val MAX_BROWSE_NODE = 1024
    const val BROWSE_PAGE_SIZE = 4
    /** Declared by the watch app so the phone can tell whether a Brink watch is reachable. */
    const val VISIBLE_REMOTE = "brink_watch_visible_v1"
    const val WATCH_CAPABILITY = "brink_watch"

    const val MAX_UP_NEXT = 10
    const val MAX_ID = 512
    const val MAX_TITLE = 200
    const val MAX_SHOW_TITLE = 160
    const val MAX_URL = 2048
    /** Data Layer messages are limited to about 100KB; stay well under it. */
    const val MAX_PAYLOAD_BYTES = 48 * 1024

    internal const val MAGIC_0 = 0x42 // 'B'
    internal const val MAGIC_1 = 0x57 // 'W'
    internal const val KIND_STATE = 1
    internal const val KIND_COMMAND = 2
    internal const val KIND_STATE_REQUEST = 3
    internal const val KIND_PLAY_EPISODE = 4
    internal const val KIND_RESULT = 5
    internal const val KIND_HANDOFF = 6
    internal const val KIND_BROWSE_REQUEST = 7
    internal const val KIND_BROWSE_PAGE = 8

    /** Search is an opaque node in the existing bounded browse protocol. */
    fun searchNode(text: String): String? {
        val query = text.trim().takeIf { it.length in 1..160 && it.none(Char::isISOControl) } ?: return null
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(query.toByteArray(Charsets.UTF_8))
        return "brink:auto:v1:search:$encoded:0:0"
    }
}

enum class BrinkRemotePhase(internal val wire: Int) {
    Empty(0), Paused(1), Playing(2), Buffering(3), Error(4), Restoring(5);
    val hasEpisode: Boolean get() = this != Empty && this != Restoring
    /** True when the next press of the primary control should pause rather than play. */
    val pauses: Boolean get() = this == Playing || this == Buffering
    companion object { internal fun of(wire: Int) = entries.firstOrNull { it.wire == wire } }
}

enum class BrinkRemoteCommand(internal val wire: Int) {
    Play(1), Pause(2), SkipBack(3), SkipForward(4);
    companion object { internal fun of(wire: Int) = entries.firstOrNull { it.wire == wire } }
}

data class BrinkRemoteEpisode(
    val id: String,
    val title: String,
    val showTitle: String,
    val durationMs: Long,
    /** Publisher HTTPS enclosure, or empty when the episode cannot be fetched by the watch (local files, http). */
    val audioUrl: String,
) {
    val downloadable: Boolean get() = BrinkWearText.isHttpsUrl(audioUrl)
}

data class BrinkRemoteState(
    val phase: BrinkRemotePhase,
    val current: BrinkRemoteEpisode? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val upNext: List<BrinkRemoteEpisode> = emptyList(),
    /** Full pending count on the phone; only the first [BrinkWearProtocol.MAX_UP_NEXT] are sent. */
    val upNextTotal: Int = upNext.size,
    val offline: Boolean = false,
) {
    init {
        require(phase.hasEpisode == (current != null)) { "Phase $phase does not match the current episode" }
        require(positionMs >= 0 && durationMs >= 0) { "Negative time" }
        require(speed.isFinite() && speed in MIN_SPEED..MAX_SPEED) { "Invalid speed" }
        require(upNext.size <= BrinkWearProtocol.MAX_UP_NEXT && upNextTotal >= upNext.size) { "Invalid Up Next window" }
    }

    /** Position the watch should draw [elapsedMs] after the snapshot arrived. Paused/errored state does not advance. */
    fun projectedPosition(elapsedMs: Long, connected: Boolean = false): Long {
        val base = positionMs
        if (phase != BrinkRemotePhase.Playing) return clamp(base)
        val limit = if (connected) 360_000_000L else MAX_PROJECTION_MS
        val advance = (elapsedMs.coerceIn(0, limit) * speed).toLong()
        return clamp(base + advance.coerceAtMost(Long.MAX_VALUE - base))
    }
    private fun clamp(value: Long) = if (durationMs > 0) value.coerceIn(0, durationMs) else value.coerceAtLeast(0)

    companion object {
        const val MIN_SPEED = .25f
        const val MAX_SPEED = 5f
        /** A watch that stops hearing from the phone should not keep inventing progress for long. */
        const val MAX_PROJECTION_MS = 60_000L
        val EMPTY = BrinkRemoteState(BrinkRemotePhase.Empty)
    }
}

object BrinkWearText {
    /** Truncates by code point so a surrogate pair is never split. */
    fun bounded(value: String, maximum: Int): String {
        if (value.length <= maximum) return value
        var end = maximum
        if (end > 0 && Character.isHighSurrogate(value[end - 1])) end--
        return value.substring(0, end)
    }
    fun isHttpsUrl(value: String): Boolean = value.length in 9..BrinkWearProtocol.MAX_URL &&
        value.startsWith("https://", ignoreCase = true) && value.none { it.isWhitespace() || it.isISOControl() }
}

class BrinkWearProtocolException(message: String) : IOException(message)

data class BrinkWearPlayEpisode(val episodeId: String, val expectedCurrentId: String) {
    // Empty expectedCurrentId explicitly targets a detached queue.
    init {
        fun valid(id: String) = id.isNotBlank() && id.length <= BrinkWearProtocol.MAX_ID && id.none(Char::isISOControl)
        require(valid(episodeId) && (expectedCurrentId.isEmpty() || valid(expectedCurrentId)))
    }
}
data class BrinkWearHandoff(val episodeId: String, val positionMs: Long) {
    init { require(episodeId.isNotBlank() && episodeId.length <= BrinkWearProtocol.MAX_ID && episodeId.none(Char::isISOControl) && positionMs in 0..360_000_000L) }
}
data class BrinkWearResult(val success: Boolean, val message: String = "")

data class BrinkWearBrowseRequest(val requestId: Int, val parentId: String, val offset: Int = 0) {
    init { require(requestId >= 0 && parentId.isNotBlank() && parentId.length <= BrinkWearProtocol.MAX_BROWSE_NODE &&
        parentId.none(Char::isISOControl) && offset in 0..50) }
}
/** Exactly one folder or playable episode. No artwork, rich descriptions or local file paths. */
data class BrinkWearBrowseEntry(val folderId: String = "", val title: String = "", val episode: BrinkRemoteEpisode? = null) {
    init {
        require(if (episode == null) folderId.isNotBlank() && folderId.length <= BrinkWearProtocol.MAX_BROWSE_NODE && folderId.none(Char::isISOControl)
            else folderId.isEmpty() && episode.id.isNotBlank() && episode.id.length <= BrinkWearProtocol.MAX_ID && episode.id.none(Char::isISOControl))
    }
}
data class BrinkWearBrowsePage(val request: BrinkWearBrowseRequest, val entries: List<BrinkWearBrowseEntry>,
    val nextOffset: Int = -1, val error: String = "") {
    init { require(entries.size <= BrinkWearProtocol.BROWSE_PAGE_SIZE && (nextOffset == -1 || nextOffset in (request.offset + 1)..50)) }
}

/** Strict, versioned binary codec. Decoding rejects unknown kinds/enums, oversized fields and trailing bytes. */
object BrinkWearCodec {
    fun encodeBrowseRequest(request: BrinkWearBrowseRequest): ByteArray = frame(BrinkWearProtocol.KIND_BROWSE_REQUEST) { browseRequest(request) }
    fun decodeBrowseRequest(bytes: ByteArray): BrinkWearBrowseRequest = read(bytes, BrinkWearProtocol.KIND_BROWSE_REQUEST) { browseRequest() }
    fun encodeBrowsePage(page: BrinkWearBrowsePage): ByteArray = frame(BrinkWearProtocol.KIND_BROWSE_PAGE) {
        browseRequest(page.request); writeInt(page.nextOffset); text(page.error, 200); writeByte(page.entries.size)
        page.entries.forEach { entry ->
            writeBoolean(entry.episode != null)
            if (entry.episode != null) episode(entry.episode)
            else { text(entry.folderId, BrinkWearProtocol.MAX_BROWSE_NODE); text(entry.title, BrinkWearProtocol.MAX_TITLE) }
        }
    }
    fun decodeBrowsePage(bytes: ByteArray): BrinkWearBrowsePage = read(bytes, BrinkWearProtocol.KIND_BROWSE_PAGE) {
        val request = browseRequest(); val next = readInt(); val error = text(200); val count = readUnsignedByte()
        if (count > BrinkWearProtocol.BROWSE_PAGE_SIZE) throw BrinkWearProtocolException("Browse page too large")
        try {
            BrinkWearBrowsePage(request, List(count) {
                if (readBoolean()) BrinkWearBrowseEntry(episode = episode())
                else BrinkWearBrowseEntry(text(BrinkWearProtocol.MAX_BROWSE_NODE), text(BrinkWearProtocol.MAX_TITLE))
            }, next, error)
        } catch (_: IllegalArgumentException) { throw BrinkWearProtocolException("Invalid browse page") }
    }
    private fun DataOutputStream.browseRequest(request: BrinkWearBrowseRequest) {
        writeInt(request.requestId); text(request.parentId, BrinkWearProtocol.MAX_BROWSE_NODE); writeInt(request.offset)
    }
    private fun DataInputStream.browseRequest(): BrinkWearBrowseRequest = try {
        BrinkWearBrowseRequest(readInt(), text(BrinkWearProtocol.MAX_BROWSE_NODE), readInt())
    } catch (_: IllegalArgumentException) { throw BrinkWearProtocolException("Invalid browse request") }
    fun encodeHandoff(request: BrinkWearHandoff): ByteArray = frame(BrinkWearProtocol.KIND_HANDOFF) {
        text(request.episodeId, BrinkWearProtocol.MAX_ID); writeLong(request.positionMs)
    }
    fun decodeHandoff(bytes: ByteArray): BrinkWearHandoff = read(bytes, BrinkWearProtocol.KIND_HANDOFF) {
        try { BrinkWearHandoff(text(BrinkWearProtocol.MAX_ID), readLong()) }
        catch (_: IllegalArgumentException) { throw BrinkWearProtocolException("Invalid handoff") }
    }
    fun encodePlayEpisode(request: BrinkWearPlayEpisode): ByteArray = frame(BrinkWearProtocol.KIND_PLAY_EPISODE) {
        text(request.episodeId, BrinkWearProtocol.MAX_ID); text(request.expectedCurrentId, BrinkWearProtocol.MAX_ID)
    }
    fun decodePlayEpisode(bytes: ByteArray): BrinkWearPlayEpisode = read(bytes, BrinkWearProtocol.KIND_PLAY_EPISODE) {
        try { BrinkWearPlayEpisode(text(BrinkWearProtocol.MAX_ID), text(BrinkWearProtocol.MAX_ID)) }
        catch (_: IllegalArgumentException) { throw BrinkWearProtocolException("Invalid episode request") }
    }
    fun encodeResult(result: BrinkWearResult): ByteArray = frame(BrinkWearProtocol.KIND_RESULT) {
        writeBoolean(result.success); text(result.message, 200)
    }
    fun decodeResult(bytes: ByteArray): BrinkWearResult = read(bytes, BrinkWearProtocol.KIND_RESULT) { BrinkWearResult(readBoolean(), text(200)) }
    fun encodeStateRequest(): ByteArray = frame(BrinkWearProtocol.KIND_STATE_REQUEST) {}

    fun isStateRequest(bytes: ByteArray): Boolean = try {
        read(bytes, BrinkWearProtocol.KIND_STATE_REQUEST) {}
        true
    } catch (_: IOException) { false }

    fun encodeCommand(command: BrinkRemoteCommand): ByteArray = frame(BrinkWearProtocol.KIND_COMMAND) { writeByte(command.wire) }

    fun decodeCommand(bytes: ByteArray): BrinkRemoteCommand = read(bytes, BrinkWearProtocol.KIND_COMMAND) {
        BrinkRemoteCommand.of(readUnsignedByte()) ?: throw BrinkWearProtocolException("Unknown command")
    }

    fun encodeState(state: BrinkRemoteState): ByteArray = frame(BrinkWearProtocol.KIND_STATE) {
        writeByte(state.phase.wire)
        writeBoolean(state.offline)
        writeLong(state.positionMs)
        writeLong(state.durationMs)
        writeFloat(state.speed)
        writeBoolean(state.current != null)
        state.current?.let { episode(it) }
        writeByte(state.upNext.size)
        state.upNext.forEach { episode(it) }
        writeInt(state.upNextTotal)
    }

    fun decodeState(bytes: ByteArray): BrinkRemoteState = read(bytes, BrinkWearProtocol.KIND_STATE) {
        val phase = BrinkRemotePhase.of(readUnsignedByte()) ?: throw BrinkWearProtocolException("Unknown phase")
        val offline = readBoolean()
        val position = readLong()
        val duration = readLong()
        val speed = readFloat()
        val current = if (readBoolean()) episode() else null
        val count = readUnsignedByte()
        if (count > BrinkWearProtocol.MAX_UP_NEXT) throw BrinkWearProtocolException("Too many queued episodes")
        val upNext = List(count) { episode() }
        val total = readInt()
        try {
            BrinkRemoteState(phase, current, position, duration, speed, upNext, total, offline)
        } catch (error: IllegalArgumentException) {
            throw BrinkWearProtocolException(error.message ?: "Invalid state")
        }
    }

    private fun DataOutputStream.episode(value: BrinkRemoteEpisode) {
        text(value.id, BrinkWearProtocol.MAX_ID)
        text(value.title, BrinkWearProtocol.MAX_TITLE)
        text(value.showTitle, BrinkWearProtocol.MAX_SHOW_TITLE)
        writeLong(value.durationMs.coerceAtLeast(0))
        text(value.audioUrl.takeIf(BrinkWearText::isHttpsUrl).orEmpty(), BrinkWearProtocol.MAX_URL)
    }

    private fun DataInputStream.episode(): BrinkRemoteEpisode {
        val id = text(BrinkWearProtocol.MAX_ID)
        if (id.isBlank()) throw BrinkWearProtocolException("Blank episode ID")
        val title = text(BrinkWearProtocol.MAX_TITLE)
        val show = text(BrinkWearProtocol.MAX_SHOW_TITLE)
        val duration = readLong()
        if (duration < 0) throw BrinkWearProtocolException("Negative duration")
        val url = text(BrinkWearProtocol.MAX_URL)
        if (url.isNotEmpty() && !BrinkWearText.isHttpsUrl(url)) throw BrinkWearProtocolException("Audio URL must be HTTPS")
        return BrinkRemoteEpisode(id, title, show, duration, url)
    }

    private fun DataOutputStream.text(value: String, maximum: Int) {
        val bytes = BrinkWearText.bounded(value, maximum).toByteArray(Charsets.UTF_8)
        writeShort(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.text(maximum: Int): String {
        val size = readUnsignedShort()
        // UTF-8 uses at most three bytes per UTF-16 unit, so this bounds the read before decoding.
        if (size > maximum * 3) throw BrinkWearProtocolException("Text field too long")
        val bytes = ByteArray(size).also(::readFully)
        val decoder = Charsets.UTF_8.newDecoder()
        val value = try { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
            catch (_: java.nio.charset.CharacterCodingException) { throw BrinkWearProtocolException("Malformed text") }
        if (value.length > maximum) throw BrinkWearProtocolException("Text field too long")
        return value
    }

    private fun frame(kind: Int, body: DataOutputStream.() -> Unit): ByteArray {
        val buffer = ByteArrayOutputStream(256)
        DataOutputStream(buffer).use { out ->
            out.writeByte(BrinkWearProtocol.MAGIC_0)
            out.writeByte(BrinkWearProtocol.MAGIC_1)
            out.writeByte(BrinkWearProtocol.VERSION)
            out.writeByte(kind)
            out.body()
        }
        return buffer.toByteArray().also {
            check(it.size <= BrinkWearProtocol.MAX_PAYLOAD_BYTES) { "Wear payload exceeds ${BrinkWearProtocol.MAX_PAYLOAD_BYTES} bytes" }
        }
    }

    private fun <T> read(bytes: ByteArray, kind: Int, body: DataInputStream.() -> T): T {
        if (bytes.size > BrinkWearProtocol.MAX_PAYLOAD_BYTES) throw BrinkWearProtocolException("Payload too large")
        try {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readUnsignedByte() != BrinkWearProtocol.MAGIC_0 || input.readUnsignedByte() != BrinkWearProtocol.MAGIC_1)
                    throw BrinkWearProtocolException("Not a Brink Wear payload")
                if (input.readUnsignedByte() != BrinkWearProtocol.VERSION) throw BrinkWearProtocolException("Unsupported version")
                if (input.readUnsignedByte() != kind) throw BrinkWearProtocolException("Unexpected payload kind")
                val value = input.body()
                if (input.read() != -1) throw BrinkWearProtocolException("Trailing bytes")
                return value
            }
        } catch (_: EOFException) {
            throw BrinkWearProtocolException("Truncated payload")
        }
    }
}
