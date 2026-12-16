package club.cred.brink

import android.content.Context
import android.media.MediaMetadataRetriever
import club.cred.brink.thirdparty.PocketCastsDuration
import java.io.File
import kotlinx.coroutines.*

internal object BrinkDownloadDuration {
    // Never run the native extractor under the storage lock or in parallel across a download batch.
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun schedule(context: Context, receipt: BrinkDownloadCopyStore.Copy) {
        val app = context.applicationContext
        val epoch = BrinkStorage.restoreEpoch()
        worker.launch {
            try {
                val id = receipt.episodeId
                val preview = BrinkCatalogStore.preview(app, id) ?: return@launch
                val duration = PocketCastsDuration.missing(preview.durationSeconds) {
                    BrinkDownloadCopyStore.fileForUri(app, id, receipt.fileUri)?.let(::seconds) ?: 0
                } ?: return@launch
                BrinkStorage.transaction(app) {
                    if (!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                        BrinkDownloadCopyStore.lookup(app, id, receipt.owner) == receipt)
                        BrinkCatalogStore.fillDuration(app, id, preview.audio, duration)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Metadata is optional. A deleted file or replaced feed must not invalidate the receipt.
            }
        }
    }

    fun seconds(file: File): Long = try {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.takeIf { it > 0 }?.let { (it / 1_000).coerceAtLeast(1) } ?: 0
        } finally {
            retriever.release()
        }
    } catch (_: Exception) {
        // Media3 may still play a format the Android metadata extractor cannot read.
        0
    }
}
