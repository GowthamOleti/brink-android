package club.cred.brink

import android.app.DownloadManager
import java.net.URI

/** Immutable evidence collected off-main. A hashed filename alone is never completion proof. */
internal data class BrinkDownloadFileEvidence(
    val fileUri: String, val canonicalPath: String, val bytes: Long, val modifiedAt: Long,
    val regular: Boolean = true, val symlink: Boolean = false,
)

internal object BrinkDownloadReconciliationPolicy {
    data class Row(val downloadId: Long, val status: Int, val localUri: String?, val bytes: Long, val totalBytes: Long = -1)
    sealed interface Decision {
        data class Healthy(val file: BrinkDownloadFileEvidence) : Decision
        data class Recovered(val copy: BrinkDownloadCopyStore.Copy) : Decision
        data object Missing : Decision
        data object Unverified : Decision
        data object Skipped : Decision
    }

    fun decide(episodeId: String, expectedFileUri: String, row: Row?, receipt: BrinkDownloadCopyStore.Copy?,
        file: BrinkDownloadFileEvidence?, protected: Boolean = false, active: Boolean = false): Decision {
        if (protected || active || row?.status in BrinkDownloads.ACTIVE_PHASES) return Decision.Skipped
        if (file == null || !file.regular || file.symlink || file.bytes <= 0) return Decision.Missing
        val expected = filePath(expectedFileUri) ?: return Decision.Unverified
        if (filePath(file.fileUri) != expected || file.canonicalPath != expected ||
            expected.substringAfterLast('/') != BrinkDownloadCopyStore.filename(episodeId)) return Decision.Unverified
        if (row != null) {
            if (row.downloadId <= 0 || row.status != DownloadManager.STATUS_SUCCESSFUL || filePath(row.localUri) != expected)
                return Decision.Unverified
            if (row.bytes != file.bytes || row.totalBytes > 0 && row.totalBytes != file.bytes) return Decision.Unverified
            return Decision.Healthy(file)
        }
        return if (receipt != null && receipt.episodeId == episodeId && filePath(receipt.fileUri) == expected &&
            receipt.bytes == file.bytes && receipt.modifiedAt == file.modifiedAt) Decision.Recovered(receipt)
        else Decision.Unverified
    }

    internal fun filePath(uri: String?): String? = try {
        val value = uri?.let(::URI)
        if (value == null || !value.scheme.equals("file", true) || !value.authority.isNullOrEmpty() ||
            value.rawQuery != null || value.rawFragment != null || value.path?.startsWith('/') != true) null
        else java.io.File(value.path).toPath().normalize().toString().takeIf { it == value.path }
    } catch (_: Exception) { null }
}
