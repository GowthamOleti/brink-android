package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkShowPreviewWindowTest {
    private fun episode(id: String, title: String = "Episode $id") =
        Episode(id, "show", title, "Show", "", "https://example.com/$id.mp3", 100, "", 1)

    @Test fun aRebuiltIndexKeepsThePreviousPreviewsUntilItsOwnPagesLoad() {
        val first = BrinkShowPreviewWindow()
        val a = episode("a"); val b = episode("b")
        first.pages[0] = listOf(a, b)

        val next = BrinkShowPreviewWindow(first.retained())
        assertSame(a, next.carried["a"])
        assertSame(b, next.carried["b"])
        assertTrue(next.pages.isEmpty())
    }

    @Test fun aWindowThatNeverLoadedPassesOnWhatItCarried() {
        val first = BrinkShowPreviewWindow()
        val a = episode("a")
        first.pages[0] = listOf(a)
        // A second rebuild arrives before the first one's pages load.
        val second = BrinkShowPreviewWindow(first.retained())
        val third = BrinkShowPreviewWindow(second.retained())
        assertSame(a, third.carried["a"])
    }

    @Test fun anInterruptedLoadStillPassesOnRowsItHadNotReloaded() {
        val a = episode("a"); val b = episode("b")
        val window = BrinkShowPreviewWindow(mapOf("a" to a, "b" to b))
        val freshA = episode("a", "Fresh A")
        window.pages[0] = listOf(freshA)
        val next = BrinkShowPreviewWindow(window.retained())
        assertSame(freshA, next.carried["a"])
        assertSame(b, next.carried["b"])
    }

    @Test fun unchangedPreviewsKeepTheirInstanceAndChangedOnesAreReplaced() {
        val a = episode("a"); val b = episode("b")
        val window = BrinkShowPreviewWindow(mapOf("a" to a, "b" to b))
        val retitled = episode("b", "Retitled")
        val page = window.reuse(listOf(episode("a"), retitled, episode("c")))
        assertSame(a, page[0])
        assertSame(retitled, page[1])
        assertEquals("c", page[2].id)
    }

    @Test fun nothingCarriedLeavesPagesUntouched() {
        val page = listOf(episode("a"))
        assertSame(page, BrinkShowPreviewWindow().reuse(page))
    }
}
