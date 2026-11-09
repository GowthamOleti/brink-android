package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDownloadCopyStoreTest {
    private lateinit var context: Context
    private val owner = "this-installation"
    private val id = "episode-é-🎧"
    private val files = mutableListOf<File>()
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().clear().putString("installation", owner).commit()
    }
    @After fun tearDown() {
        files.forEach { it.delete() }; files.clear(); BrinkStorage.closeForTests()
    }
    private fun audio(episode: String = id): File = requireNotNull(BrinkDownloadCopyStore.expectedFile(context, episode)).also {
        it.parentFile!!.mkdirs(); it.delete(); it.writeBytes(ByteArray(100) { index -> index.toByte() }); files += it
    }
    private fun record(file: File = audio(), episode: String = id): BrinkDownloadCopyStore.Copy {
        val evidence = requireNotNull(BrinkDownloadCopyStore.evidence(context, episode, file))
        return requireNotNull(BrinkDownloadCopyStore.recordCompleted(context, episode, 7, evidence, owner))
    }
    @Test fun filenameUsesStableUtf8DigestAndNeverIncludesEpisodePath() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.audio", BrinkDownloadCopyStore.filename("abc"))
        assertTrue(BrinkDownloadCopyStore.filename("../../$id").matches(Regex("[0-9a-f]{64}\\.audio")))
    }
    @Test fun deviceOwnerReadDoesNotMintIdentity() {
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().clear().commit()
        assertNull(BrinkDownloadCopyStore.deviceOwner(context))
        assertTrue(context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).all.isEmpty())
    }
    @Test fun completedReceiptRoundTripsWithoutGlobalIdManifest() {
        val copy = record()
        assertEquals(copy, BrinkDownloadCopyStore.lookup(context, id, owner))
        val header = JSONObject(requireNotNull(BrinkStorage.read(context, "collections-v1/download-copies/header")))
        assertEquals(2, header.length()); assertFalse(header.has("ids"))
        assertTrue(copy.fileUri.startsWith("file:")); assertEquals(100L, copy.bytes)
    }
    @Test fun platformRootAliasIsCanonicalizedWithoutTrustingAudioSymlinks() {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "copy-root-").toFile()
        val real = File(directory, "real").also { it.mkdir() }
        val alias = File(directory, "alias")
        Files.createSymbolicLink(alias.toPath(), real.toPath())
        val aliased = object : ContextWrapper(context) {
            override fun getExternalFilesDir(type: String?): File = alias
        }
        val expected = requireNotNull(BrinkDownloadCopyStore.expectedFile(aliased, id))
        try {
            expected.writeBytes(ByteArray(100) { 7 })
            val evidence = requireNotNull(BrinkDownloadCopyStore.evidence(aliased, id))
            val copy = requireNotNull(BrinkDownloadCopyStore.recordCompleted(aliased, id, 7, evidence, owner))
            assertEquals(copy, BrinkDownloadCopyStore.metadata(aliased, id, owner))
            assertEquals(copy, BrinkDownloadCopyStore.lookup(aliased, id, owner))
            val foreign = File(directory, "foreign").also { it.writeBytes(ByteArray(100) { 8 }) }
            expected.delete(); Files.createSymbolicLink(expected.toPath(), foreign.toPath())
            assertEquals(copy, BrinkDownloadCopyStore.metadata(aliased, id, owner))
            assertNull(BrinkDownloadCopyStore.lookup(aliased, id, owner))
            assertFalse(BrinkDownloadCopyStore.removeFile(aliased, id, owner))
            assertTrue(foreign.exists())
        } finally {
            expected.delete(); alias.delete(); directory.deleteRecursively()
        }
    }
    @Test fun metadataRetainsOwnershipAfterFileChangesButLookupStillRejectsIt() {
        val file = audio(); val copy = record(file)
        file.writeBytes(byteArrayOf(1))
        assertEquals(copy, BrinkDownloadCopyStore.metadata(context, id, owner))
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        file.delete()
        assertEquals(copy, BrinkDownloadCopyStore.metadata(context, id, owner))
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
    }
    @Test fun sourceMarkerIsStableUntilFirstRecordOwnerOrGenerationChanges() {
        val empty = BrinkDownloadCopyStore.sourceMarker(context, owner)
        assertEquals(empty, BrinkDownloadCopyStore.sourceMarker(context, owner))
        assertNull(BrinkStorage.read(context, "collections-v1/download-copies/header"))
        val file = audio(); record(file)
        val recorded = BrinkDownloadCopyStore.sourceMarker(context, owner)
        assertNotEquals(empty, recorded)
        record(file)
        assertEquals(recorded, BrinkDownloadCopyStore.sourceMarker(context, owner))
        BrinkDownloadCopyStore.clearForOwnerChange(context)
        val reset = BrinkDownloadCopyStore.sourceMarker(context, owner)
        assertNotEquals(recorded, reset)
        assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().putString("installation", "other").commit()
        assertNotEquals(reset, BrinkDownloadCopyStore.sourceMarker(context, owner))
        assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
    }
    @Test fun metadataRejectsMisboundUriEvenWhileTheExpectedFileExists() {
        audio(); record()
        val key = "collections-v1/download-copies/copy/" + BrinkDownloadCopyStore.filename(id).removeSuffix(".audio")
        val json = JSONObject(requireNotNull(BrinkStorage.read(context, key)))
        for (uri in listOf("file:///foreign/" + BrinkDownloadCopyStore.filename(id), "content://downloads/7")) {
            BrinkStorage.write(context, key, json.put("uri", uri).toString())
            assertNull(BrinkDownloadCopyStore.metadata(context, id, owner))
        }
    }
    @Test fun unknownFileCannotBecomeDownloadedThroughLookupOrDelete() {
        val file = audio()
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertFalse(BrinkDownloadCopyStore.removeFile(context, id, owner))
        assertTrue(file.exists())
    }
    @Test fun truncatedChangedOrMissingFileInvalidatesReceiptButKeepsMetadata() {
        val file = audio(); val copy = record(file)
        file.writeBytes(byteArrayOf(1))
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertFalse(BrinkDownloadCopyStore.removeFile(context, id, owner)); assertTrue(file.exists())
        file.writeBytes(ByteArray(100)); file.setLastModified(copy.modifiedAt + 10_000)
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        file.delete(); assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertTrue(BrinkDownloadCopyStore.forget(context, id, owner))
    }
    @Test fun generationResetAndInstallationChangeInvalidateOldAuthority() {
        val file = audio(); val first = record(file)
        BrinkDownloadCopyStore.clearForOwnerChange(context)
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        val second = record(file); assertNotEquals(first.generation, second.generation)
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().putString("installation", "other").commit()
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertNull(BrinkDownloadCopyStore.lookup(context, id, "other"))
        assertFalse(BrinkDownloadCopyStore.removeFile(context, id, owner)); assertTrue(file.exists())
        assertNull(BrinkDownloadCopyStore.recordCompleted(context, id, 8, requireNotNull(BrinkDownloadCopyStore.evidence(context, id)), owner))
    }
    @Test fun staleEvidenceCannotPublishCompletion() {
        val file = audio(); val before = requireNotNull(BrinkDownloadCopyStore.evidence(context, id))
        file.writeBytes(byteArrayOf(3))
        assertNull(BrinkDownloadCopyStore.recordCompleted(context, id, 7, before, owner))
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
    }
    @Test fun foreignPathAndSymlinkAtExpectedPathAreNotReceiptEvidence() {
        val foreign = File(context.cacheDir, "foreign-audio").also { it.writeText("foreign"); files += it }
        assertNull(BrinkDownloadCopyStore.evidence(context, id, foreign))
        val expected = audio(); expected.delete()
        Files.createSymbolicLink(expected.toPath(), foreign.toPath())
        assertNull(BrinkDownloadCopyStore.evidence(context, id))
        assertFalse(BrinkDownloadCopyStore.removeFile(context, id, owner)); assertTrue(foreign.exists())
    }
    @Test fun explicitRemovalDeletesOnlyValidatedCopyAndForgetsReceipt() {
        val file = audio(); record(file)
        val neighbor = audio("neighbor"); record(neighbor, "neighbor")
        assertTrue(BrinkDownloadCopyStore.removeFile(context, id, owner))
        assertFalse(file.exists()); assertNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertTrue(neighbor.exists()); assertNotNull(BrinkDownloadCopyStore.lookup(context, "neighbor", owner))
    }
    @Test fun missingFileRemovalSucceedsAndForgetsOnlyValidReceipt() {
        val file = audio(); record(file); file.delete()
        assertTrue(BrinkDownloadCopyStore.removeFile(context, id, owner))
        assertFalse(BrinkDownloadCopyStore.forget(context, id, owner))
        assertTrue(BrinkDownloadCopyStore.removeFile(context, id, owner))
        assertFalse(BrinkDownloadCopyStore.removeFile(context, id, "foreign-owner"))
    }
    @Test fun forgetIsMetadataOnlyAndRequiresCurrentOwner() {
        val file = audio(); record(file)
        assertFalse(BrinkDownloadCopyStore.forget(context, id, "other"))
        assertNotNull(BrinkDownloadCopyStore.lookup(context, id, owner))
        assertTrue(BrinkDownloadCopyStore.forget(context, id, owner)); assertTrue(file.exists())
        assertFalse(BrinkDownloadCopyStore.forget(context, id, owner))
    }
    @Test fun malformedOrMisboundReceiptIsNeverReturnedOrDeleted() {
        val file = audio(); record(file)
        val key = "collections-v1/download-copies/copy/" + BrinkDownloadCopyStore.filename(id).removeSuffix(".audio")
        val json = JSONObject(requireNotNull(BrinkStorage.read(context, key))).put("id", "another-episode")
        BrinkStorage.write(context, key, json.toString())
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner)); assertFalse(BrinkDownloadCopyStore.removeFile(context, id, owner))
        assertTrue(file.exists())
        BrinkStorage.write(context, key, "{broken")
        assertNull(BrinkDownloadCopyStore.lookup(context, id, owner)); assertTrue(file.exists())
    }
}
