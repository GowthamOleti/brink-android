package club.cred.brink

import android.app.DownloadManager
import org.junit.Assert.*
import org.junit.Test

class BrinkDownloadReconciliationPolicyTest {
    private val id = "episode"
    private val path = "/app/Podcasts/" + BrinkDownloadCopyStore.filename(id)
    private val uri = "file://$path"
    private val file = BrinkDownloadFileEvidence(uri, path, 100, 10)
    private val row = BrinkDownloadReconciliationPolicy.Row(7, DownloadManager.STATUS_SUCCESSFUL, uri, 100, 100)
    private val receipt = BrinkDownloadCopyStore.Copy(id, 7, "owner", "generation", uri, 100, 10)
    private fun decide(row: BrinkDownloadReconciliationPolicy.Row? = this.row,
        receipt: BrinkDownloadCopyStore.Copy? = null, evidence: BrinkDownloadFileEvidence? = file,
        protected: Boolean = false, active: Boolean = false) =
        BrinkDownloadReconciliationPolicy.decide(id, uri, row, receipt, evidence, protected, active)

    @Test fun freshSuccessfulExactRowProvesCompletion() {
        assertTrue(decide() is BrinkDownloadReconciliationPolicy.Decision.Healthy)
        assertTrue(decide(row.copy(totalBytes = -1)) is BrinkDownloadReconciliationPolicy.Decision.Healthy)
    }
    @Test fun partialOrMismatchedSystemBytesNeverProveCompletion() {
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(row.copy(bytes = 90)))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(row.copy(totalBytes = 110)))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Missing, decide(evidence = file.copy(bytes = 0)))
    }
    @Test fun onlyMissingSystemRowMayUseOwnerValidatedReceipt() {
        assertTrue(decide(null, receipt) is BrinkDownloadReconciliationPolicy.Decision.Recovered)
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(row.copy(status = DownloadManager.STATUS_FAILED), receipt))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(null))
    }
    @Test fun changedReceiptLengthTimeOrIdentityCannotRecover() {
        listOf(receipt.copy(bytes = 90), receipt.copy(modifiedAt = 9), receipt.copy(episodeId = "foreign"),
            receipt.copy(fileUri = "file:///foreign/audio")).forEach {
            assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(null, it))
        }
    }
    @Test fun protectedAndActiveTransfersArePreservedWithoutFileInspection() {
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Skipped, decide(evidence = null, protected = true))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Skipped, decide(active = true))
        listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED).forEach {
            assertEquals(BrinkDownloadReconciliationPolicy.Decision.Skipped, decide(row.copy(status = it)))
        }
    }
    @Test fun foreignPathsContentUrisSymlinksAndNonRegularFilesAreRejected() {
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(row.copy(localUri = "file:///foreign/" + BrinkDownloadCopyStore.filename(id))))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(row.copy(localUri = "content://downloads/7")))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Missing, decide(evidence = file.copy(symlink = true)))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Missing, decide(evidence = file.copy(regular = false)))
        assertEquals(BrinkDownloadReconciliationPolicy.Decision.Unverified, decide(evidence = file.copy(canonicalPath = "/foreign/audio")))
    }
    @Test fun uriTraversalAndAuthorityAreRejectedEvenWithMatchingReceipt() {
        listOf("file://foreign$path", "file:///app/../app/Podcasts/" + BrinkDownloadCopyStore.filename(id), uri + "?query").forEach {
            assertNull(BrinkDownloadReconciliationPolicy.filePath(it))
        }
    }
}
