package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol
import club.cred.brink.wear.protocol.BrinkWearText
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

/** One episode saved on the watch. Progress stays on the watch: there is no sync channel back to the phone yet. */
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
) {
    val progress: Float get() = if (totalBytes <= 0) 0f else (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    /** Where playback should start: a finished episode replays from the beginning. */
    val resumeMs: Long get() = if (completed) 0 else positionMs.coerceAtLeast(0)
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

    fun admit(existing: List<BrinkWatchEpisode>, episode: BrinkRemoteEpisode): Admission = when {
        existing.any { it.id == episode.id } -> Admission.AlreadySaved
        !episode.downloadable -> Admission.NotDownloadable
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
    private const val VERSION = 1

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
            }
        }
        return buffer.toByteArray()
    }

    fun decode(bytes: ByteArray): List<BrinkWatchEpisode> = try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readInt() != MAGIC || input.readUnsignedByte() != VERSION) throw BrinkWatchLibraryException("Unknown library format")
            val count = input.readUnsignedByte()
            if (count > BrinkWatchStoragePolicy.MAX_EPISODES) throw BrinkWatchLibraryException("Too many episodes")
            val entries = List(count) {
                val id = input.text(BrinkWearProtocol.MAX_ID).also { if (it.isBlank()) throw BrinkWatchLibraryException("Blank ID") }
                val title = input.text(BrinkWearProtocol.MAX_TITLE)
                val show = input.text(BrinkWearProtocol.MAX_SHOW_TITLE)
                val duration = input.readLong()
                val url = input.text(BrinkWearProtocol.MAX_URL)
                if (!BrinkWearText.isHttpsUrl(url)) throw BrinkWatchLibraryException("Invalid audio URL")
                val state = BrinkWatchDownloadState.of(input.readUnsignedByte()) ?: throw BrinkWatchLibraryException("Unknown state")
                BrinkWatchEpisode(id, title, show, duration, url, state, input.readLong(), input.readLong(), input.readLong(),
                    input.readBoolean(), input.text(BrinkWatchStoragePolicy.MAX_FAILURE), input.readLong())
            }
            if (input.read() != -1) throw BrinkWatchLibraryException("Trailing bytes")
            if (entries.map { it.id }.toSet().size != entries.size) throw BrinkWatchLibraryException("Duplicate episode")
            entries
        }
    } catch (_: EOFException) { throw BrinkWatchLibraryException("Truncated library") }

    private fun DataOutputStream.text(value: String, maximum: Int) {
        val bytes = BrinkWearText.bounded(value, maximum).toByteArray(Charsets.UTF_8)
        writeShort(bytes.size); write(bytes)
    }
    private fun DataInputStream.text(maximum: Int): String {
        val size = readUnsignedShort()
        if (size > maximum * 3) throw BrinkWatchLibraryException("Text too long")
        return String(ByteArray(size).also(::readFully), Charsets.UTF_8)
    }
}

/**
 * File-backed watch library. Writes go to a temporary file and are renamed into place, so a crash keeps
 * the previous index. A corrupt index is moved aside rather than deleted, and audio files stay on disk.
 */
class BrinkWatchLibrary(private val directory: File) {
    private val index = File(directory, "library.bin")
    private val state = MutableStateFlow(load())
    val entries: StateFlow<List<BrinkWatchEpisode>> = state.asStateFlow()

    fun audioFile(id: String) = File(directory, BrinkWatchStoragePolicy.fileStem(id) + ".audio")
    fun partFile(id: String) = File(directory, BrinkWatchStoragePolicy.fileStem(id) + ".part")
    fun find(id: String): BrinkWatchEpisode? = state.value.firstOrNull { it.id == id }
    fun pending(): List<BrinkWatchEpisode> = state.value.filter { it.state.pending }
    /** Bytes used by every saved episode except [exceptId]. */
    fun savedBytes(exceptId: String? = null): Long = state.value.filter { it.id != exceptId }
        .sumOf { maxOf(audioFile(it.id).length(), partFile(it.id).length()) }

    @Synchronized fun add(episode: BrinkRemoteEpisode, now: Long): BrinkWatchStoragePolicy.Admission {
        val admission = BrinkWatchStoragePolicy.admit(state.value, episode)
        if (admission == BrinkWatchStoragePolicy.Admission.Added) commit(state.value + BrinkWatchEpisode(
            episode.id, episode.title, episode.showTitle, episode.durationMs, episode.audioUrl, addedAt = now))
        return admission
    }

    /** Applies [change] to one entry; returns false when the entry has been removed meanwhile. */
    @Synchronized fun update(id: String, change: (BrinkWatchEpisode) -> BrinkWatchEpisode): Boolean {
        val current = state.value
        val position = current.indexOfFirst { it.id == id }
        if (position < 0) return false
        val updated = change(current[position]).also { require(it.id == id) }
        if (updated != current[position]) commit(current.toMutableList().also { it[position] = updated })
        return true
    }

    fun savePosition(id: String, positionMs: Long) = update(id) { it.copy(positionMs = positionMs.coerceAtLeast(0)) }
    fun markCompleted(id: String) = update(id) { it.copy(completed = true, positionMs = 0) }
    fun retry(id: String) = update(id) { if (it.state == BrinkWatchDownloadState.Failed) it.copy(state = BrinkWatchDownloadState.Queued, failure = "") else it }

    @Synchronized fun remove(id: String) {
        if (find(id) == null) return
        commit(state.value.filter { it.id != id })
        audioFile(id).delete(); partFile(id).delete()
    }

    private fun commit(entries: List<BrinkWatchEpisode>) {
        directory.mkdirs()
        val temporary = File(directory, "library.bin.tmp")
        temporary.outputStream().use { out -> out.write(BrinkWatchLibraryCodec.encode(entries)); out.fd.sync() }
        if (!temporary.renameTo(index)) throw IOException("Could not save the watch library")
        state.value = entries
    }

    private fun load(): List<BrinkWatchEpisode> {
        if (!index.isFile) return emptyList()
        return try {
            BrinkWatchLibraryCodec.decode(index.readBytes()).map {
                // A process death mid-download leaves Downloading; resume it from the partial file.
                if (it.state == BrinkWatchDownloadState.Downloading) it.copy(state = BrinkWatchDownloadState.Queued) else it
            }
        } catch (_: IOException) {
            index.renameTo(File(directory, "library.bin.corrupt-${System.currentTimeMillis()}"))
            emptyList()
        }
    }
}
