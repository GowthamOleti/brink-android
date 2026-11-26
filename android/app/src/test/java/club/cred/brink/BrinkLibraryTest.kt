package club.cred.brink

import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrinkLibraryTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun rssDurationsSupportSecondsAndColonFormats() {
        assertEquals(6326L, durationSeconds("6326"))
        assertEquals(6326L, durationSeconds("1:45:26"))
        assertEquals(2450L, durationSeconds("40:50"))
        assertEquals(0L, durationSeconds(""))
    }
    @Test fun playbackTimeHandlesNegativeValuesAndHours() {
        assertEquals("0:00", timestamp(-1500))
        assertEquals("1:05", timestamp(65_999))
        assertEquals("1:45:26", timestamp(6_326_000))
    }
    @Test fun libraryToggleAddsAndRemovesWithoutChangingOtherEntries() {
        assertEquals(setOf("one", "two"), toggle(setOf("one"), "two"))
        assertEquals(setOf("two"), toggle(setOf("one", "two"), "one"))
    }

    @Test fun rejectedArtworkLeavesThePreviousCoverAndNoPartialFiles() {
        val original = files.newFile("current.image").apply { writeText("original cover") }
        val oversized = object : InputStream() {
            override fun read() = 0
            override fun read(buffer: ByteArray, offset: Int, count: Int) = count
        }
        val interrupted = object : InputStream() {
            private var started = false
            override fun read(): Int = throw IOException("Picker disconnected")
            override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                if (started) return read()
                started = true
                return count
            }
        }
        assertThrows(IllegalStateException::class.java) { BrinkLocalArtwork.stage(files.root, oversized) {} }
        assertThrows(IOException::class.java) { BrinkLocalArtwork.stage(files.root, interrupted) {} }
        assertEquals("original cover", original.readText())
        assertEquals(listOf(original), files.root.listFiles()?.toList())
    }
}
