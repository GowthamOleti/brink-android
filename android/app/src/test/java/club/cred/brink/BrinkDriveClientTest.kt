package club.cred.brink

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkDriveClientTest {
    private val bytes = "{\"format\":\"brink-android\"}".toByteArray()
    private val cohort = "efc5fa95-6f46-43e1-853f-444a310b4efb"
    private val otherCohort = "db9d2f3f-821e-4a9e-b5c6-d0752e0afb07"

    private fun metadata(id: String = "backup_1", checksum: String = BrinkDriveClient.digest(bytes),
        owner: String? = null, name: String = if (owner == null) BrinkDriveClient.NAME else BrinkDriveClient.MANAGED_NAME,
        createdAt: String = "2026-11-02T10:00:00Z") = JSONObject()
        .put("id", id).put("name", name).put("createdTime", createdAt).put("size", bytes.size).put("md5Checksum", checksum)
        .apply { owner?.let { put("appProperties", JSONObject().put(BrinkDriveClient.COHORT_PROPERTY, it)) } }

    private fun page(vararg records: JSONObject, nextPageToken: String? = null, incomplete: Boolean = false): ByteArray =
        JSONObject().put("files", JSONArray(records.toList())).put("incompleteSearch", incomplete)
            .apply { nextPageToken?.let { put("nextPageToken", it) } }.toString().toByteArray()

    @Test fun corruptDownloadIsRejectedBeforeRestore() = runBlocking {
        val client = BrinkDriveClient("test") { _, _, _, _, _ -> "corrupt".toByteArray() }
        assertTrue(runCatching { client.download(BrinkDriveClient.metadata(metadata())) }.isFailure)
    }
    @Test fun completeDownloadReturnsTheDocument() = runBlocking {
        val client = BrinkDriveClient("test") { path, method, _, _, upload ->
            assertEquals("files/backup_1?alt=media", path); assertEquals("GET", method); assertFalse(upload); bytes
        }
        assertEquals("brink-android", client.download(BrinkDriveClient.metadata(metadata())).getString("format"))
    }
    @Test fun metadataRejectsInvalidPathsDatesSizesAndChecksums() {
        for ((key, value) in listOf("id" to "../other?alt=media", "createdTime" to "tomorrow", "size" to -1,
            "size" to 0, "md5Checksum" to "missing")) {
            assertTrue(key, runCatching { BrinkDriveClient.metadata(metadata().put(key, value)) }.isFailure)
        }
    }
    @Test fun failedUploadNeverDeletesExistingRecoveryPoints() = runBlocking {
        var calls = 0
        val client = BrinkDriveClient("test") { _, method, _, _, _ ->
            calls++; assertEquals("POST", method); throw DriveFailure(503)
        }
        assertTrue(runCatching { client.upload(JSONObject(bytes.toString(Charsets.UTF_8))) }.isFailure)
        assertEquals(1, calls)
    }
    @Test fun unverifiableUploadNeverPrunesExistingSnapshots() = runBlocking {
        var calls = 0
        val client = BrinkDriveClient("test", backupCohort = cohort) { _, method, _, _, _ ->
            calls++; assertEquals("POST", method); metadata(checksum = "0".repeat(32), owner = cohort).toString().toByteArray()
        }
        assertTrue(runCatching { client.upload(JSONObject(bytes.toString(Charsets.UTF_8))) }.isFailure)
        assertEquals(1, calls)
    }
    @Test fun verifiedUploadPrunesOnlyItsOwnOlderGenerations() = runBlocking {
        val methods = mutableListOf<String>()
        val saved = metadata(owner = cohort, createdAt = "2026-11-03T10:00:00Z")
        val client = BrinkDriveClient("test", backupCohort = cohort) { path, method, body, type, upload ->
            methods += method
            when (method) {
                "POST" -> {
                    assertTrue(upload)
                    assertTrue(type.startsWith("multipart/related"))
                    val payload = body!!.toString(Charsets.UTF_8)
                    assertTrue(payload.contains("appDataFolder"))
                    assertTrue(payload.contains(BrinkDriveClient.MANAGED_NAME))
                    assertFalse(payload.contains(BrinkDriveClient.NAME))
                    assertTrue(payload.contains(cohort))
                    saved.toString().toByteArray()
                }
                "GET" -> {
                    val query = java.net.URLDecoder.decode(path, "UTF-8")
                    assertTrue(query.contains("spaces=appDataFolder"))
                    assertTrue(query.contains("name = '${BrinkDriveClient.MANAGED_NAME}'"))
                    assertTrue(query.contains("appProperties has { key='${BrinkDriveClient.COHORT_PROPERTY}' and value='$cohort' }"))
                    page(saved, metadata("legacy"), metadata("foreign", owner = otherCohort),
                        metadata("untagged", name = BrinkDriveClient.MANAGED_NAME),
                        metadata("legacy_tagged", owner = cohort, name = BrinkDriveClient.NAME),
                        metadata("backup_2", owner = cohort), metadata("backup_3", owner = cohort),
                        metadata("backup_4", owner = cohort))
                }
                else -> { assertEquals("files/backup_4", path); assertEquals("DELETE", method); byteArrayOf() }
            }
        }
        client.upload(JSONObject(bytes.toString(Charsets.UTF_8)))
        assertEquals(listOf("POST", "GET", "DELETE"), methods)
    }

    @Test fun retentionSkipsWhenListingHasNotConfirmedTheNewGeneration() = runBlocking {
        val methods = mutableListOf<String>()
        val client = BrinkDriveClient("test", backupCohort = cohort) { _, method, _, _, _ ->
            methods += method
            when (method) {
                "POST" -> metadata(owner = cohort).toString().toByteArray()
                "GET" -> page(*Array(4) { metadata("old_${it + 1}", owner = cohort) })
                else -> error("Deletion before visibility could lose recovery points")
            }
        }
        client.upload(JSONObject(bytes.toString(Charsets.UTF_8)))
        assertEquals(listOf("POST", "GET"), methods)
    }

    @Test fun retentionRejectsDifferentMetadataForTheSamePublishedId() = runBlocking {
        val saved = metadata(owner = cohort)
        val client = BrinkDriveClient("test", backupCohort = cohort) { _, method, _, _, _ ->
            when (method) {
                "POST" -> saved.toString().toByteArray()
                "GET" -> page(metadata(owner = cohort, checksum = "1".repeat(32)),
                    *Array(4) { metadata("old_${it + 1}", owner = cohort) })
                else -> error("Changed generation must not authorize deletion")
            }
        }
        assertEquals("backup_1", client.upload(JSONObject(bytes.toString(Charsets.UTF_8))).id)
    }

    @Test fun incompleteListingDoesNotDeleteAnyGeneration() = runBlocking {
        val saved = metadata(owner = cohort)
        val client = BrinkDriveClient("test", backupCohort = cohort) { _, method, _, _, _ ->
            when (method) {
                "POST" -> saved.toString().toByteArray()
                "GET" -> page(saved, *Array(4) { metadata("old_${it + 1}", owner = cohort) }, incomplete = true)
                else -> error("An incomplete listing must never authorize deletion")
            }
        }
        assertEquals("backup_1", client.upload(JSONObject(bytes.toString(Charsets.UTF_8))).id)
    }

    @Test fun unscopedUploadCannotPruneAnotherInstallationsRecoveryPoints() = runBlocking {
        val client = BrinkDriveClient("test") { _, method, _, _, _ ->
            assertEquals("POST", method)
            metadata(owner = otherCohort).toString().toByteArray()
        }
        assertEquals("backup_1", client.upload(JSONObject(bytes.toString(Charsets.UTF_8))).id)
    }

    @Test fun restoreListingCanPageAcrossManagedAndLegacySnapshots() = runBlocking {
        val paths = mutableListOf<String>()
        val client = BrinkDriveClient("test") { path, method, _, _, _ ->
            paths += path
            assertEquals("GET", method)
            val query = java.net.URLDecoder.decode(path, "UTF-8")
            assertTrue(query.contains("name = '${BrinkDriveClient.NAME}' or name = '${BrinkDriveClient.MANAGED_NAME}'"))
            if (!path.contains("pageToken=")) page(metadata(owner = cohort), nextPageToken = "next+page")
            else page(metadata("legacy"))
        }
        val initial = client.backups()
        assertEquals(listOf("backup_1"), initial.backups.map { it.id })
        assertEquals("next+page", initial.nextPageToken)
        val next = client.backups(initial.nextPageToken)
        assertEquals(listOf("legacy"), next.backups.map { it.id })
        assertNull(next.nextPageToken)
        assertTrue(paths.last().contains("pageToken=next%2Bpage"))
    }

    @Test fun restoreVersionsPreserveDatesAndDistinguishKnownSources() = runBlocking {
        val newest = "2026-12-05T11:00:00Z"
        val previous = "2026-12-04T11:00:00Z"
        val sourceProperty = BrinkDriveClient.SOURCE_PROPERTY
        val manual = metadata("manual", owner = cohort, createdAt = newest).apply {
            getJSONObject("appProperties").put(sourceProperty, "manual")
        }
        val scheduled = metadata("scheduled", owner = cohort, createdAt = previous).apply {
            getJSONObject("appProperties").put(sourceProperty, "scheduled")
        }
        val sync = metadata("sync", name = BrinkDriveClient.SYNC_NAME, createdAt = previous)
        val client = BrinkDriveClient("test") { _, _, _, _, _ -> page(manual, scheduled, sync, metadata("old")) }
        val versions = client.backups().backups
        assertEquals(listOf("manual", "scheduled", "sync", "old"), versions.map { it.id })
        assertEquals(listOf(newest, previous, previous, "2026-11-02T10:00:00Z"), versions.map { it.createdAt })
        assertEquals(listOf(DriveBackupSource.Manual, DriveBackupSource.Scheduled, DriveBackupSource.LibrarySync,
            DriveBackupSource.GoogleDrive), versions.map { it.source })
    }

    @Test fun cleanupFailureDoesNotTurnVerifiedBackupIntoFailure() = runBlocking {
        val client = BrinkDriveClient("test") { _, method, _, _, _ ->
            if (method == "POST") metadata().toString().toByteArray() else throw DriveFailure(503)
        }
        assertEquals("backup_1", client.upload(JSONObject(bytes.toString(Charsets.UTF_8))).id)
    }
    @Test fun largeDocumentsMustUseTheStreamingUploadBeforeNetworkAccess() = runBlocking {
        val client = BrinkDriveClient("test") { _, _, _, _, _ -> error("Must not access Drive") }
        val result = runCatching { client.upload(JSONObject().put("large", "x".repeat(2 * 1024 * 1024))) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun retentionKeepsTheNewestThreeAndOneVersionPerDayForAWeek() {
        fun at(id: String, time: String) = DriveBackup(id, time, 10, "0".repeat(32), cohort)
        val owned = listOf(
            at("nov27_10", "2026-11-27T10:00:00Z"), at("nov27_11", "2026-11-27T11:00:00Z"), at("nov27_12", "2026-11-27T12:00:00Z"),
            at("nov27_13", "2026-11-27T13:00:00Z"), at("nov27_14", "2026-11-27T14:00:00Z"),
            at("nov26_08", "2026-11-26T08:00:00Z"), at("nov26_22", "2026-11-26T22:00:00Z"),
            at("nov25", "2026-11-25T09:00:00Z"), at("nov21", "2026-11-21T09:00:00Z"), at("nov20", "2026-11-20T09:00:00Z"),
        )
        assertEquals(setOf("nov27_11", "nov27_10", "nov26_08", "nov20"), BrinkDriveClient.prunable(owned.shuffled()).map { it.id }.toSet())
        // Sync generations keep only their newest copies.
        assertEquals(listOf("nov25", "nov21", "nov20"), BrinkDriveClient.prunable(owned, newest = 7, days = 0).map { it.id })
        assertTrue(BrinkDriveClient.prunable(emptyList()).isEmpty())
    }

    @Test fun changeTriggeredBackupsAreRequestedAtMostOncePerWindow() {
        val window = java.util.concurrent.TimeUnit.MINUTES.toMillis(BrinkDriveBackup.SOON_DELAY_MINUTES)
        assertTrue(BrinkDriveBackupTrigger.shouldRequest(now = 5, last = Long.MIN_VALUE))
        assertFalse(BrinkDriveBackupTrigger.shouldRequest(now = 1_000 + window - 1, last = 1_000))
        assertTrue(BrinkDriveBackupTrigger.shouldRequest(now = 1_000 + window, last = 1_000))
    }
}
