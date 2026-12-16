package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol
import club.cred.brink.wear.protocol.BrinkWearText
import club.cred.brink.wear.protocol.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BrinkWatchDownloadState(internal val wire: Int) {
    Queued(0), Downloading(1), Ready(2), Failed(3);
    val pending: Boolean get() = this == Queued || this == Downloading
    companion object { internal fun of(wire: Int) = entries.firstOrNull { it.wire == wire } }
}

/** One saved episode and its bounded, durable paired-phone outbox. Audio bytes remain separate. */
data class BrinkWatchEpisode(
    val id: String,
    val title: String,
    val showTitle: String,
    val durationMs: Long,
    val audioUrl: String,
    val state: BrinkWatchDownloadState = BrinkWatchDownloadState.Queued,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = -1,
    val positionMs: Long = 0,
    val completed: Boolean = false,
    val failure: String = "",
    val addedAt: Long = 0,
    val replica: String = java.util.UUID.randomUUID().toString(),
    val sequence: Long = 0,
    val acknowledgedSequence: Long = 0,
    val listenedMs: Long = 0,
    val acknowledgedListeningMs: Long = 0,
    val base: BrinkPeerStamp? = null,
    val remote: BrinkPeerStamp? = null,
    val syncStatus: BrinkPeerStatus = BrinkPeerStatus.Ok,
    val forceSync: Boolean = false,
    val phoneTransfer: Boolean = false,
    val transferDigest: String = "",
    val transferSize: Long = 0,
    val appliedVersion: Long = 0,
) {
    val progress: Float get() = if (totalBytes <= 0) 0f else (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    /** Where playback should start: a finished episode replays from the beginning. */
    val resumeMs: Long get() = if (completed) 0 else positionMs.coerceAtLeast(0)
}

internal data class WatchResume(val id: String, val title: String, val position: Long, val replica: String?)

/** Standalone progress comes from the synced catalog. Phone transfers have their own position and conflict state. */
internal fun watchResume(recent: WatchContinue?, saved: List<BrinkWatchEpisode>, currentId: String?): WatchResume? {
    if (recent != null && recent.episode.id != currentId) {
        val episode = recent.episode
        val file = saved.firstOrNull { it.id == episode.id && it.state == BrinkWatchDownloadState.Ready }
        return WatchResume(episode.id, episode.title, recent.position.resumeMs, file?.replica)
    }
    return saved.lastOrNull {
        it.id != currentId && !it.id.startsWith("resume:") && it.state == BrinkWatchDownloadState.Ready &&
            it.syncStatus != BrinkPeerStatus.Conflict && it.resumeMs > 0 && (it.durationMs <= 0 || it.resumeMs < it.durationMs)
    }?.let { WatchResume(it.id, it.title, it.resumeMs, it.replica) }
}

/** Hard limits sized for watches with a few GB of free storage and small RAM. */
object BrinkWatchStoragePolicy {
    const val MAX_EPISODES = 5
    const val MAX_EPISODE_BYTES = 400L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1_200L * 1024 * 1024
    /** Never fill the watch: keep this much free space for the system after a download. */
    const val FREE_SPACE_RESERVE = 256L * 1024 * 1024
    const val MAX_FAILURE = 120

    enum class Admission { Added, AlreadySaved, Full, NotDownloadable }

    fun admit(existing: List<BrinkWatchEpisode>, episode: BrinkRemoteEpisode, phoneTransfer: Boolean = false): Admission = when {
        existing.any { it.id == episode.id } -> Admission.AlreadySaved
        !BrinkWearPeerProtocol.id(episode.id) || (!episode.downloadable && !phoneTransfer) -> Admission.NotDownloadable
        existing.size >= MAX_EPISODES -> Admission.Full
        else -> Admission.Added
    }

    /**
     * Whether [incomingBytes] more bytes may be written when the other saved episodes already use
     * [savedBytes] and the volume reports [usableSpace]. Unknown sizes are checked as the stream grows.
     */
    fun allows(incomingBytes: Long, savedBytes: Long, usableSpace: Long): Boolean =
        incomingBytes >= 0 && savedBytes >= 0 &&
            savedBytes + incomingBytes <= MAX_TOTAL_BYTES &&
            usableSpace - incomingBytes >= FREE_SPACE_RESERVE

    /** Stable, path-safe file name for any episode ID (IDs may contain slashes or URLs). */
    fun fileStem(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }.take(32)
}

class BrinkWatchLibraryException(message: String) : IOException(message)

/** Strict binary format for the watch's small library index. */
object BrinkWatchLibraryCodec {
    private const val MAGIC = 0x42574C49 // "BWLI"
    private const val VERSION = 2

    fun encode(entries: List<BrinkWatchEpisode>): ByteArray {
        require(entries.size <= BrinkWatchStoragePolicy.MAX_EPISODES)
        val buffer = ByteArrayOutputStream(1024)
        DataOutputStream(buffer).use { out ->
            out.writeInt(MAGIC); out.writeByte(VERSION); out.writeByte(entries.size)
            entries.forEach { e ->
                out.text(e.id, BrinkWearProtocol.MAX_ID); out.text(e.title, BrinkWearProtocol.MAX_TITLE)
                out.text(e.showTitle, BrinkWearProtocol.MAX_SHOW_TITLE); out.writeLong(e.durationMs.coerceAtLeast(0))
                out.text(e.audioUrl, BrinkWearProtocol.MAX_URL); out.writeByte(e.state.wire)
                out.writeLong(e.downloadedBytes.coerceAtLeast(0)); out.writeLong(e.totalBytes.coerceAtLeast(-1))
                out.writeLong(e.positionMs.coerceAtLeast(0)); out.writeBoolean(e.completed)
                out.text(e.failure, BrinkWatchStoragePolicy.MAX_FAILURE); out.writeLong(e.addedAt)
                out.text(e.replica, 64); out.writeLong(e.sequence); out.writeLong(e.acknowledgedSequence)
                out.writeLong(e.listenedMs); out.writeLong(e.acknowledgedListeningMs)
                out.stamp(e.base); out.stamp(e.remote); out.writeByte(e.syncStatus.ordinal)
                out.writeBoolean(e.forceSync); out.writeBoolean(e.phoneTransfer); out.text(e.transferDigest, 64)
                out.writeLong(e.transferSize); out.writeLong(e.appliedVersion)
            }
        }
        return buffer.toByteArray()
    }

    fun decode(bytes: ByteArray): List<BrinkWatchEpisode> = try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readInt() != MAGIC) throw BrinkWatchLibraryException("Unknown library format")
            val version = input.readUnsignedByte()
            if (version !in 1..VERSION) throw BrinkWatchLibraryException("Unknown library format")
            val count = input.readUnsignedByte()
            if (count > BrinkWatchStoragePolicy.MAX_EPISODES) throw BrinkWatchLibraryException("Too many episodes")
            val entries = List(count) {
                val id = input.text(BrinkWearProtocol.MAX_ID).also { require(BrinkWearPeerProtocol.id(it)) }
                val title = input.text(BrinkWearProtocol.MAX_TITLE)
                val show = input.text(BrinkWearProtocol.MAX_SHOW_TITLE)
                val duration = input.readLong()
                val url = input.text(BrinkWearProtocol.MAX_URL)
                val state = BrinkWatchDownloadState.of(input.readUnsignedByte()) ?: throw BrinkWatchLibraryException("Unknown state")
                val old = BrinkWatchEpisode(id, title, show, duration, url, state, input.readLong(), input.readLong(), input.readLong(),
                    input.bool(), input.text(BrinkWatchStoragePolicy.MAX_FAILURE), input.readLong())
                val value = if (version == 1) old.copy(sequence = if (old.positionMs > 0 || old.completed) 1 else 0)
                else old.copy(replica = input.text(64), sequence = input.readLong(), acknowledgedSequence = input.readLong(),
                    listenedMs = input.readLong(), acknowledgedListeningMs = input.readLong(), base = input.stamp(), remote = input.stamp(),
                    syncStatus = BrinkPeerStatus.entries.getOrNull(input.readUnsignedByte()) ?: throw BrinkWatchLibraryException("Unknown sync state"),
                    forceSync = input.bool(), phoneTransfer = input.bool(), transferDigest = input.text(64),
                    transferSize = input.readLong(), appliedVersion = input.readLong())
                // v1 allowed long episodes/positions. Preserve those entries when migrating;
                // outgoing paired positions and newly recorded checkpoints have their own cap.
                require(value.durationMs >= 0 && value.positionMs >= 0 &&
                    value.downloadedBytes in 0..BrinkWearPeerProtocol.MAX_FILE_BYTES && value.totalBytes in -1..BrinkWearPeerProtocol.MAX_FILE_BYTES &&
                    value.appliedVersion >= 0 && value.sequence >= 0 && value.acknowledgedSequence in 0..value.sequence && value.listenedMs >= 0 &&
                    value.acknowledgedListeningMs in 0..value.listenedMs && value.replica.matches(Regex("[a-zA-Z0-9-]{1,64}")) &&
                    (BrinkWearText.isHttpsUrl(url) || version >= 2 && value.phoneTransfer && url.isEmpty()) &&
                    (value.transferDigest.isEmpty() || BrinkWearPeerProtocol.digest(value.transferDigest)) && value.transferSize in 0..BrinkWearPeerProtocol.MAX_FILE_BYTES)
                value
            }
            if (input.read() != -1) throw BrinkWatchLibraryException("Trailing bytes")
            if (entries.map { it.id }.toSet().size != entries.size) throw BrinkWatchLibraryException("Duplicate episode")
            entries
        }
    } catch (_: EOFException) { throw BrinkWatchLibraryException("Truncated library") }
      catch (_: IllegalArgumentException) { throw BrinkWatchLibraryException("Invalid saved watch state") }

    private fun DataOutputStream.stamp(value: BrinkPeerStamp?) {
        writeBoolean(value != null)
        value?.let { text(it.generation, 64); text(it.token, 64); writeLong(it.positionMs); writeBoolean(it.completed) }
    }
    private fun DataInputStream.bool(): Boolean = when (readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw BrinkWatchLibraryException("Invalid boolean")
    }
    private fun DataInputStream.stamp(): BrinkPeerStamp? = if (bool()) BrinkPeerStamp(text(64), text(64), readLong(), bool()) else null

    private fun DataOutputStream.text(value: String, maximum: Int) {
        val bytes = BrinkWearText.bounded(value, maximum).toByteArray(Charsets.UTF_8)
        writeShort(bytes.size); write(bytes)
    }
    private fun DataInputStream.text(maximum: Int): String {
        val size = readUnsignedShort()
        if (size > maximum * 3) throw BrinkWatchLibraryException("Text too long")
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(ByteArray(size).also(::readFully))).toString().also {
            if (it.length > maximum) throw BrinkWatchLibraryException("Text too long")
        }
    }
}

