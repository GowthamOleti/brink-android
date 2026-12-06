package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkSearchPolicyTest {
    private fun show(id: String, title: String, author: String = "Host", category: String = "Technology", episodes: List<Episode> = emptyList(), feed: String = "https://example.com/$id") =
        Show(id, title, author, category, "", 1, episodes, feed)
    private fun episode(id: String, title: String, body: String = "", published: Long = 0) =
        Episode(id, "show", title, "Brink podcast", body, "https://example.com/$id.mp3", 100, "", 1, publishedAt = published)

    @Test fun lexicalMatchingFoldsLatinAccentsAndCompatibilityCharacters() {
        assertEquals("cafe creme 123", BrinkSearchPolicy.normalizedText("CAFÉ—crème １２３"))
        assertEquals(BrinkSearchPolicy.normalizedText("café"), BrinkSearchPolicy.normalizedText("cafe\u0301"))
        assertEquals("x", BrinkSearchPolicy.normalizedText("x\u0308"))
    }
    @Test fun theSinglePassNormalizerAgreesWithTheFoldingOne() {
        val samples = listOf("Don\u2019t Panic \u2014 Episode 12\u2026", "  Hard\u00A0Fork: AI & You!! ", "\u201CQuoted\u201D \u2018single\u2019 \u2013 dash",
            "UPPER lower 123 mixed_under-score", "", "!!!", "Caf\u00E9 na\u00EFve", "\uFF28\uFF41\uFF52\uFF44", "Emoji \uD83C\uDF99 show", "\u0939\u093F\u0902\u0926\u0940")
        val random = java.util.Random(7)
        val alphabet = "aZ09 .,'\u2019\u2014\u00A0\u00E9\t\n-_!"
        val generated = List(500) { String(CharArray(random.nextInt(24)) { alphabet[random.nextInt(alphabet.length)] }) }
        for (text in samples + generated) assertEquals(text, BrinkSearchPolicy.foldedText(text), BrinkSearchPolicy.normalizedText(text))
    }

    @Test fun indicVowelsAndConjunctsAreNotStripped() {
        assertEquals("हिन्दी తెలుగు", BrinkSearchPolicy.normalizedText("हिन्दी తెలుగు"))
        assertNotEquals(BrinkSearchPolicy.normalizedText("कल"), BrinkSearchPolicy.normalizedText("काल"))
        assertNotEquals(BrinkSearchPolicy.normalizedText("వర"), BrinkSearchPolicy.normalizedText("వార"))
    }
    @Test fun keywordTokensRemoveStopWordsAndDuplicatesWithoutDamagingNonLatinWords() {
        assertEquals(setOf("cafe", "हिन्दी"), BrinkSearchPolicy.keywordTokens("The Café podcast and CAFE हिन्दी episodes"))
        assertEquals("café show", BrinkSearchPolicy.requestKey("  CAFÉ   Show "))
        assertNotEquals(BrinkSearchPolicy.requestKey("café"), BrinkSearchPolicy.requestKey("cafe"))
    }
    @Test fun exactFollowedShowIsFirstAndProviderOrderingIsStable() {
        val followed = show("mine", "Café")
        val local = show("local", "Café conversations")
        val second = show("second", "A semantic recommendation")
        val first = show("first", "Z semantic recommendation")
        val result = BrinkSearchPolicy.results("cafe", "All", listOf(local, followed), setOf("mine"), listOf(first, second))
        assertEquals(listOf("mine", "first", "second", "local"), result.shows.map { it.id })
    }
    @Test fun exactNameLiftsAboveFollowedAndProviderMatchesWithoutReorderingOtherResults() {
        val followed = show("mine", "The Daily Show Companion")
        val prefix = show("prefix", "Daily Show Interviews")
        val named = show("named", "The Daily Show")
        val result = BrinkSearchPolicy.results("daily show", "All", listOf(followed), setOf(followed.id),
            listOf(prefix, named))
        assertEquals(listOf("named", "mine", "prefix"), result.shows.map(Show::id))
    }
    @Test fun remoteFeedUsesSavedIdentityAndNeverDuplicatesIt() {
        val saved = show("saved-id", "Saved", feed = "https://example.com/feed")
        val remote = show("directory-id", "Fresh metadata", feed = saved.feedUrl)
        val result = BrinkSearchPolicy.results("fresh", "All", listOf(saved), emptySet(), listOf(remote, remote))
        assertEquals(listOf("saved-id"), result.shows.map { it.id })
    }
    @Test fun localEpisodeTitleRanksAboveDescriptionAndTiesUseRecency() {
        val newerBody = episode("body", "Other topic", "Space exploration", 1000)
        val oldTitle = episode("title-old", "Space exploration", "", 100)
        val newTitle = episode("title-new", "Space exploration", "", 200)
        val catalog = listOf(show("show", "Brink podcast", episodes = listOf(newerBody, oldTitle, newTitle)))
        val result = BrinkSearchPolicy.results("space exploration", "All", catalog, emptySet(), emptyList())
        assertEquals(listOf("title-new", "title-old", "body"), result.episodes.map { it.id })
    }
    @Test fun categoriesFilterBothShowAndEpisodeSectionsConsistently() {
        val catalog = listOf(show("science", "Space podcast", category = "Science", episodes = listOf(episode("e", "Space"))))
        val result = BrinkSearchPolicy.results("space", "Business", catalog, emptySet(), emptyList())
        assertTrue(result.shows.isEmpty()); assertTrue(result.episodes.isEmpty())
    }
    @Test fun emptyQueryDoesNotMixFollowedShowsOrDirectoryResultsIntoCharts() {
        val followed = show("followed", "Followed", episodes = listOf(episode("e", "Episode")))
        val directory = show("directory", "Previous search result")
        val result = BrinkSearchPolicy.results("", "All", listOf(followed), setOf(followed.id), listOf(directory))
        assertTrue(result.shows.isEmpty())
        assertTrue(result.episodes.isEmpty())
    }
    @Test fun expensiveLocalDerivationCooperatesWithCancellationBeforePublishing() {
        val catalog = listOf(show("show", "Brink", episodes = listOf(episode("e", "Space"))))
        assertTrue(runCatching {
            BrinkSearchPolicy.results("space", "All", catalog, emptySet(), emptyList()) {
                throw kotlinx.coroutines.CancellationException("Superseded")
            }
        }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
    @Test fun repeatedQueryStillRejectsTheOriginalGenerationAndClosingInvalidatesAllResponses() {
        val gate = BrinkSearchRequestGate()
        val originalA = gate.advance(); val b = gate.advance(); val replacementA = gate.advance()
        assertFalse(gate.accepts(originalA)); assertFalse(gate.accepts(b)); assertTrue(gate.accepts(replacementA))
        gate.advance(); assertFalse(gate.accepts(replacementA))
    }
    @Test fun staleAndCancelledFailuresCannotOverwriteTheCurrentQueryState() {
        val gate = BrinkSearchRequestGate()
        val old = gate.advance(); val current = gate.advance()
        assertFalse(gate.acceptsFailure(old, java.io.IOException("Obsolete result")))
        assertFalse(gate.acceptsFailure(current, kotlinx.coroutines.CancellationException("Closed search")))
        assertTrue(gate.acceptsFailure(current, java.io.IOException("Current request failed")))
        gate.advance(); assertFalse(gate.acceptsFailure(current, java.io.IOException("Search closed")))
    }
    @Test fun cacheExpiryDoesNotExtendWhenReadAndLeastRecentlyUsedRowsAreBounded() {
        var now = 0L
        val cache = BrinkDirectoryCache<String>(capacity = 2, ttlMs = 180_000, now = { now })
        cache.put("a", "A"); now = 1; cache.put("b", "B")
        assertEquals("A", cache.get("a")); cache.put("c", "C")
        assertNull(cache.get("b")); assertEquals("C", cache.get("c"))
        now = 179_999; assertEquals("A", cache.get("a"))
        now = 180_000; assertNull(cache.get("a"))
        // Expired rows can still be shown while a fresh copy loads.
        assertEquals("A", cache.peek("a")); assertNull(cache.get("a"))
        cache.clear(); assertNull(cache.get("c"))
    }
    @Test fun successfulEmptyDirectoryAnswerIsReusable() {
        val cache = BrinkDirectoryCache<List<Show>>()
        cache.put("empty", emptyList()); assertNotNull(cache.get("empty")); assertTrue(cache.get("empty")!!.isEmpty())
    }

    @Test fun sameEpisodeRetriesCannotPublishThePreviousRequestsFailureOrLoadingCompletion() {
        val chapters = BrinkSearchRequestGate()
        val original = chapters.advance()
        val retry = chapters.advance()
        assertFalse(chapters.acceptsFailure(original, java.io.IOException("Late old failure")))
        assertFalse(chapters.accepts(original))
        assertTrue(chapters.accepts(retry))
        assertTrue(chapters.acceptsFailure(retry, java.io.IOException("Current failure")))
        assertFalse(chapters.acceptsFailure(retry, kotlinx.coroutines.CancellationException("Closed")))
    }

    @Test fun transcriptAndChapterOwnershipStayIndependentAndRestoreInvalidatesBoth() {
        val transcript = BrinkSearchRequestGate()
        val chapters = BrinkSearchRequestGate()
        val textTicket = transcript.advance()
        val chapterTicket = chapters.advance()
        chapters.advance()
        assertTrue(transcript.accepts(textTicket))
        assertFalse(chapters.accepts(chapterTicket))
        transcript.advance(); chapters.advance()
        assertFalse(transcript.acceptsFailure(textTicket, java.io.IOException("Pre-restore result")))
    }

    @Test fun compactMatchingIgnoresSpacesButKeepsWordBreaks() {
        assertEquals(0, BrinkSearchPolicy.compactIndexOf("hard fork", "hardfork"))
        assertEquals(4, BrinkSearchPolicy.compactIndexOf("the hard fork show", "hardfork"))
        assertEquals(0, BrinkSearchPolicy.compactIndexOf("hardfork", "hardfork"))
        // The match must end on a word break: "hard for kids" is not Hard Fork.
        assertEquals(-1, BrinkSearchPolicy.compactIndexOf("hard for kids", "hardfork"))
        assertEquals(-1, BrinkSearchPolicy.compactIndexOf("ahard fork", "hardfork"))
        assertNull(BrinkSearchPolicy.compactQuery("ab c"))
        assertEquals("hardfork", BrinkSearchPolicy.compactQuery("hard fork"))
    }
    @Test fun squashedPunctuatedAndAccentedNamesFindTheShowAndItsEpisodes() {
        BrinkSearchPolicy.clearIndex()
        val hardFork = show("hard-fork", "Hard Fork", episodes = listOf(
            Episode("e1", "hard-fork", "A.I. and the bubble", "Hard Fork", "", "https://example.com/e1.mp3", 100, "", 1)))
        val other = show("other", "Hardcore History", episodes = listOf(
            Episode("e2", "other", "Too hard for kids", "Hardcore History", "", "https://example.com/e2.mp3", 100, "", 1)))
        val catalog = listOf(other, hardFork)
        for (typed in listOf("hardfork", "HardFork", "Hard-Fork", "hárd fórk")) {
            val result = BrinkSearchPolicy.results(typed, "All", catalog, emptySet(), emptyList())
            assertEquals(typed, "hard-fork", result.shows.firstOrNull()?.id)
            assertEquals(typed, listOf("e1"), result.episodes.map(Episode::id))
        }
        // Split the other way: a squashed title still answers the spelled-out name.
        val squashed = show("squashed", "Hardfork Weekly")
        assertEquals("squashed", BrinkSearchPolicy.results("hard fork", "All", listOf(squashed), emptySet(), emptyList()).shows.single().id)
    }
    @Test fun compactNameStillFindsAFollowedShowWhenTheDirectoryReturnsNothing() {
        BrinkSearchPolicy.clearIndex()
        val hardFork = show("hard-fork", "Hard Fork")
        val result = BrinkSearchPolicy.results("hardfork", "All", listOf(show("x", "Exponent"), hardFork), setOf("hard-fork"), remote = emptyList())
        assertEquals(listOf("hard-fork"), result.shows.map(Show::id))
    }
}
