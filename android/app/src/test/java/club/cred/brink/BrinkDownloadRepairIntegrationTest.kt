package club.cred.brink

import android.app.ActivityManager
import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment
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
        drainBrinkPersistence()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-downloads", "brink-native", "brink-progress", "brink-extras").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().putString("installation", owner).commit()
        context.getSharedPreferences("brink-download-enqueue", Context.MODE_PRIVATE).edit().clear().commit()
        BrinkStorage.restoring = false; BrinkDownloadPlaybackProtection.update(emptySet())
        RecordingDownloadManager.rows.clear(); RecordingDownloadManager.enqueued = 0; RecordingDownloadManager.removed.clear()
        RecordingDownloadManager.failEnqueue = null
        RecordingDownloadManager.afterEnqueue = null
        RecordingDownloadManager.queryUnavailable = false
        RecordingDownloadManager.deleteOnRemove = false
        downloads = BrinkDownloads(context)
    }
    @After fun cleanup() {
        BrinkDeviceProfile.clearForTests()
        BrinkDownloadPlaybackProtection.update(emptySet()); BrinkStorage.restoring = false
        files.forEach { it.delete() }; files.clear(); drainBrinkPersistence(); BrinkStorage.closeForTests()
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
        assertEquals(1, repair().skipped); assertFalse(downloads.remove(id))
        assertTrue(file.exists()); assertEquals(-2L, mapping())
        BrinkStorage.write(context, "playback", PlaybackSnapshot().json().toString())
        BrinkDownloadPlaybackProtection.update(setOf(id))
        assertEquals(1, repair().skipped); assertFalse(downloads.remove(id))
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

    @Test fun failedItemAdmissionLeavesEarlierTransferOwnedAndDoesNotRetryIt() {
        BrinkDeviceProfile.clearForTests()
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        Shadows.shadowOf(activityManager).apply {
            setIsLowRamDevice(false)
            setMemoryClass(256)
            setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 6L * 1024 * 1024 * 1024 })
        }
        assertFalse(BrinkDeviceProfile.from(context).constrained)
        fun queued(id: String) = JSONObject().put("id", id).put("showId", "show").put("title", id)
            .put("showTitle", "Show").put("audio", "https://example.com/$id.mp3").put("mimeType", "audio/mpeg")
        prefs().edit().putString("pending", JSONObject().put("a", queued("a")).put("b", queued("b")).toString()).commit()
        RecordingDownloadManager.failEnqueue = 2

        assertThrows(IllegalStateException::class.java) { downloads.drainPending(BrinkStorage.restoreEpoch()) }
        assertEquals(1001L, mapping("a"))
        assertNull(mapping("b"))
        assertTrue(downloads.lookup("b")!!.pendingSlot)

        RecordingDownloadManager.failEnqueue = null
        assertEquals(1, downloads.drainPending(BrinkStorage.restoreEpoch()))
        assertEquals(1001L, mapping("a"))
        assertEquals(1003L, mapping("b"))
    }

    @Test fun outerRollbackRemovesEnqueuedPlatformTransfer() {
        assertThrows(IllegalStateException::class.java) {
            BrinkStorage.transaction(context) {
                downloads.request(preview(id))
                error("Later operation was rolled back")
            }
        }
        assertNull(mapping())
        assertEquals(listOf(1001L), RecordingDownloadManager.removed)
    }

    private fun interruptEnqueue(value: Episode, complete: Boolean = false, automatic: Boolean = false) {
        RecordingDownloadManager.afterEnqueue = { transfer ->
            RecordingDownloadManager.rows[transfer] = row(transfer, value.id,
                if (complete) DownloadManager.STATUS_SUCCESSFUL else DownloadManager.STATUS_PENDING,
                if (complete) Uri.fromFile(audio(value.id)).toString() else null)
            // The platform inserted the row, but Brink never received its ID or committed ownership.
            error("Process stopped after Android accepted the transfer")
        }
        assertThrows(IllegalStateException::class.java) {
            downloads.request(value, automatic = automatic, unmeteredOnly = automatic, expectedBytes = 320L)
        }
        assertNull(mapping(value.id))
        assertTrue(RecordingDownloadManager.removed.isEmpty())
        assertTrue(downloads.hasInterruptedTransfer())
        RecordingDownloadManager.afterEnqueue = null
        BrinkStorage.closeForTests()
        downloads = BrinkDownloads(context)
    }

    @Test fun queuedOrphanWithNoLocalUriIsAdoptedWithoutEnrollingAgain() {
        val value = episode
        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())
        // This unrelated row is outside the legacy pass and below the journal's admission fence.
        RecordingDownloadManager.rows[70] = row(70, status = DownloadManager.STATUS_PENDING, uri = null)
        interruptEnqueue(value)

        downloads.request(value)

        assertEquals(1001L, mapping())
        assertEquals(DownloadManager.STATUS_PENDING, downloads.lookup(id)?.status)
        assertEquals(1, RecordingDownloadManager.enqueued)
        assertFalse(downloads.hasInterruptedTransfer())
        assertTrue(RecordingDownloadManager.removed.isEmpty())
    }

    @Test fun finishedOrphanRestoresAutomaticOwnershipAndOfflineCopyProof() {
        interruptEnqueue(episode, complete = true, automatic = true)

        assertTrue(downloads.recoverInterruptedTransfers())
        assertEquals(1001L, mapping())
        assertEquals(320L, downloads.automaticReservedBytes(downloads.snapshot()))
        assertNotNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        RecordingDownloadManager.rows.clear()
        assertTrue(downloads.completedCopy(id)?.recoveredFile == true)
        assertEquals(1, RecordingDownloadManager.enqueued)
    }

    @Test fun unavailableOrAmbiguousAndroidInventoryDoesNotAuthorizeAnotherTransfer() {
        interruptEnqueue(episode)
        RecordingDownloadManager.queryUnavailable = true
        assertThrows(IllegalStateException::class.java) { downloads.request(episode) }
        RecordingDownloadManager.queryUnavailable = false
        RecordingDownloadManager.rows[1002] = row(1002, status = DownloadManager.STATUS_PENDING, uri = null)
        assertThrows(IllegalStateException::class.java) { downloads.request(episode) }
        assertNull(mapping())
        assertEquals(1, RecordingDownloadManager.enqueued)
        assertTrue(downloads.hasInterruptedTransfer())
    }

    @Test fun recoveringAQueueAdmissionConsumesItsWaitingSlotWithoutAnotherEnqueue() {
        val source = JSONObject().put("id", id).put("showId", "show").put("title", "Episode")
            .put("showTitle", "Show").put("audio", episode.audio).put("mimeType", "audio/mpeg")
        prefs().edit().putString("pending", JSONObject().put(id, source).toString()).commit()
        RecordingDownloadManager.afterEnqueue = { transfer ->
            RecordingDownloadManager.rows[transfer] = row(transfer, status = DownloadManager.STATUS_PAUSED, uri = null)
            error("Process stopped before the queue transaction committed")
        }
        val epoch = BrinkStorage.restoreEpoch()
        assertThrows(IllegalStateException::class.java) { downloads.drainPending(epoch) }
        assertTrue(downloads.hasPending())
        RecordingDownloadManager.afterEnqueue = null

        assertEquals(0, downloads.drainPending(epoch))
        assertFalse(downloads.hasPending())
        assertEquals(1001L, mapping())
        assertEquals(1, RecordingDownloadManager.enqueued)
    }

    @Test fun aJournalLeftAfterCommitLeavesExistingOwnershipIntact() {
        val device = context.getSharedPreferences("brink-download-enqueue", Context.MODE_PRIVATE)
        var savedIntent: Map<String, *>? = null
        RecordingDownloadManager.afterEnqueue = { transfer ->
            savedIntent = device.all
            RecordingDownloadManager.rows[transfer] = row(transfer, status = DownloadManager.STATUS_RUNNING, uri = null)
        }
        downloads.request(episode)
        assertFalse(downloads.hasInterruptedTransfer())
        requireNotNull(savedIntent).forEach { (key, value) -> device.edit().putString(key, value as String).commit() }

        assertTrue(downloads.recoverInterruptedTransfers())
        assertEquals(1001L, mapping())
        assertEquals(1, RecordingDownloadManager.enqueued)
        assertTrue(RecordingDownloadManager.removed.isEmpty())
        assertFalse(downloads.hasInterruptedTransfer())
    }

    private fun saveCatalog(vararg episodes: Episode) {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", 0, episodes.toList())))
    }

    @Test fun legacyMigrationClaimsFinishedTransfersByTheirStoredFilename() {
        saveCatalog(episode)
        val file = audio()
        val original = file.readBytes()
        // A publisher redirect may have changed Android's source URL.
        RecordingDownloadManager.rows[7] = row().copy(sourceUri = "https://cdn.example.com/redirected.mp3")

        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())

        assertEquals(7L, mapping())
        assertFalse(downloads.hasUnscannedLegacyTransfers())
        assertFalse(id in downloads.automaticIds())
        assertNotNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertArrayEquals(original, file.readBytes())
        RecordingDownloadManager.rows.clear()
        downloads.request(episode)
        assertEquals(7L, mapping())
        assertNoOsMutation()
    }

    @Test fun requestReattachesRunningLegacyDownloadBeforeStartingAnother() {
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_RUNNING)

        downloads.request(episode)

        assertEquals(7L, mapping())
        assertEquals(DownloadManager.STATUS_RUNNING, downloads.lookup(id)?.status)
        assertNoOsMutation()
    }

    @Test fun legacyMigrationMatchesAPathlessWaitingTransferToOneCatalogEpisode() {
        saveCatalog(episode, preview("same-audio").copy(title = "Other episode", audio = episode.audio))
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_PAUSED, uri = null)
            .copy(title = episode.title, description = episode.showTitle)
        val pending = JSONObject().put("automatic", false)
        prefs().edit().putString("pending", JSONObject().put(id, pending).toString()).commit()

        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())

        assertEquals(7L, mapping())
        assertNull(mapping("same-audio"))
        assertFalse(downloads.hasPending())
        assertEquals(DownloadManager.STATUS_PAUSED, downloads.lookup(id)?.status)
        assertNoOsMutation()
    }

    @Test fun ambiguousPathlessLegacyTransferWaitsForFilenameProof() {
        saveCatalog(episode, preview("same-metadata").copy(audio = episode.audio))
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_PENDING, uri = null)
            .copy(title = episode.title, description = episode.showTitle)

        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())
        assertNull(mapping())
        assertThrows(IllegalStateException::class.java) { downloads.request(episode) }
        assertNoOsMutation()

        val copy = audio()
        RecordingDownloadManager.rows[7] = row(uri = Uri.fromFile(copy).toString())
        downloads.recoverLegacyCompletion(7)

        assertEquals(7L, mapping())
        assertNull(mapping("same-metadata"))
        assertNoOsMutation()
    }

    @Test fun legacyTransferWithAChangedUrlStillPreventsAnUnverifiedDuplicate() {
        saveCatalog(episode)
        RecordingDownloadManager.rows[7] = row(status = DownloadManager.STATUS_PAUSED, uri = null)
            .copy(title = episode.title, description = episode.showTitle, sourceUri = "https://cdn.example.com/redirected.mp3")

        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())

        assertNull(mapping())
        assertThrows(IllegalStateException::class.java) { downloads.request(episode) }
        assertNoOsMutation()
    }

    @Test fun legacyMigrationUsesBoundedPagesAcrossStorageReopen() {
        val episodes = (1..34).map { preview("legacy-$it") }
        saveCatalog(*episodes.toTypedArray())
        episodes.forEachIndexed { index, value ->
            RecordingDownloadManager.rows[1L + index] = row(1L + index, value.id, DownloadManager.STATUS_RUNNING)
        }
        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())
        assertEquals(32, episodes.count { mapping(it.id) != null })
        assertTrue(downloads.hasUnscannedLegacyTransfers())

        BrinkStorage.closeForTests()
        downloads = BrinkDownloads(context)
        downloads.recoverLegacyBatch(BrinkStorage.restoreEpoch())

        assertEquals(34, episodes.count { mapping(it.id) != null })
        assertFalse(downloads.hasUnscannedLegacyTransfers())
        assertNoOsMutation()
    }

    @Test fun legacyRecoveryKeepsAndroidsNumberedCopyOnRemovableStorage() {
        val (wrapped, card) = removableContext()
        val name = BrinkDownloadCopyStore.filename(id).removeSuffix(".audio") + "-2.audio"
        val file = File(card, name).also { it.writeBytes(ByteArray(100)); files.add(0, it) }
        RecordingDownloadManager.rows[7] = row(uri = Uri.fromFile(file).toString())

        BrinkDownloads(wrapped).request(episode)

        assertEquals(7L, mapping())
        assertTrue(file.isFile)
        assertNoOsMutation()
    }

    private fun removableContext(): Pair<Context, File> {
        val primary = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS))
        val removable = Files.createTempDirectory(context.cacheDir.toPath(), "removable-podcasts").toFile()
        ShadowEnvironment.setExternalStorageRemovable(removable, true)
        ShadowEnvironment.setExternalStorageState(removable, Environment.MEDIA_MOUNTED)
        files += removable
        val wrapped = object : ContextWrapper(context) {
            override fun getExternalFilesDirs(type: String?): Array<File> = arrayOf(primary, removable)
        }
        return wrapped to removable
    }

    @Test fun verifiedDownloadMovesFromPrimaryToCardAndBackWithoutDownloadingAgain() {
        val primary = audio()
        val bytes = primary.readBytes()
        val (wrapped, card) = removableContext()
        val cardFile = File(card, primary.name).also { files.add(0, it) }
        val relocated = BrinkDownloads(wrapped)
        mappings(id to 7)
        RecordingDownloadManager.rows[7] = row()
        RecordingDownloadManager.deleteOnRemove = true
        relocated.setLocation(BrinkDownloadLocation.REMOVABLE)

        assertEquals("content://downloads/all_downloads/7", relocated.completedCopy(id)?.localUri)
        assertEquals(1, relocated.relocate().processed)
        assertFalse(primary.exists())
        assertEquals(-2L, mapping())
        assertArrayEquals(bytes, cardFile.readBytes())
        assertEquals(Uri.fromFile(cardFile.canonicalFile).toString(), relocated.completedCopy(id)?.localUri)
        assertEquals(BrinkDownloadManagementResult(0, 0), relocated.relocate())

        relocated.setLocation(BrinkDownloadLocation.PRIMARY)
        assertEquals(1, relocated.relocate().processed)
        assertFalse(cardFile.exists())
        assertArrayEquals(bytes, primary.readBytes())
        assertEquals(0, RecordingDownloadManager.enqueued)
    }

    @Test fun relocationPreservesTheOriginalWhenTheTargetAlreadyExists() {
        val primary = audio()
        val (wrapped, card) = removableContext()
        val cardFile = File(card, primary.name).also { it.writeText("keep"); files.add(0, it) }
        val relocated = BrinkDownloads(wrapped)
        mappings(id to 7)
        RecordingDownloadManager.rows[7] = row()
        relocated.setLocation(BrinkDownloadLocation.REMOVABLE)

        assertEquals(BrinkDownloadManagementResult(0, 1), relocated.relocate())
        assertEquals(7L, mapping())
        assertTrue(primary.exists())
        assertEquals("keep", cardFile.readText())
        assertNoOsMutation()
    }

    @Test fun removableCompletionReceiptRecoversAfterTheOsRowDisappears() {
        val (wrapped, card) = removableContext()
        val local = File(card, BrinkDownloadCopyStore.filename(id)).also { it.writeBytes(ByteArray(100)); files.add(0, it) }
        downloads = BrinkDownloads(wrapped)
        val saved = row(uri = Uri.fromFile(local).toString())
        mappings(id to saved.id)
        RecordingDownloadManager.rows[saved.id] = saved

        downloads.captureCompleted(saved.id)
        assertNotNull(BrinkDownloadCopyStore.lookup(wrapped, id, owner))
        RecordingDownloadManager.rows.clear()
        assertEquals(1, repair().repaired)
        assertEquals(-2L, mapping())
        assertEquals(Uri.fromFile(local.canonicalFile).toString(), downloads.completedCopy(id)?.localUri)
    }

    @Test fun downloadFileProofRejectsContentUrisAndSiblingDirectories() {
        val (wrapped, card) = removableContext()
        val filename = BrinkDownloadCopyStore.filename(id)
        val sibling = File(card.parentFile, card.name + "-old")
        assertNull(BrinkDownloadCopyStore.fileForUri(wrapped, id, Uri.fromFile(File(sibling, filename)).toString()))
        assertNull(BrinkDownloadCopyStore.fileForUri(wrapped, id, "content://downloads/all_downloads/7"))
        assertEquals(File(card.canonicalFile, filename),
            BrinkDownloadCopyStore.fileForUri(wrapped, id, Uri.fromFile(File(card, filename)).toString()))
    }

    @Implements(DownloadManager::class)
    class RecordingDownloadManager {
        companion object {
            internal val rows = linkedMapOf<Long, BrinkDownloadRepairInventory.Row>()
            var enqueued = 0
            val removed = mutableListOf<Long>()
            var failEnqueue: Int? = null
            var afterEnqueue: ((Long) -> Unit)? = null
            var queryUnavailable = false
            var deleteOnRemove = false
        }
        @Implementation fun enqueue(request: DownloadManager.Request): Long {
            enqueued++
            check(enqueued != failEnqueue) { "Android could not enroll the transfer" }
            return (1000L + enqueued).also { afterEnqueue?.invoke(it) }
        }
        @Implementation fun remove(vararg ids: Long): Int {
            removed += ids.toList()
            ids.forEach { id ->
                val row = rows.remove(id)
                if (deleteOnRemove) row?.localUri?.let(Uri::parse)?.path?.let(::File)?.delete()
            }
            return ids.size
        }
        @Implementation fun getUriForDownloadedFile(id: Long): Uri? = rows[id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }
            ?.let { Uri.parse("content://downloads/all_downloads/$id") }
        @Implementation fun query(query: DownloadManager.Query): Cursor? {
            if (queryUnavailable) return null
            val ids = org.robolectric.util.ReflectionHelpers.getField<LongArray?>(query, "mIds")
            return MatrixCursor(arrayOf(DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS, DownloadManager.COLUMN_LOCAL_URI,
                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR, DownloadManager.COLUMN_TOTAL_SIZE_BYTES, DownloadManager.COLUMN_REASON,
                DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP, DownloadManager.COLUMN_URI, DownloadManager.COLUMN_TITLE, DownloadManager.COLUMN_DESCRIPTION)).apply {
                rows.values.filter { ids == null || it.id in ids }.forEach {
                    addRow(arrayOf<Any?>(it.id, it.status, it.localUri, it.done, it.total, 0, it.modified, it.sourceUri, it.title, it.description))
                }
            }
        }
    }
}
