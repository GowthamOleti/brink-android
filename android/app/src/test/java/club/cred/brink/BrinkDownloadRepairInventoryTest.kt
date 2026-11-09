package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.os.Environment
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDownloadRepairInventoryTest {
    private lateinit var context: Context
    private lateinit var root: File
    private val columns = arrayOf(DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS,
        DownloadManager.COLUMN_LOCAL_URI, DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
        DownloadManager.COLUMN_TOTAL_SIZE_BYTES, DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP, DownloadManager.COLUMN_URI)
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        File(context.cacheDir, "download-repair-inventory").deleteRecursively()
        root = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)).canonicalFile
        root.mkdirs()
    }
    @After fun cleanup() { File(context.cacheDir, "download-repair-inventory").deleteRecursively() }
    private fun path(id: Int) = File(root, id.toString(16).padStart(64, '0') + ".audio").absolutePath
    private fun cursor(vararg ids: Int): MatrixCursor = MatrixCursor(columns).apply {
        ids.forEach { addRow(arrayOf<Any?>(it.toLong(), DownloadManager.STATUS_SUCCESSFUL, "file://${path(it)}", 99L, 99L, it.toLong(), "https://example.com/$it.mp3")) }
    }
    private fun load(session: String = "session", owner: String = "owner", source: String = "source",
        active: () -> Boolean = { true }, query: () -> Cursor?) =
        BrinkDownloadRepairInventory.loadOrBuild(context, session, owner, source, active, query)

    @Test fun streamsAllRowsAndChecksCancellationAtMostEvery32Rows() {
        val cursor = cursor(*(1..161).toList().toIntArray())
        var read = 0; var lastCheck = 0
        val tracking = object : CursorWrapper(cursor) { override fun moveToNext(): Boolean {
            return super.moveToNext().also { if (it) read++ }
        } }
        load(active = { assertTrue(read - lastCheck <= 32); lastCheck = read; true }, query = { tracking }).use {
            assertEquals(161, read)
            assertEquals(161L, it.lookup(listOf(path(161))).getValue(path(161)).id)
            assertEquals(32, it.lookup((1..32).map(::path)).size)
        }
        assertTrue(cursor.isClosed)
    }
    @Test fun completedInventoryReusedAcrossClosedHandlesWithoutAnotherOsScan() {
        load(query = { cursor(1) }).close()
        load(query = { error("Completed inventory must be reused") }).use {
            assertEquals(1L, it.lookup(listOf(path(1))).getValue(path(1)).id)
        }
    }
    @Test fun ownerAndPublicationChangesRebuildInsteadOfReusingCursorSource() {
        load(query = { cursor(1) }).close()
        load(owner = "new-installation", query = { cursor(2) }).use {
            assertTrue(it.lookup(listOf(path(1))).isEmpty())
            assertEquals(2L, it.lookup(listOf(path(2))).getValue(path(2)).id)
        }
        load(owner = "new-installation", source = "new-publication", query = { cursor(3) }).use {
            assertTrue(it.lookup(listOf(path(2))).isEmpty())
        }
    }
    @Test fun interruptedBuildClosesCursorAndRestartDiscardsPartialRows() {
        val cursor = cursor(*(1..65).toList().toIntArray())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            load(active = { ++checks < 5 }, query = { cursor }).close()
        }
        assertTrue(cursor.isClosed)
        load(query = { cursor(99) }).use {
            assertTrue(it.lookup(listOf(path(1))).isEmpty())
            assertEquals(99L, it.lookup(listOf(path(99))).getValue(path(99)).id)
        }
    }
    @Test fun duplicatePathChoosesLatestModifiedThenIdAndRetainsActiveConflict() {
        val cursor = MatrixCursor(columns).apply {
            addRow(arrayOf<Any?>(1L, DownloadManager.STATUS_RUNNING, "file://${path(1)}", 10L, 99L, 20L, "https://example.com/1"))
            addRow(arrayOf<Any?>(2L, DownloadManager.STATUS_SUCCESSFUL, "file://${path(1)}", 99L, 99L, 30L, "https://example.com/1"))
            addRow(arrayOf<Any?>(3L, DownloadManager.STATUS_SUCCESSFUL, "file://${path(1)}", 99L, 99L, 30L, "https://example.com/1"))
        }
        load(query = { cursor }).use {
            val row = it.lookup(listOf(path(1))).getValue(path(1))
            assertEquals(3L, row.id); assertTrue(row.hasActive)
        }
    }
    @Test fun rejectsForeignPathsTraversalAndSymlinksWithoutAdoptingAnything() {
        val target = File(context.cacheDir, "foreign-audio").apply { writeText("foreign") }
        val link = File(path(1)); Files.deleteIfExists(link.toPath()); Files.createSymbolicLink(link.toPath(), target.toPath())
        try {
            val cursor = MatrixCursor(columns).apply {
                listOf("file://${target.absolutePath}", "file://${root.absolutePath}/../Podcasts/${File(path(2)).name}",
                    "file://${path(1)}", "file://${root.absolutePath}/partial.part", "content://downloads/1").forEachIndexed { i, uri ->
                    addRow(arrayOf<Any?>(i.toLong() + 1, DownloadManager.STATUS_SUCCESSFUL, uri, 99L, 99L, 1L, "https://example.com/a"))
                }
            }
            load(query = { cursor }).use { assertTrue(it.lookup(listOf(path(1), path(2))).isEmpty()) }
        } finally { Files.deleteIfExists(link.toPath()); target.delete() }
    }
    @Test fun oversizedMetadataFailsVisiblyAndDoesNotPublishCompleteInventory() {
        val cursor = MatrixCursor(columns).apply { addRow(arrayOf<Any?>(1L, DownloadManager.STATUS_SUCCESSFUL,
            "file://${path(1)}", 99L, 99L, 1L, "x".repeat(8193))) }
        assertThrows(IOException::class.java) { load(query = { cursor }).close() }
        assertTrue(cursor.isClosed)
        load(query = { cursor(2) }).use { assertEquals(2L, it.lookup(listOf(path(2))).getValue(path(2)).id) }
    }
    @Test fun liveHandlePreservedDuringOrphanCleanupAndStaleOwnerCannotOverwriteIt() {
        load(query = { cursor(1) }).use { original ->
            assertThrows(IOException::class.java) { load(owner = "other", query = { cursor(2) }).close() }
            load(session = "other-session", query = { cursor(3) }).close()
            assertEquals(1L, original.lookup(listOf(path(1))).getValue(path(1)).id)
        }
    }
    @Test fun freshLookupIsTargetedBoundedAndClosesCursor() {
        val cursor = cursor(2, 3)
        val result = BrinkDownloadRepairInventory.queryRows(listOf(2L)) { cursor }
        assertEquals(setOf(2L), result.keys); assertTrue(cursor.isClosed)
        assertThrows(IllegalArgumentException::class.java) {
            BrinkDownloadRepairInventory.queryRows((1L..33L).toList()) { error("No query") }
        }
    }
    @Test fun oversizedFreshResponseFailsInsteadOfSilentlyDroppingRows() {
        val cursor = cursor(*(1..33).toList().toIntArray())
        assertThrows(IOException::class.java) { BrinkDownloadRepairInventory.queryRows(listOf(1L)) { cursor } }
        assertTrue(cursor.isClosed)
    }
    @Test fun cacheBudgetFailsVisiblyWithoutDeletingALiveInventory() {
        load(query = { cursor(1) }).use {
            val cache = File(context.cacheDir, "download-repair-inventory")
            val activeFile = requireNotNull(cache.listFiles()).single { file -> file.extension == "db" }
            RandomAccessFile(activeFile, "rw").use { file -> file.setLength(BrinkDownloadRepairInventory.MAX_CACHE_BYTES) }
            assertThrows(IOException::class.java) { load(session = "second-session", query = { cursor(2) }).close() }
            assertTrue(activeFile.exists())
        }
    }
    @Test fun lookupRejectsOversizedBatch() {
        load(query = { cursor(1) }).use { inventory ->
            assertThrows(IllegalArgumentException::class.java) { inventory.lookup((1..33).map(::path)) }
        }
    }
}