/**
 * File-backed watch library. Writes go to a temporary file and are renamed into place, so a crash keeps
 * the previous index. A corrupt index is moved aside rather than deleted, and audio files stay on disk.
 */
class BrinkWatchLibrary(private val directory: File) {
    var onProgressChanged: (() -> Unit)? = null
    private val index = File(directory, "library.bin")
    private val state = MutableStateFlow(load())
    val entries: StateFlow<List<BrinkWatchEpisode>> = state.asStateFlow()

    fun audioFile(id: String) = File(directory, BrinkWatchStoragePolicy.fileStem(id) + ".audio")
    fun partFile(id: String) = find(id)?.let(::partFileFor) ?: File(directory, BrinkWatchStoragePolicy.fileStem(id) + ".part")
    fun partFileFor(episode: BrinkWatchEpisode): File {
        require(episode.replica.matches(Regex("[a-zA-Z0-9-]{1,64}")))
        return File(directory, BrinkWatchStoragePolicy.fileStem(episode.id) + "-" + episode.replica + ".part")
    }
    fun find(id: String): BrinkWatchEpisode? = state.value.firstOrNull { it.id == id }
    fun pending(): List<BrinkWatchEpisode> = state.value.filter { it.state.pending }
    /** Bytes used by every saved episode except [exceptId]. */
    fun savedBytes(exceptId: String? = null): Long = state.value.filter { it.id != exceptId }
        .sumOf { maxOf(audioFile(it.id).length(), partFile(it.id).length()) }

