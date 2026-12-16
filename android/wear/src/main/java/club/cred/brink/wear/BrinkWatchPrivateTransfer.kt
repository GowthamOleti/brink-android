package club.cred.brink.wear

import club.cred.brink.wear.protocol.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FileOutputStream
import java.security.MessageDigest

internal sealed interface BrinkWatchPrivateResult {
    data object Unavailable : BrinkWatchPrivateResult
    data object Continue : BrinkWatchPrivateResult
    data class Finished(val outcome: BrinkWatchTransferOutcome) : BrinkWatchPrivateResult
}

/** Streams fixed-size RPC chunks into a resumable private file; verifies the whole file before publishing. */
internal class BrinkWatchPrivateTransfer(private val library: BrinkWatchLibrary,
    private val clock: () -> Long = System::currentTimeMillis) {
    suspend fun run(episode: BrinkWatchEpisode, call: suspend (BrinkPeerRequest) -> BrinkPeerResponse): BrinkWatchPrivateResult {
        val info = call(BrinkPeerRequest.FileInfo(episode.id)) as? BrinkPeerResponse.FileInfo ?: return BrinkWatchPrivateResult.Unavailable
        if (info.id != episode.id) return failed("The phone returned the wrong episode")
        if (library.find(episode.id)?.replica != episode.replica) return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Stopped)
        val part = library.partFileFor(episode)
        if (episode.transferDigest != info.digest || episode.transferSize != info.size || part.length() > info.size) part.delete()
        val start = part.length()
        val other = library.savedBytes(episode.id)
        if (!BrinkWatchStoragePolicy.allows(info.size - start, other + start, part.parentFile?.watchFreeBytes() ?: 0))
            return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.NoSpace)
        if (!library.update(episode.id) { if (it.replica != episode.replica) it else it.copy(state = BrinkWatchDownloadState.Downloading, transferDigest = info.digest,
                transferSize = info.size, downloadedBytes = start, totalBytes = info.size, failure = "") })
            return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Stopped)
        val began = clock(); var offset = start; var reported = start; var lastReport = began
        FileOutputStream(part, true).use { out ->
            while (offset < info.size) {
                currentCoroutineContext().ensureActive()
                if (library.find(episode.id)?.replica != episode.replica) return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Stopped)
                if (offset - start >= 32L * 1024 * 1024 || clock() - began >= 120_000) {
                    out.fd.sync(); checkpoint(episode, offset, info.size)
                    return BrinkWatchPrivateResult.Continue
                }
                val chunk = call(BrinkPeerRequest.Chunk(episode.id, info.digest, offset)) as? BrinkPeerResponse.Chunk
                    ?: return failed("The phone copy changed or disconnected. Retry to resume.")
                if (chunk.id != episode.id || chunk.digest != info.digest || chunk.offset != offset ||
                    chunk.bytes.size.toLong() != minOf(BrinkWearPeerProtocol.CHUNK_BYTES.toLong(), info.size - offset))
                    return failed("The phone copy could not be verified")
                if (!BrinkWatchStoragePolicy.allows(chunk.bytes.size.toLong(), other + offset, part.parentFile?.watchFreeBytes() ?: 0))
                    return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.NoSpace)
                out.write(chunk.bytes); offset += chunk.bytes.size
                if (offset - reported >= 512 * 1024 && clock() - lastReport >= 1000) {
                    out.fd.sync(); checkpoint(episode, offset, info.size); reported = offset; lastReport = clock()
                }
            }
            out.fd.sync()
        }
        currentCoroutineContext().ensureActive()
        if (library.find(episode.id)?.replica != episode.replica) return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Stopped)
        val hash = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            val bytes = ByteArray(BrinkWearPeerProtocol.CHUNK_BYTES)
            while (true) { currentCoroutineContext().ensureActive(); val count = input.read(bytes); if (count < 0) break; hash.update(bytes, 0, count) }
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it) }
        if (part.length() != info.size || digest != info.digest) { part.delete(); return failed("Copy verification failed. Retry to copy it again.") }
        checkpoint(episode, offset, info.size)
        return BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Complete(offset))
    }
    private fun checkpoint(episode: BrinkWatchEpisode, bytes: Long, size: Long) { library.update(episode.id) {
        if (it.replica == episode.replica) it.copy(downloadedBytes = bytes, totalBytes = size) else it
    } }
    private fun failed(message: String) = BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Failed(message))
}
