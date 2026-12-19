package club.cred.brink

import club.cred.brink.thirdparty.glasscast.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], application = android.app.Application::class, manifest = org.robolectric.annotation.Config.NONE)
class BrinkAdPrintTest {
    private fun episode(seed: Int, offset: Int, insert: Int): AudioPrint {
        val builder = PrintBuilder()
        val random = Random(seed)
        val spot = Random(insert)
        repeat(900) { frame ->
            val source = if (frame in offset until offset + 320) spot else random
            val block = FloatArray(AudioPrint.HOP) { (source.nextFloat() - .5f) * (if (seed == 1) .4f else .9f) }
            builder.feed(block, block.size)
        }
        return builder.finish()
    }

    @Test fun findsSharedAudioAtDifferentOffsetsAndLevelsButIgnoresUnrelatedAudio() {
        val a = episode(1, 200, 42)
        val b = episode(2, 410, 42)
        val matches = PrintMatcher.runs(PrintMatcher.pairs(a, b))
        assertTrue(matches.any { it.startFrame in 195..205 && it.endFrame in 510..525 && PrintMatcher.offsetOf(it.group) == 210 })
        assertTrue(PrintMatcher.runs(PrintMatcher.pairs(a, episode(3, 200, 45))).isEmpty())
    }

    @Test fun bothDownloadsGetTheirOwnBoundariesAndMatchesSurviveRestart() = kotlinx.coroutines.runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val store = AdPrints(app)
        store.analyze("one", "first", episode(1, 200, 42))
        assertTrue(store.results.value.getValue("one").ads.isEmpty())
        store.analyze("two", "second", episode(2, 410, 42))
        val restored = AdPrints(app).results.value
        assertEquals(store.results.value, restored)
        assertTrue(restored.getValue("one").ads.single().first in 12_000L..13_000L)
        assertTrue(restored.getValue("two").ads.single().first in 26_000L..27_000L)
    }

    @Test fun sameShowNeedsMultipleExamplesAndCommonThemeIsProtected() {
        val repeat = AdRules.Repeat(120_000, 150_000, "b", "show")
        val two = listOf(repeat, repeat.copy(other = "c"))
        assertTrue(AdRules.ads("show", 400_000, listOf(repeat), 5).isEmpty())
        assertTrue(AdRules.ads("show", 400_000, two, 4).isEmpty())
        assertEquals(listOf(120_000L..150_000L), AdRules.ads("show", 400_000, two, 5))
        assertTrue(AdRules.ads("show", 400_000, two.map { it.copy(startMs = 0, endMs = 30_000) }, 3).isEmpty())
        assertEquals(1, AdRules.ads("other", 400_000, listOf(repeat), 1).size)
    }

    @Test fun undoProtectsAgainstOverlappingDetectorsAndUpdatedMatches() {
        val skipped = mutableListOf<BrinkAdSpan>()
        val publisher = BrinkPublisherAdAutoSkip(listOf(BrinkAdSpan(10_000, 35_000)), skipped)
        assertNotNull(publisher.take(10_000, emptySet()))
        val detected = BrinkPublisherAdAutoSkip(listOf(BrinkAdSpan(10_100, 34_000)), skipped)
        assertNull(detected.take(10_100, emptySet()))
        assertNull(detected.untilNext(10_000, emptySet()))
    }

    @Test fun differentDownloadsAndDifferentDurationsDoNotAuthorizeJumps() {
        val copy = OfflineDownload("ep", 1, 8, bytes = 5000)
        assertNotEquals(BrinkAdPrints.key(copy), BrinkAdPrints.key(copy.copy(downloadId = 2)))
        val record = AdPrints.Record("ep", "show", 90_000, 0, 0, emptyList(), listOf(10_000L..30_000L))
        assertTrue(BrinkAdPrints.spans(record, 86_999).isEmpty())
        val auto = BrinkPublisherAdAutoSkip(BrinkAdPrints.spans(record, 90_000))
        assertEquals(30_000L, auto.take(11_000, emptySet())?.end)
        assertNull(auto.take(11_000, emptySet()))
    }
}
