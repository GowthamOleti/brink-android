package club.cred.brink

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrinkOnboardingLanguagesTest {
    private fun language(xml: String) = BrinkFeedParser.channelLanguage(xml.reader())

    @Test fun readsOnlyFeedLevelDeclarationsAndStopsBeforeTheBody() {
        assertEquals("te-IN", language("<rss><channel><language> te-IN </language><item>"))
        assertEquals("fr", language("""<feed xmlns="http://www.w3.org/2005/Atom" xml:lang="fr"><entry>"""))
        assertEquals("", language("<rss><channel><item><language>hi</language></item></channel></rss>"))
        assertEquals("", language("""<rss xmlns:x="urn:other"><channel><x:language>te</x:language></channel></rss>"""))
        assertEquals("", language("""<feed xmlns="http://www.w3.org/2005/Atom"><entry xml:lang="en"/></feed>"""))
    }

    @Test fun matchesPrimaryLanguageOnlyAndRejectsUnknownOrMixedDeclarations() {
        assertTrue(onboardingLanguageMatches("te", "TE_in"))
        assertTrue(onboardingLanguageMatches("hi", "hin"))
        assertTrue(onboardingLanguageMatches("en", "en-GB"))
        assertTrue(onboardingLanguageMatches("zh", "zh-Hant-TW"))
        for (tag in listOf("hi-IN", "en-IN", "te,hi", "te--IN", "mul", "und", "", "Telugu")) {
            assertFalse(tag, onboardingLanguageMatches("te", tag))
        }
    }

    @Test fun filtersEveryCandidateAndRechecksCachedDeclarationsAfterLanguageSwitch() = runBlocking {
        val tags = listOf("en-US", "", "te-IN", "hi-IN", "te")
        val shows = tags.indices.map { Show("$it", "Telugu", "Publisher", "", "", 1, emptyList(), "https://example.org/$it") }
        var calls = 0
        val verifier = BrinkOnboardingLanguages { url ->
            calls++
            tags[url.substringAfterLast('/').toInt()]
        }
        val matched = verifier.filter(shows, "te", 2)
        assertEquals(listOf("2", "4"), matched.map { it.id })
        assertEquals(listOf("te-IN", "te"), matched.map { it.language })
        assertEquals(listOf("0"), verifier.filter(shows, "en", 3).map { it.id })
        assertTrue(verifier.filter(shows, "fr", 3).isEmpty())
        assertEquals(5, calls)
    }

    @Test fun unavailableFeedsDoNotBecomeRecommendations() = runBlocking {
        val verifier = BrinkOnboardingLanguages { throw java.io.IOException() }
        val show = Show("1", "English", "Publisher", "", "", 1, emptyList(), "https://example.org/feed")
        assertTrue(verifier.filter(listOf(show), "en", 1).isEmpty())
    }
}
