package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkQueueSearchTest {
    @Test fun blankQueryKeepsEverything() {
        val search = BrinkQueueSearch(" \n\t\u00a0")
        assertFalse(search.isActive)
        assertTrue(search.matches("", null, ""))
    }

    @Test fun wordsCanSpanFieldsAndLatinAccentsFold() {
        val search = BrinkQueueSearch("CAFÉ astronomy orbit")
        assertTrue(search.matches("A cafe conversation", "Astronomy Weekly", "<p>Tracking orbits</p>"))
        assertFalse(search.matches("A café conversation", "Comedy Weekly", "Tracking orbits"))
        assertFalse(BrinkQueueSearch("starship").matches("star", "ship", ""))
    }

    @Test fun markupDoesNotMatchAndEntitiesShowAsText() {
        val description = "<a href='https://tracker.example'>Rock &amp; roll</a> &nbsp; &quot;live&quot;"
        assertTrue(BrinkQueueSearch("rock & roll \"live\"").matches("", null, description))
        assertFalse(BrinkQueueSearch("tracker").matches("", null, description))
        assertFalse(BrinkQueueSearch("tracker").matches("", null, "Rock &amp; roll <a href='https://tracker.exa"))
    }

    @Test fun punctuationRemainsLiteralAndIndicMarksArePreserved() {
        assertTrue(BrinkQueueSearch("[live]").matches("Comedy [Live]", null, ""))
        assertFalse(BrinkQueueSearch("[live]").matches("Comedy Live", null, ""))
        assertTrue(BrinkQueueSearch("मेला").matches("आज का मेला", null, ""))
        assertFalse(BrinkQueueSearch("मेला").matches("आज का माला", null, ""))
    }

    @Test fun matchingKeepsTheInputOrder() {
        val queue = listOf("Comedy One", "Science", "Comedy Two", "History")
        val search = BrinkQueueSearch("comedy")
        assertEquals(listOf("Comedy One", "Comedy Two"), queue.filter { search.matches(it, null, "") })
        assertEquals(listOf("Comedy One", "Science", "Comedy Two", "History"), queue)
    }

    @Test fun refinementsCanReusePriorMatchesButBroaderSearchesCannot() {
        val previous = BrinkQueueSearch("café astr")
        assertTrue(BrinkQueueSearch("cafe astronomy weekly").refines(previous))
        assertTrue(BrinkQueueSearch("astronomy cafe").refines(previous))
        assertFalse(BrinkQueueSearch("cafe").refines(previous))
        assertFalse(BrinkQueueSearch("cafe cosmology").refines(previous))
    }
}