    @Synchronized fun add(episode: BrinkRemoteEpisode, now: Long, positionMs: Long = 0, phoneTransfer: Boolean = false): BrinkWatchStoragePolicy.Admission {
        val admission = BrinkWatchStoragePolicy.admit(state.value, episode, phoneTransfer)
        if (admission == BrinkWatchStoragePolicy.Admission.Added) commit(state.value + BrinkWatchEpisode(
            episode.id, episode.title, episode.showTitle, episode.durationMs.coerceIn(0, BrinkWearPeerProtocol.MAX_TIME_MS), episode.audioUrl,
            positionMs = positionMs.coerceIn(0, episode.durationMs.takeIf { it > 0 }?.coerceAtMost(BrinkWearPeerProtocol.MAX_TIME_MS)
                ?: BrinkWearPeerProtocol.MAX_TIME_MS), addedAt = now, phoneTransfer = phoneTransfer))
        if (admission == BrinkWatchStoragePolicy.Admission.Added) onProgressChanged?.invoke()
        return admission
    }

    /** Applies [change] to one entry; returns false when the entry has been removed meanwhile. */
    @Synchronized fun update(id: String, change: (BrinkWatchEpisode) -> BrinkWatchEpisode): Boolean {
        val current = state.value
        val position = current.indexOfFirst { it.id == id }
        if (position < 0) return false
        val updated = change(current[position]).also { require(it.id == id && it.replica == current[position].replica) }
        if (updated != current[position]) commit(current.toMutableList().also { it[position] = updated })
        return true
    }

