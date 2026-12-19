package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkCarouselTitleTest {
    @Test fun keepsFinalTwoWordsTogether() {
        assertEquals("The future of space\u00A0travel", brinkCarouselTitle("The future of space travel"))
        assertEquals("Three short\u00A0words", brinkCarouselTitle("Three short  words  "))
        assertEquals("One more\u00A0thing", brinkCarouselTitle("One more\nthing"))
    }

    @Test fun preservesShortTitlesAndUnspacedText() {
        for (title in listOf("", "Today", "Daily News", "今日新闻")) {
            assertEquals(title, brinkCarouselTitle(title))
        }
    }
}
