package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class BrinkSearchParityTest {
    @Test fun crisisSupportMatchesTheIphoneTriggerPhrasesOnly() {
        assertTrue(BrinkCrisisSupport.shouldOfferSupport("  I want to DIE "))
        assertTrue(BrinkCrisisSupport.shouldOfferSupport("self-harm recovery"))
        assertTrue(BrinkCrisisSupport.shouldOfferSupport("i don’t want to live"))
        assertFalse(BrinkCrisisSupport.shouldOfferSupport("Suits podcast"))
        assertFalse(BrinkCrisisSupport.shouldOfferSupport(""))
        assertNull(BrinkCrisisSupport.resource("history of rome", "US"))
    }

    @Test fun crisisSupportUsesTheRegionsOwnLineAndNeverAnotherCountrysNumber() {
        val india = checkNotNull(BrinkCrisisSupport.resource("suicide", "IN", Locale.ENGLISH))
        assertEquals("+919999666555", india.lines.single().dialable)
        assertEquals(BrinkCrisisLine.Reach.CallOrWhatsApp, india.lines.single().reach)
        assertEquals("https://findahelpline.com/countries/in/topics/suicidal-thoughts", india.directoryUrl)
        assertEquals("India", india.countryName)
        // A region with no line in the table gets its own directory page and no number.
        val kenya = checkNotNull(BrinkCrisisSupport.resource("suicidal", "KE", Locale.ENGLISH))
        assertTrue(kenya.lines.isEmpty())
        assertEquals("https://findahelpline.com/countries/ke/topics/suicidal-thoughts", kenya.directoryUrl)
        // No resolvable region: the directory root, never 988.
        val unknown = checkNotNull(BrinkCrisisSupport.resource("suicide", null))
        assertTrue(unknown.lines.isEmpty())
        assertEquals("https://findahelpline.com/", unknown.directoryUrl)
        assertEquals("", unknown.countryName)
        assertEquals(4, BrinkCrisisSupport.resource("suicide", "US")!!.videos.size)
    }

    @Test fun crisisRegionTakesTheFirstRealIsoCode() {
        assertEquals("GB", BrinkCrisisSupport.region("gb", "US"))
        assertEquals("US", BrinkCrisisSupport.region("xx", null, "us"))
        assertNull(BrinkCrisisSupport.region("xx", "", null))
    }

    @Test fun suggesterRanksPrefixesAboveWordPrefixesAboveSubstringsAndSkipsTheQuery() {
        val candidates = listOf(
            BrinkSearchSuggester.Candidate("The Daily", BrinkSearchSuggester.Source.Followed),
            BrinkSearchSuggester.Candidate("Daily Stoic", BrinkSearchSuggester.Source.Followed),
            BrinkSearchSuggester.Candidate("Everydaily", BrinkSearchSuggester.Source.Followed),
            BrinkSearchSuggester.Candidate("daily", BrinkSearchSuggester.Source.Recent),
        )
        assertEquals(listOf("Daily Stoic", "The Daily", "Everydaily"), BrinkSearchSuggester.suggestions("Daily", candidates))
        // Two letters never match inside a word ("Everydaily"); a recent search that starts with them still ranks first.
        assertEquals(listOf("daily", "Daily Stoic", "The Daily"), BrinkSearchSuggester.suggestions("da", candidates))
    }

    @Test fun suggesterPrefersWhatTheListenerTypedBeforeAndFoldsAccents() {
        val candidates = listOf(
            BrinkSearchSuggester.Candidate("Café Stories", BrinkSearchSuggester.Source.LiveResult),
            BrinkSearchSuggester.Candidate("cafe stories", BrinkSearchSuggester.Source.Recent),
        )
        assertEquals(listOf("cafe stories"), BrinkSearchSuggester.suggestions("CAFE", candidates))
        assertEquals(listOf("Café Stories"), BrinkSearchSuggester.narrowing(listOf("Café Stories", "Other"), "cafe s"))
        assertTrue(BrinkSearchSuggester.suggestions("  ", candidates).isEmpty())
    }

    @Test fun recentOpensMoveToTheTopAndStayBounded() {
        val show = BrinkRecentOpen(false, "s1", "Show", "", "", "")
        var opens = emptyList<BrinkRecentOpen>()
        repeat(25) { opens = BrinkSearchRecents.add(opens, BrinkRecentOpen(true, "e$it", "E$it", "", "", "")) }
        opens = BrinkSearchRecents.add(opens, show)
        assertEquals(BrinkSearchRecents.MAX, opens.size)
        assertEquals(show, opens.first())
        opens = BrinkSearchRecents.add(opens, BrinkRecentOpen(true, "e24", "E24 renamed", "", "", ""))
        assertEquals("E24 renamed", opens.first().title)
        assertEquals(1, opens.count { it.id == "e24" })
    }

    @Test fun excerptShowsTheMatchedNotesPassageOnlyWhenTheTitleDoesNotExplainTheMatch() {
        val notes = "<p>In this episode we talk about many things, including the history of the Roman aqueducts " +
            "and how engineers kept water flowing for centuries across the empire.</p>"
        val excerpt = checkNotNull(BrinkSearchExcerpt.of("Episode 12", notes, "aqueducts"))
        assertTrue(excerpt.contains("aqueducts"))
        assertFalse(excerpt.contains("<p>"))
        assertTrue(excerpt.length <= 162)
        assertNull(BrinkSearchExcerpt.of("All about aqueducts", notes, "aqueducts"))
        assertNull(BrinkSearchExcerpt.of("Episode 12", notes, "volcano"))
    }
}
