package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import club.cred.brink.wear.protocol.*
import java.io.File
import java.security.MessageDigest

/** Read-only, exact-ID private-copy source. No URI received from another device is ever opened. */
internal data class BrinkWearFileStat(val device: Long, val inode: Long, val size: Long, val modified: Long, val changed: Long)

internal class BrinkWearFileSource(context: Context,
    private val fingerprint: (ParcelFileDescriptor) -> BrinkWearFileStat = { fd -> Os.fstat(fd.fileDescriptor).let {
        BrinkWearFileStat(it.st_dev, it.st_ino, it.st_size, it.st_mtime, it.st_ctime)
    } }) {
    private val context = context.applicationContext as android.app.Application
    private data class Source(val uri: Uri, val epoch: Long, val owner: String?)
    private val digests = object : LinkedHashMap<String, String>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 4
    }
    private fun source(id: String): Source? = BrinkStorage.transaction(context) {
        if (BrinkStorage.restoring) return@transaction null
        val episode = BrinkCatalogStore.preview(context, id) ?: return@transaction null
        val uri = if (episode.showId == "local-files") {
            BrinkLocalFileCleanup.ownedFile(File(context.filesDir, "audio"), episode.audio)?.takeIf { it.isFile }?.let(Uri::fromFile)
        } else BrinkDownloads(context).lookup(id)?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri?.let(Uri::parse)
        uri?.takeIf { it.scheme in setOf("file", "content") }?.let { Source(it, BrinkStorage.restoreEpoch(), BrinkDownloadCopyStore.deviceOwner(context)) }
    }
    private fun current(id: String, source: Source) = !BrinkStorage.restoring && source.epoch == BrinkStorage.restoreEpoch() && source(id) == source
    fun read(request: BrinkPeerRequest): BrinkPeerResponse {
        val id = when (request) { is BrinkPeerRequest.FileInfo -> request.id; is BrinkPeerRequest.Chunk -> request.id; else -> error("Not a file request") }
        val source = source(id) ?: return BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)
        val fd = context.contentResolver.openFileDescriptor(source.uri, "r") ?: return BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val before = fingerprint(fd)
            if (before.size !in 1..BrinkWearPeerProtocol.MAX_FILE_BYTES) return BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)
            val key = "$id|$source|$before"
            val digest = synchronized(digests) { digests[key] } ?: run {
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BrinkWearPeerProtocol.CHUNK_BYTES)
                while (true) {
                    check(!Thread.currentThread().isInterrupted)
                    val count = input.read(buffer); if (count < 0) break
                    hash.update(buffer, 0, count)
                }
                if (fingerprint(fd) != before || !current(id, source)) return BrinkPeerResponse.Error(BrinkPeerStatus.Changed)
                hash.digest().joinToString("") { "%02x".format(it) }.also { synchronized(digests) { digests[key] = it } }
            }
            if (request is BrinkPeerRequest.FileInfo) return BrinkPeerResponse.FileInfo(id, before.size, digest)
            request as BrinkPeerRequest.Chunk
            if (request.digest != digest || request.offset >= before.size) return BrinkPeerResponse.Error(BrinkPeerStatus.Changed)
            input.channel.position(request.offset)
            val bytes = ByteArray(minOf(BrinkWearPeerProtocol.CHUNK_BYTES.toLong(), before.size - request.offset).toInt())
            var read = 0
            while (read < bytes.size) { val count = input.read(bytes, read, bytes.size - read); if (count < 0) return BrinkPeerResponse.Error(BrinkPeerStatus.Changed); read += count }
            if (fingerprint(fd) != before || !current(id, source)) return BrinkPeerResponse.Error(BrinkPeerStatus.Changed)
            return BrinkPeerResponse.Chunk(id, digest, request.offset, bytes)
        }
    }
}
