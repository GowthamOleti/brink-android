package club.cred.brink

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkDriveClientTest {
    private val bytes = "{\"format\":\"brink-android\"}".toByteArray()
    private fun metadata(id: String = "backup_1", checksum: String = BrinkDriveClient.digest(bytes)) = JSONObject()
        .put("id", id).put("createdTime", "2026-11-02T10:00:00Z").put("size", bytes.size).put("md5Checksum", checksum)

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
            "size" to BrinkDriveClient.MAX_BYTES + 1, "md5Checksum" to "missing")) {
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
        val client = BrinkDriveClient("test") { _, method, _, _, _ ->
            calls++; assertEquals("POST", method); metadata(checksum = "0".repeat(32)).toString().toByteArray()
        }
        assertTrue(runCatching { client.upload(JSONObject(bytes.toString(Charsets.UTF_8))) }.isFailure)
        assertEquals(1, calls)
    }
    @Test fun verifiedUploadCreatesPrivateSnapshotThenKeepsThreeNewest() = runBlocking {
        val methods = mutableListOf<String>()
        val client = BrinkDriveClient("test") { path, method, body, type, upload ->
            methods += method
            when (method) {
                "POST" -> {
                    assertTrue(upload); assertTrue(type.startsWith("multipart/related"))
                    val payload = body!!.toString(Charsets.UTF_8)
                    assertTrue(payload.contains("appDataFolder")); assertTrue(payload.contains(BrinkDriveClient.NAME))
                    metadata().toString().toByteArray()
                }
                "GET" -> {
                    assertTrue(path.contains("spaces=appDataFolder"))
                    JSONObject().put("files", JSONArray().apply { (1..4).forEach { put(metadata("backup_$it")) } }).toString().toByteArray()
                }
                else -> { assertEquals("files/backup_4", path); assertEquals("DELETE", method); byteArrayOf() }
            }
        }
        client.upload(JSONObject(bytes.toString(Charsets.UTF_8)))
        assertEquals(listOf("POST", "GET", "DELETE"), methods)
    }
    @Test fun cleanupFailureDoesNotTurnVerifiedBackupIntoFailure() = runBlocking {
        val client = BrinkDriveClient("test") { _, method, _, _, _ ->
            if (method == "POST") metadata().toString().toByteArray() else throw DriveFailure(503)
        }
        assertEquals("backup_1", client.upload(JSONObject(bytes.toString(Charsets.UTF_8))).id)
    }
    @Test fun oversizedBackupIsRejectedBeforeNetworkAccess() = runBlocking {
        val client = BrinkDriveClient("test") { _, _, _, _, _ -> error("Must not access Drive") }
        val result = runCatching { client.upload(JSONObject().put("large", "x".repeat(BrinkDriveClient.MAX_BYTES))) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }
}