    fun updateDownload(episode: BrinkWatchEpisode, change: (BrinkWatchEpisode) -> BrinkWatchEpisode): Boolean =
        update(episode.id) { if (it.replica == episode.replica) change(it) else it }

    fun beginPlayback(id: String) = editProgress(id) { if (it.completed) it.copy(completed = false, positionMs = 0) else it }
    fun savePosition(id: String, positionMs: Long) = recordProgress(id, positionMs, 0)
    fun recordProgress(id: String, positionMs: Long, elapsedMs: Long) = editProgress(id) {
        it.copy(positionMs = positionMs.coerceIn(0, BrinkWearPeerProtocol.MAX_TIME_MS), listenedMs =
            (it.listenedMs + elapsedMs.coerceIn(0, 60_000)).coerceAtLeast(it.listenedMs))
    }
    fun markCompleted(id: String) = editProgress(id) { it.copy(completed = true, positionMs = 0) }
    fun markUnplayed(id: String) = editProgress(id) { it.copy(completed = false, positionMs = 0) }
    private fun editProgress(id: String, change: (BrinkWatchEpisode) -> BrinkWatchEpisode): Boolean {
        var changed = false
        val found = update(id) { old -> change(old).let { next ->
            if (next == old) old else { changed = true; next.copy(sequence = Math.addExact(old.sequence, 1)) }
        } }
        if (changed) onProgressChanged?.invoke()
        return found
    }
    fun syncChanges(): List<BrinkPeerChange> = state.value.map { e -> BrinkPeerChange(e.id, e.replica, e.sequence,
        e.positionMs.coerceIn(0, BrinkWearPeerProtocol.MAX_TIME_MS), e.completed, e.listenedMs, e.acknowledgedListeningMs, e.base,
        e.sequence > e.acknowledgedSequence && (e.syncStatus != BrinkPeerStatus.Conflict || e.forceSync), e.forceSync) }

