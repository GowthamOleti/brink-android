package club.cred.brink.wear.protocol

import java.io.*

/** Paired-device RPC only. No URL, private path, credential or clock-based conflict authority. */
object BrinkWearPeerProtocol {
    const val PATH = "/brink/wear/v2/peer"
    const val CAPABILITY = "brink_phone_peer_v2"
    const val MAX_EPISODES = 5
    const val CHUNK_BYTES = 32 * 1024
    const val MAX_FILE_BYTES = 400L * 1024 * 1024
    const val MAX_TIME_MS = 360_000_000L
    fun id(value: String) = value.isNotBlank() && value.length <= 512 && value.none(Char::isISOControl)
    fun digest(value: String) = value.matches(Regex("[a-f0-9]{64}"))
}

data class BrinkPeerStamp(val generation: String, val token: String, val positionMs: Long, val completed: Boolean) {
    init { require(generation.length in 1..64 && BrinkWearPeerProtocol.digest(token) && positionMs in 0..BrinkWearPeerProtocol.MAX_TIME_MS) }
}
data class BrinkPeerChange(val id: String, val replica: String, val sequence: Long, val positionMs: Long,
    val completed: Boolean, val listenedMs: Long, val baseListenedMs: Long, val base: BrinkPeerStamp? = null,
    val dirty: Boolean = false, val force: Boolean = false) {
    init {
        require(BrinkWearPeerProtocol.id(id) && replica.matches(Regex("[a-zA-Z0-9-]{1,64}")) && sequence >= 0 &&
            positionMs in 0..BrinkWearPeerProtocol.MAX_TIME_MS && listenedMs >= 0 && baseListenedMs in 0..listenedMs && (!force || dirty))
    }
}
enum class BrinkPeerStatus { Ok, Busy, Conflict, Missing, Unavailable, Changed }
data class BrinkPeerProgress(val id: String, val replica: String, val sequence: Long, val status: BrinkPeerStatus,
    val stamp: BrinkPeerStamp? = null, val episode: BrinkRemoteEpisode? = null)
sealed interface BrinkPeerRequest {
    data class Sync(val changes: List<BrinkPeerChange>) : BrinkPeerRequest {
        init { require(changes.size in 1..BrinkWearPeerProtocol.MAX_EPISODES && changes.map { it.id }.distinct().size == changes.size) }
    }
    data class FileInfo(val id: String) : BrinkPeerRequest { init { require(BrinkWearPeerProtocol.id(id)) } }
    data class Chunk(val id: String, val digest: String, val offset: Long) : BrinkPeerRequest {
        init { require(BrinkWearPeerProtocol.id(id) && BrinkWearPeerProtocol.digest(digest) && offset in 0 until BrinkWearPeerProtocol.MAX_FILE_BYTES) }
    }
}
sealed interface BrinkPeerResponse {
    data class Sync(val entries: List<BrinkPeerProgress>) : BrinkPeerResponse { init { require(entries.size in 1..5) } }
    data class FileInfo(val id: String, val size: Long, val digest: String) : BrinkPeerResponse {
        init { require(BrinkWearPeerProtocol.id(id) && size in 1..BrinkWearPeerProtocol.MAX_FILE_BYTES && BrinkWearPeerProtocol.digest(digest)) }
    }
    data class Chunk(val id: String, val digest: String, val offset: Long, val bytes: ByteArray) : BrinkPeerResponse {
        init { require(BrinkWearPeerProtocol.id(id) && BrinkWearPeerProtocol.digest(digest) && offset in 0 until BrinkWearPeerProtocol.MAX_FILE_BYTES &&
            bytes.size in 1..BrinkWearPeerProtocol.CHUNK_BYTES && offset + bytes.size <= BrinkWearPeerProtocol.MAX_FILE_BYTES) }
    }
    data class Error(val status: BrinkPeerStatus) : BrinkPeerResponse
}

/** A forward-only merge is safe; explicit rewinds/replays made on both devices require a choice. */
object BrinkPeerMerge {
    fun decide(change: BrinkPeerChange, remote: BrinkPeerStamp, busy: Boolean): BrinkPeerStatus = when {
        !change.dirty -> BrinkPeerStatus.Ok
        busy -> BrinkPeerStatus.Busy
        change.force -> BrinkPeerStatus.Ok
        change.base == null || change.base.generation != remote.generation -> BrinkPeerStatus.Conflict
        change.base.token == remote.token -> BrinkPeerStatus.Ok
        change.completed == remote.completed && change.positionMs == remote.positionMs -> BrinkPeerStatus.Ok
        !change.base.completed && change.positionMs >= change.base.positionMs && remote.positionMs >= change.base.positionMs -> BrinkPeerStatus.Ok
        else -> BrinkPeerStatus.Conflict
    }
    fun merged(change: BrinkPeerChange, remote: BrinkPeerStamp): Pair<Long, Boolean> =
        if (change.force || change.base?.token == remote.token) change.positionMs to change.completed
        else maxOf(change.positionMs, remote.positionMs) to (change.completed || remote.completed)
}

