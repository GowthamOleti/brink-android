package club.cred.brink

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkTranscriptCacheTest {
    @Test fun streamedCacheRetainsEveryCueAndUnicodeWithoutAnAggregateJsonCopy() {
        val directory = java.nio.file.Files.createTempDirectory("brink-transcript-cache").toFile()
        try {
            val cues = List(5000) { index -> TranscriptCue(index * 1000L, index * 1000L + 900, "Words 😀 हिन्दी తెలుగు $index") }
            val file = File(directory, "transcript.json")
            BrinkTranscriptCache.write(file, cues)
            assertEquals(cues, BrinkRepository.parseTranscript(BrinkTranscriptCache.read(file)))
        } finally { directory.deleteRecursively() }
    }
    @Test fun exceedingCacheBudgetPreservesThePreviouslyCommittedTranscript() {
        val directory = java.nio.file.Files.createTempDirectory("brink-transcript-cache-limit").toFile()
        try {
            val file = File(directory, "transcript.json")
            val original = listOf(TranscriptCue(0, 1000, "Saved words"))
            BrinkTranscriptCache.write(file, original)
            val before = file.readText()
            assertTrue(runCatching { BrinkTranscriptCache.write(file, listOf(TranscriptCue(0, 1000, "x".repeat(500))), maxBytes = 100) }.isFailure)
            assertEquals(before, file.readText())
        } finally { directory.deleteRecursively() }
    }
    @Test fun oversizedExistingCacheIsRejectedBeforeReadingItsPayload() {
        val directory = java.nio.file.Files.createTempDirectory("brink-transcript-existing-limit").toFile()
        try {
            val file = File(directory, "transcript.json")
            java.io.RandomAccessFile(file, "rw").use { it.setLength(BrinkTranscriptCache.MAX_BYTES + 1) }
            assertTrue(runCatching { BrinkTranscriptCache.read(file) }.isFailure)
            assertEquals(BrinkTranscriptCache.MAX_BYTES + 1, file.length())
        } finally { directory.deleteRecursively() }
    }
}