    fun applySync(sent: BrinkPeerChange, reply: BrinkPeerProgress, playingId: String?) = update(sent.id) { current ->
        if (current.replica != sent.replica || reply.replica != sent.replica || reply.id != sent.id || reply.sequence != sent.sequence ||
            sent.sequence < current.acknowledgedSequence) return@update current
        val remote = reply.stamp
        var next = current.copy(remote = remote ?: current.remote, syncStatus = reply.status)
        if (reply.status == BrinkPeerStatus.Ok && remote != null) {
            if (current.syncStatus == BrinkPeerStatus.Conflict && !sent.dirty) next = next.copy(syncStatus = BrinkPeerStatus.Conflict)
            else if (sent.dirty || current.sequence == sent.sequence && current.id != playingId) {
                next = next.copy(base = remote, acknowledgedSequence = maxOf(current.acknowledgedSequence, sent.sequence),
                    acknowledgedListeningMs = maxOf(current.acknowledgedListeningMs, sent.listenedMs), forceSync = false)
                if (sent.dirty && current.id == playingId && (remote.completed != sent.completed || remote.positionMs > sent.positionMs))
                    next = next.copy(syncStatus = BrinkPeerStatus.Conflict)
                if (current.sequence == sent.sequence && current.id != playingId) next = next.copy(positionMs = remote.positionMs,
                    completed = remote.completed, appliedVersion = current.appliedVersion + 1)
            }
        }
        reply.episode?.let { e -> next = next.copy(title = e.title, showTitle = e.showTitle, durationMs = e.durationMs,
            audioUrl = e.audioUrl.takeIf { it.isNotEmpty() } ?: next.audioUrl) }
        next
    }
    fun resolveConflict(id: String, keepWatch: Boolean) {
        update(id) { e ->
            if (keepWatch) e.copy(sequence = Math.addExact(e.sequence, 1), forceSync = true, syncStatus = BrinkPeerStatus.Ok)
            else e.remote?.let { e.copy(positionMs = it.positionMs, completed = it.completed, base = it,
                acknowledgedSequence = e.sequence, acknowledgedListeningMs = e.listenedMs, forceSync = false,
                syncStatus = BrinkPeerStatus.Ok, appliedVersion = e.appliedVersion + 1) } ?: e
        }
        onProgressChanged?.invoke()
    }
    fun retry(id: String) = update(id) { if (it.state == BrinkWatchDownloadState.Failed) it.copy(state = BrinkWatchDownloadState.Queued, failure = "") else it }

    @Synchronized fun remove(id: String) {
        val episode = find(id) ?: return
        commit(state.value.filter { it.id != id })
        audioFile(id).delete(); partFileFor(episode).delete()
        File(directory, BrinkWatchStoragePolicy.fileStem(id) + ".part").delete()
    }

    @Synchronized fun publishDownloaded(episode: BrinkWatchEpisode, bytes: Long): Boolean {
        if (find(episode.id)?.replica != episode.replica) { partFileFor(episode).delete(); return false }
        if (!partFileFor(episode).renameTo(audioFile(episode.id))) return false
        update(episode.id) { it.copy(state = BrinkWatchDownloadState.Ready, downloadedBytes = bytes, totalBytes = bytes, failure = "") }
        return true
    }

    private fun commit(entries: List<BrinkWatchEpisode>) {
        writeIndex(entries)
        state.value = entries
    }
    private fun writeIndex(entries: List<BrinkWatchEpisode>) {
        directory.mkdirs()
        val temporary = File(directory, "library.bin.tmp")
        temporary.outputStream().use { out -> out.write(BrinkWatchLibraryCodec.encode(entries)); out.fd.sync() }
        if (!temporary.renameTo(index)) throw IOException("Could not save the watch library")
    }

    private fun load(): List<BrinkWatchEpisode> {
        if (!index.isFile) return emptyList()
        val decoded = try {
            if (index.length() > 128 * 1024) throw BrinkWatchLibraryException("Watch index too large")
            BrinkWatchLibraryCodec.decode(index.readBytes()).map {
                // A process death mid-download leaves Downloading; resume it from the partial file.
                if (it.state == BrinkWatchDownloadState.Downloading) it.copy(state = BrinkWatchDownloadState.Queued) else it
            }
        } catch (_: IOException) {
            index.renameTo(File(directory, "library.bin.corrupt-${System.currentTimeMillis()}"))
            return emptyList()
        }
        // Commit the replica identity before moving a v1 partial; an interrupted migration resumes.
        writeIndex(decoded)
        decoded.forEach { episode ->
            val legacy = File(directory, BrinkWatchStoragePolicy.fileStem(episode.id) + ".part")
            val part = partFileFor(episode)
            if (legacy.isFile && !part.exists()) legacy.renameTo(part)
        }
        return decoded
    }
}
