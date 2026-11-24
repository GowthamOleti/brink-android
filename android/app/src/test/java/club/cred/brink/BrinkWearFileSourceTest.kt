package club.cred.brink

import android.app.Application
import android.content.Context
import android.net.Uri
import club.cred.brink.wear.protocol.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkWearFileSourceTest {
    private var statFile: File? = null
    // Only the native stat boundary is substituted. Byte reads and ownership
    // checks still use the production ContentResolver and actual descriptors.
    private fun source() = BrinkWearFileSource(context) {
        val file = statFile!!
        BrinkWearFileStat(1, 1, file.length(), file.lastModified(), file.lastModified())
    }
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @After fun teardown() { BrinkStorage.closeForTests(); statFile = null }
    private fun save(file: File) {
        statFile = file
        val episode = Episode("episode", "local-files", "Private", "Files", "", Uri.fromFile(file).toString(), 60, "", 0)
        BrinkCatalogStore.save(context, listOf(Show("local-files", "Files", "", "", "", 0, listOf(episode))))
    }

    @Test fun onlyExactSavedIdsCanReadOwnedLocalAudio() {
        val bytes = ByteArray(70001) { (it % 251).toByte() }
        val file = File(context.filesDir, "audio/owned.mp3").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        save(file)
        val source = source()
        val info = source.read(BrinkPeerRequest.FileInfo("episode")) as BrinkPeerResponse.FileInfo
        assertEquals(bytes.size.toLong(), info.size)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, info.digest)
        val chunk = source.read(BrinkPeerRequest.Chunk("episode", info.digest, 65536)) as BrinkPeerResponse.Chunk
        assertArrayEquals(bytes.copyOfRange(65536, bytes.size), chunk.bytes)
        assertEquals(BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable), source.read(BrinkPeerRequest.FileInfo(file.path)))
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun filesOutsideTheAudioDirectoryAndSymlinksAreNeverOpened() {
        val outside = File(context.filesDir, "private.txt").apply { writeText("unrelated app data") }
        save(outside)
        val source = source()
        assertEquals(BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable), source.read(BrinkPeerRequest.FileInfo("episode")))
        val link = File(context.filesDir, "audio/link.mp3").apply { parentFile!!.mkdirs() }
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        save(link)
        assertEquals(BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable), source.read(BrinkPeerRequest.FileInfo("episode")))
        assertTrue(outside.exists())
    }

    @Test fun aChangedSourceRejectsChunksForTheOldDigest() {
        val file = File(context.filesDir, "audio/changed.mp3").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(100) { 1 }) }
        save(file)
        val source = source()
        val old = source.read(BrinkPeerRequest.FileInfo("episode")) as BrinkPeerResponse.FileInfo
        file.writeBytes(ByteArray(101) { 2 })
        assertEquals(BrinkPeerResponse.Error(BrinkPeerStatus.Changed), source.read(BrinkPeerRequest.Chunk("episode", old.digest, 0)))
    }
}
