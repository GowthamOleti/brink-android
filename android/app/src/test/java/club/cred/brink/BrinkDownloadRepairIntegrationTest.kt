package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    shadows = [BrinkDownloadRepairIntegrationTest.RecordingDownloadManager::class])
class BrinkDownloadRepairIntegrationTest {
    private lateinit var context: Context
    private lateinit var downloads: BrinkDownloads
    private val owner = "repair-installation"
    private val files = mutableListOf<File>()
    private val id = "episode"
    private val episode get() = preview(id)
    private fun preview(id: String) = Episode(id, "show", "Episode", "Show", "", "https://example.com/$id.mp3", 60, "", 0, detailsLoaded = false)
    private fun prefs() = BrinkStorage.preferences(context, "brink-downloads")
    private fun mappings(vararg entries: Pair<String, Long>) { prefs().edit().putString("ids", JSONObject(entries.toMap()).toString()).commit() }
    private fun mapping(id: String = this.id): Long? = JSONObject(prefs().getString("ids", "{}")!!).let { if (it.has(id)) it.getLong(id) else null }
    private fun audio(id: String = this.id): File = requireNotNull(BrinkDownloadCopyStore.expectedFile(context, id)).also {
        it.parentFile!!.mkdirs(); it.delete(); it.writeBytes(ByteArray(100) { n -> n.toByte() }); files += it
    }
    private fun row(id: Long = 7, episodeId: String = this.id, status: Int = DownloadManager.STATUS_SUCCESSFUL,
        uri: String? = BrinkDownloadCopyStore.expectedFile(context, episodeId)?.let { Uri.fromFile(it).toString() }) =
        BrinkDownloadRepairInventory.Row(id, status, uri, if (status == DownloadManager.STATUS_SUCCESSFUL) 100 else 10,
            100, 10, status in BrinkDownloads.ACTIVE_PHASES, "https://example.com/$episodeId.mp3")
    private fun receipt(id: String = this.id, dmId: Long = 7) = requireNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, dmId,
        requireNotNull(BrinkDownloadCopyStore.evidence(context, id)), owner))
    private fun repair(episodes: List<Episode> = listOf(episode), inventory: List<BrinkDownloadRepairInventory.Row> = emptyList(),
        fresh: List<BrinkDownloadRepairInventory.Row> = inventory, expected: Map<String, Long?> = downloads.repairOwnership(episodes.map { it.id }),
        checkActive: () -> Unit = {}): BrinkDownloadRepairCounts {
        val paths = inventory.associateBy { requireNotNull(it.localUri).let(Uri::parse).path!! }
        return downloads.repairBatch(episodes, expected, paths, fresh.associateBy { it.id }, owner, BrinkStorage.restoreEpoch(), checkActive)
    }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-downloads", "brink-native", "brink-progress", "brink-extras").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().putString("installation", owner).commit()
        BrinkStorage.restoring = false; BrinkDownloadPlaybackProtection.update(emptySet())
        RecordingDownloadManager.rows.clear(); RecordingDownloadManager.enqueued = 0; RecordingDownloadManager.removed.clear()
        downloads = BrinkDownloads(context)
    }
    @After fun cleanup() {
        BrinkDownloadPlaybackProtection.update(emptySet()); BrinkStorage.restoring = false
        files.forEach { it.delete() }; files.clear(); BrinkStorage.closeForTests()
    }
    private fun assertNoOsMutation() {
        assertEquals(0, RecordingDownloadManager.enqueued); assertTrue(RecordingDownloadManager.removed.isEmpty())
    }

    @Test fun lostMappingFreshCompletedRowRepairsWithoutDownloadingOrChangingUserData() {
        val file = audio(); val before = file.readBytes(); val completed = row()
        prefs().edit().putString("automatic", JSONObject().put(id, JSONObject().put("downloadId", 88).put("showId", "show")).toString()).commit()
        BrinkStorage.preferences(context, "brink-native").edit().putString("bookmarks", "[{\"note\":\"keep me\"}]").commit()
        assertEquals(1, repair(inventory = listOf(completed)).repaired)
        assertEquals(7L, mapping()); assertNotNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertEquals(7L, downloads.automaticRecords().getJSONObject(id).getLong("downloadId"))
        assertTrue(id in downloads.automaticIds()); assertArrayEquals(before, file.readBytes())
        assertEquals("[{\"note\":\"keep me\"}]", BrinkStorage.preferences(context, "brink-native").getString("bookmarks", null))
        assertNoOsMutation()
    }
    @Test fun missingOsRowAndReceiptRestoreSyntheticOwnershipAndDeleteTheRecoveredFile() {
        val file = audio(); receipt(); mappings(id to 7)
        prefs().edit().putString("automatic", JSONObject().put(id, JSONObject().put("downloadId", 7).put("showId", "show")).toString()).commit()
        assertEquals(1, repair().repaired); assertEquals(-2L, mapping())
        assertEquals(-2L, downloads.automaticRecords().getJSONObject(id).getLong("downloadId"))
        assertEquals(1, downloads.automaticCount("show"))
        val local = requireNotNull(downloads.lookup(id))
        assertTrue(local.recoveredFile); assertEquals(DownloadManager.STATUS_SUCCESSFUL, local.status)
        assertEquals(Uri.fromFile(file).toString(), local.localUri)
        assertEquals(1, repair().available)
        assertNoOsMutation()
        downloads.remove(id)
        assertFalse(file.exists()); assertNull(mapping()); assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        assertNoOsMutation()
    }
    @Test fun currentActiveNullUriOrFailedRowWinsOverStaleSuccessfulInventory() {
        audio(); receipt(); val old = row()
        for (status in listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_FAILED)) {
            mappings(id to 8)
            val current = row(8, status = status, uri = null)
            assertEquals(1, repair(inventory = listOf(old), fresh = listOf(old, current)).skipped)
            assertEquals(8L, mapping())
        }
        assertNoOsMutation()
    }
    @Test fun newerMappingIntentAndLogicalPendingBothPreventAdoption() {
        audio(); val completed = row(); mappings(id to 8)
        assertEquals(1, repair(inventory = listOf(completed), expected = mapOf(id to null)).skipped)
        assertEquals(8L, mapping())
        prefs().edit().putString("pending", JSONObject().put(id, JSONObject()).toString()).commit()
        assertEquals(1, repair(inventory = listOf(completed)).skipped)
        assertEquals(8L, mapping()); assertNoOsMutation()
    }
    @Test fun completionBroadcastCapturesOnlyKnownSuccessfulPositiveId() {
        audio(); mappings(id to 7)
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_RUNNING)
        downloads.captureCompleted(7); assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        RecordingDownloadManager.rows[7] = row()
        downloads.captureCompleted(999); assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        downloads.captureCompleted(7); assertNotNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertEquals(7L, mapping()); assertNoOsMutation()
    }
    @Test fun successfulStatusWithPartialFileCannotMintReceipt() {
        val file = audio(); file.writeBytes(byteArrayOf(1)); mappings(id to 7)
        RecordingDownloadManager.rows[7] = row()
        downloads.captureCompleted(7)
        assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        assertEquals(1, repair(inventory = listOf(row())).unverified)
        assertEquals(7L, mapping()); assertTrue(file.exists()); assertNoOsMutation()
    }
    @Test fun unknownOrphanAndSymlinkAreNotAdoptedAndForeignTargetIsPreserved() {
        val file = audio()
        assertEquals(1, repair().unverified); assertNull(mapping())
        val foreign = File(context.cacheDir, "repair-foreign").also { it.writeText("foreign"); files += it }
        file.delete(); Files.createSymbolicLink(file.toPath(), foreign.toPath())
        assertEquals(1, repair(inventory = listOf(row())).unverified)
        assertNull(mapping()); assertEquals("foreign", foreign.readText()); assertNoOsMutation()
    }
    @Test fun durableAndLiveProtectionPreserveRecoveredCopiesAndSkipRepairs() {
        val file = audio(); receipt(); mappings(id to -2)
        BrinkStorage.write(context, "playback", PlaybackSnapshot(queue = listOf(id)).json().toString())
        assertEquals(1, repair().skipped); downloads.remove(id)
        assertTrue(file.exists()); assertEquals(-2L, mapping())
        BrinkStorage.write(context, "playback", PlaybackSnapshot().json().toString())
        BrinkDownloadPlaybackProtection.update(setOf(id))
        assertEquals(1, repair().skipped); downloads.remove(id)
        assertTrue(file.exists()); assertEquals(-2L, mapping()); assertNoOsMutation()
    }
    @Test fun modifiedRecoveredFileCannotBeDeletedAndMissingFileCanBeRemoved() {
        val file = audio(); receipt(); mappings(id to -2)
        file.writeText("changed")
        assertThrows(IllegalStateException::class.java) { downloads.remove(id) }
        assertEquals("changed", file.readText()); assertEquals(-2L, mapping())
        file.delete(); downloads.remove(id)
        assertNull(mapping()); assertNull(BrinkDownloadCopyStore.metadata(context, id, owner)); assertNoOsMutation()
    }
    @Test fun failedSystemRowCannotFallBackToOldCompletionReceipt() {
        audio(); receipt(); mappings(id to 7)
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_FAILED)
        assertEquals(DownloadManager.STATUS_FAILED, downloads.lookup(id)!!.status)
        assertEquals(DownloadManager.STATUS_FAILED, downloads.snapshot().getValue(id).status)
        assertEquals(7L, mapping()); assertNoOsMutation()
    }
    @Test fun recoveredSymlinkSubstitutionCannotDeleteTheForeignTarget() {
        val file = audio(); receipt(); mappings(id to -2)
        val foreign = File(context.cacheDir, "recovered-foreign").also { it.writeText("keep"); files += it }
        file.delete(); Files.createSymbolicLink(file.toPath(), foreign.toPath())
        assertThrows(IllegalStateException::class.java) { downloads.remove(id) }
        assertEquals("keep", foreign.readText()); assertEquals(-2L, mapping())
        assertNotNull(BrinkDownloadCopyStore.metadata(context, id, owner)); assertNoOsMutation()
    }
    @Test fun cancelledBatchRollsBackReceiptsAndOwnershipWithoutTouchingFiles() {
        val first = preview("first"); val second = preview("second")
        val firstFile = audio(first.id); val secondFile = audio(second.id)
        var calls = 0
        assertThrows(CancellationException::class.java) {
            repair(listOf(first, second), listOf(row(7, first.id), row(8, second.id))) {
                if (++calls == 3) throw CancellationException("Stop")
            }
        }
        assertNull(mapping(first.id)); assertNull(mapping(second.id))
        assertNull(BrinkDownloadCopyStore.metadata(context, first.id, owner))
        assertTrue(firstFile.exists()); assertTrue(secondFile.exists()); assertNoOsMutation()
    }
    @Test fun rollingSnapshotValidatesBothHalvesWhileTargetedLookupRejectsImmediately() {
        val ids = (0 until 64).map { "copy-" + it.toString().padStart(2, '0') }
        val copies = ids.associateWith { id -> audio(id).also { receipt(id, 7) } }
        mappings(*ids.map { it to -2L }.toTypedArray())
        assertEquals(64, downloads.snapshot().values.count { it.status == DownloadManager.STATUS_SUCCESSFUL })
        copies.values.forEach { it.writeText("truncated") }
        // Strict playback admission never relies on the rolling UI cache.
        assertEquals(DownloadManager.STATUS_FAILED, downloads.lookup(ids.last())!!.status)
        val firstPoll = downloads.snapshot()
        assertEquals(32, firstPoll.values.count { it.status == DownloadManager.STATUS_FAILED })
        assertEquals(64, downloads.snapshot().values.count { it.status == DownloadManager.STATUS_FAILED })
        assertNoOsMutation()
    }

    @Implements(DownloadManager::class)
    class RecordingDownloadManager {
        companion object {
            internal val rows = linkedMapOf<Long, BrinkDownloadRepairInventory.Row>()
            var enqueued = 0
            val removed = mutableListOf<Long>()
        }
        @Implementation fun enqueue(request: DownloadManager.Request): Long { enqueued++; return 1000L + enqueued }
        @Implementation fun remove(vararg ids: Long): Int { removed += ids.toList(); ids.forEach(rows::remove); return ids.size }
        @Implementation fun getUriForDownloadedFile(id: Long): Uri? = rows[id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri?.let(Uri::parse)
        @Implementation fun query(query: DownloadManager.Query): Cursor = MatrixCursor(arrayOf(
            DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS, DownloadManager.COLUMN_LOCAL_URI,
            DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR, DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
            DownloadManager.COLUMN_REASON, DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP, DownloadManager.COLUMN_URI)).apply {
            rows.values.forEach { addRow(arrayOf<Any?>(it.id, it.status, it.localUri, it.done, it.total, 0, it.modified, it.sourceUri)) }
        }
    }
}
