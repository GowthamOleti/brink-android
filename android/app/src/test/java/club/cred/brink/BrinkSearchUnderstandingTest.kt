package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkSearchUnderstandingTest {
    private val u = BrinkSearchUnderstanding
    private fun show(id: String, title: String, author: String = "Host") =
        Show(id, title, author, "Technology", "", 1, emptyList(), "https://example.com/$id")

    @Test fun fillerAroundTheRequestIsDropped() {
        assertEquals("true crime", u.cleaned("that podcast about true crime"))
        assertEquals("joe rogan", u.cleaned("Joe Rogan podcast"))
        assertEquals("lex fridman", u.cleaned("play lex fridman latest episode"))
        assertEquals("history", u.cleaned("podcasts about history"))
        assertEquals("soo good", u.cleaned("sooooo good"))
        // A title is never emptied, and leading articles of real titles survive.
        assertEquals("podcast", u.cleaned("podcast"))
        assertEquals("this american life", u.cleaned("this american life"))
        assertEquals("the daily show", u.cleaned("The Daily Show"))
    }

    @Test fun distanceCountsSwapsOnceAndStopsAtBudget() {
        assertEquals(1, u.distance("rogan", "rogen", 2))
        assertEquals(1, u.distance("histroy", "history", 2))
        assertEquals(3, u.distance("abc", "xyz", 2))
        assertEquals(0, u.distance("same", "same", 0))
    }

    @Test fun matchUnderstandsTyposSquashedWordsAndInitials() {
        assertTrue(u.match("joe rogen experience", "the joe rogan experience") >= .6f)
        assertTrue(u.match("hardcorehistory", "dan carlins hardcore history") >= .8f)
        assertTrue(u.match("tal", "this american life") >= .9f)
        assertTrue(u.match("serial", "serial") == 1f)
        assertTrue(u.match("cooking", "the daily") < .3f)
    }

    @Test fun namesTitleForgivesTyposButNotOtherShows() {
        assertTrue(u.namesTitle("joe rogen experience", "the joe rogan experience"))
        assertTrue(u.namesTitle("hubermanlab", "huberman lab"))
        assertTrue(u.namesTitle("the daily", "the daily"))
        assertFalse(u.namesTitle("daily", "the daily show companion"))
        assertFalse(u.namesTitle("crime", "crime junkie"))
        assertFalse(u.namesTitle("cafe", "cafe conversations"))
        assertTrue(u.namesTitle("tal", "this american life"))
    }

    @Test fun topResultCardGoesToAShowNamedInPart() {
        assertTrue(u.leads("joe rogan", "the joe rogan experience"))
        assertTrue(u.leads("joe rogen", "the joe rogan experience"))
        assertTrue(u.leads("huberman", "huberman lab"))
        assertTrue(u.leads("Lex Fridman podcast", "lex fridman podcast"))
        assertTrue(u.leads("tal", "this american life"))
        assertFalse(u.leads("joe rogan", "flagrant"))
        assertFalse(u.leads("cooking", "the daily"))
    }

    @Test fun correctionFixesUnknownWordsAndSplitsSquashedOnes() {
        val vocabulary = u.vocabulary(sequenceOf("The Joe Rogan Experience", "Huberman Lab", "Andrew Huberman"))
        assertEquals("joe rogan", u.correction("joe rogen", vocabulary))
        assertEquals("history", u.correction("histroy podcast", vocabulary))
        assertEquals("huberman lab", u.correction("hubermanlab", vocabulary))
        assertNull(u.correction("huberman lab", vocabulary))
    }

    @Test fun alternativesTryTheFixThenTheCleanedQueryThenTheShowName() {
        val vocabulary = u.vocabulary(sequenceOf("The Joe Rogan Experience"))
        assertEquals(listOf("joe rogan elon musk", "joe rogen elon musk", "joe rogan"), u.alternatives("joe rogen elon musk podcast", vocabulary))
        assertTrue(u.alternatives("joe rogan", vocabulary).isEmpty())
    }

    @Test fun satisfiedNeedsAStrongTopMatch() {
        assertTrue(u.satisfied("the daily", listOf("The Daily")))
        assertFalse(u.satisfied("joe rogen", listOf("Something else", "Unrelated")))
        assertFalse(u.satisfied("anything", emptyList()))
    }

    @Test fun highlightsMarkMatchedWordsInTheOriginalText() {
        val title = "The Joe Rogan Experience"
        val marked = u.highlights(title, "joe rogen").map { title.substring(it) }
        assertEquals(listOf("Joe", "Rogan"), marked)
        assertEquals(listOf("Café"), u.highlights("Café Society", "cafe").map { "Café Society".substring(it) })
    }

    @Test fun libraryFindsShowsDespiteTyposAndInitials() {
        val catalog = listOf(show("rogan", "The Joe Rogan Experience"), show("tal", "This American Life"), show("other", "Cooking Hour"))
        assertEquals(listOf("rogan"), BrinkSearchPolicy.results("joe rogen", "All", catalog, emptySet(), emptyList()).shows.map { it.id })
        assertEquals(listOf("tal"), BrinkSearchPolicy.results("tal", "All", catalog, emptySet(), emptyList()).shows.map { it.id })
    }

    @Test fun plainlyNamedShowLiftsAboveProviderOrderDespiteTypo() {
        val result = BrinkSearchPolicy.results("joe rogen experience", "All", emptyList(), emptySet(),
            listOf(show("clip", "Rogan Clips Weekly"), show("jre", "The Joe Rogan Experience")))
        assertEquals("jre", result.shows.first().id)
    }

    @Test fun correctionWidensLocalEpisodeMatches() {
        val episode = Episode("e1", "show", "Talking with Elon Musk", "Brink podcast", "", "https://example.com/e1.mp3", 100, "", 1)
        val catalog = listOf(Show("show", "Brink podcast", "Host", "Technology", "", 1, listOf(episode), "https://example.com/show"))
        assertTrue(BrinkSearchPolicy.results("elon muks", "All", catalog, emptySet(), emptyList()).episodes.isEmpty())
        assertEquals(listOf("e1"), BrinkSearchPolicy.results("elon muks", "All", catalog, emptySet(), emptyList(),
            correction = "elon musk").episodes.map { it.id })
    }
}