object BrinkWearPeerCodec {
    fun request(value: BrinkPeerRequest): ByteArray = frame(1) {
        when (value) {
            is BrinkPeerRequest.Sync -> { writeByte(1); writeByte(value.changes.size); value.changes.forEach { change(it) } }
            is BrinkPeerRequest.FileInfo -> { writeByte(2); text(value.id, 512) }
            is BrinkPeerRequest.Chunk -> { writeByte(3); text(value.id, 512); text(value.digest, 64); writeLong(value.offset) }
        }
    }
    fun request(bytes: ByteArray): BrinkPeerRequest = read(bytes, 1) {
        when (readUnsignedByte()) {
            1 -> BrinkPeerRequest.Sync(List(count(5)) { change() })
            2 -> BrinkPeerRequest.FileInfo(text(512))
            3 -> BrinkPeerRequest.Chunk(text(512), text(64), readLong())
            else -> throw BrinkWearProtocolException("Unknown peer request")
        }
    }
    fun response(value: BrinkPeerResponse): ByteArray = frame(2) {
        when (value) {
            is BrinkPeerResponse.Sync -> { writeByte(1); writeByte(value.entries.size); value.entries.forEach { p ->
                text(p.id, 512); text(p.replica, 64); writeLong(p.sequence); writeByte(p.status.ordinal)
                writeBoolean(p.stamp != null); p.stamp?.let { stamp(it) }
                writeBoolean(p.episode != null); p.episode?.let { e ->
                    text(e.title, 200); text(e.showTitle, 160); writeLong(e.durationMs.coerceIn(0, BrinkWearPeerProtocol.MAX_TIME_MS))
                    text(e.audioUrl.takeIf(BrinkWearText::isHttpsUrl).orEmpty(), 2048)
                }
            } }
            is BrinkPeerResponse.FileInfo -> { writeByte(2); text(value.id, 512); writeLong(value.size); text(value.digest, 64) }
            is BrinkPeerResponse.Chunk -> { writeByte(3); text(value.id, 512); text(value.digest, 64); writeLong(value.offset); writeInt(value.bytes.size); write(value.bytes) }
            is BrinkPeerResponse.Error -> { writeByte(4); writeByte(value.status.ordinal) }
        }
    }
    fun response(bytes: ByteArray): BrinkPeerResponse = read(bytes, 2) {
        when (readUnsignedByte()) {
            1 -> BrinkPeerResponse.Sync(List(count(5)) {
                val id = text(512); val replica = text(64); val seq = readLong(); val status = status()
                require(BrinkWearPeerProtocol.id(id) && replica.matches(Regex("[a-zA-Z0-9-]{1,64}")) && seq >= 0)
                val stamp = if (bool()) stamp() else null
                val episode = if (bool()) BrinkRemoteEpisode(id, text(200), text(160), readLong().also { require(it in 0..BrinkWearPeerProtocol.MAX_TIME_MS) },
                    text(2048).also { require(it.isEmpty() || BrinkWearText.isHttpsUrl(it)) }) else null
                BrinkPeerProgress(id, replica, seq, status, stamp, episode)
            })
            2 -> BrinkPeerResponse.FileInfo(text(512), readLong(), text(64))
            3 -> { val id = text(512); val digest = text(64); val offset = readLong(); val length = readInt()
                require(length in 1..BrinkWearPeerProtocol.CHUNK_BYTES)
                BrinkPeerResponse.Chunk(id, digest, offset, ByteArray(length).also(::readFully)) }
            4 -> BrinkPeerResponse.Error(status())
            else -> throw BrinkWearProtocolException("Unknown peer response")
        }
    }
    private fun DataOutputStream.change(c: BrinkPeerChange) {
        text(c.id, 512); text(c.replica, 64); writeLong(c.sequence); writeLong(c.positionMs); writeBoolean(c.completed)
        writeLong(c.listenedMs); writeLong(c.baseListenedMs); writeBoolean(c.base != null); c.base?.let { stamp(it) }; writeBoolean(c.dirty); writeBoolean(c.force)
    }
    private fun DataInputStream.change() = BrinkPeerChange(text(512), text(64), readLong(), readLong(), bool(), readLong(), readLong(),
        if (bool()) stamp() else null, bool(), bool())
    private fun DataOutputStream.stamp(s: BrinkPeerStamp) { text(s.generation, 64); text(s.token, 64); writeLong(s.positionMs); writeBoolean(s.completed) }
    private fun DataInputStream.stamp() = BrinkPeerStamp(text(64), text(64), readLong(), bool())
    private fun DataInputStream.status() = BrinkPeerStatus.entries.getOrNull(readUnsignedByte()) ?: throw BrinkWearProtocolException("Unknown peer status")
    private fun DataInputStream.bool(): Boolean = when (readUnsignedByte()) { 0 -> false; 1 -> true; else -> throw BrinkWearProtocolException("Invalid boolean") }
    private fun DataInputStream.count(max: Int) = readUnsignedByte().also { require(it in 1..max) }
    private fun DataOutputStream.text(s: String, max: Int) { val b = BrinkWearText.bounded(s, max).toByteArray(Charsets.UTF_8); writeShort(b.size); write(b) }
    private fun DataInputStream.text(max: Int): String {
        val size = readUnsignedShort(); require(size <= max * 3)
        val value = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(ByteArray(size).also(::readFully))).toString()
        require(value.length <= max); return value
    }
    private fun frame(kind: Int, body: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { it.writeInt(0x42575032); it.writeByte(kind); it.body() }
    }.toByteArray().also { require(it.size <= BrinkWearProtocol.MAX_PAYLOAD_BYTES) }
    private fun <T> read(bytes: ByteArray, kind: Int, body: DataInputStream.() -> T): T = try {
        require(bytes.size <= BrinkWearProtocol.MAX_PAYLOAD_BYTES)
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == 0x42575032 && input.readUnsignedByte() == kind)
            input.body().also { require(input.read() == -1) }
        }
    } catch (_: Exception) { throw BrinkWearProtocolException("Invalid peer frame") }
}
