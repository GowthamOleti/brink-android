package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlinx.coroutines.CancellationException

class BrinkOnboardingPolicyTest {
    @Test fun feedOutlinesMissingTheirUrlCountAsInvalidButFoldersDoNot() {
        val xml = """
            <opml><body><outline text="A folder">
                <outline text="Missing RSS URL" type="RSS"/>
                <outline text="Missing Atom URL" type="atom"/>
            </outline></body></opml>
        """.trimIndent()
        val parsed = BrinkImportFiles.readOpml(xml.reader())
        assertEquals(emptyList<String>(), parsed.urls)
        assertEquals(BrinkOpmlSkips(duplicates = 0, invalid = 2), parsed.skipped)
    }

    private val policy = BrinkOnboardingPolicy

    @Test fun englishKeepsDefaultTopicsAndOtherLanguagesChangeTilesAndSkippedSuggestions() {
        assertEquals(policy.topics, policy.topicsFor("en"))
        val hindi = policy.topicsFor("hi")
        val telugu = policy.topicsFor("te")
        assertEquals(listOf("Comedy", "News", "Business", "Sports"), hindi.take(4).map { it.name })
        assertEquals(listOf("Entertainment", "Music", "Comedy", "History"), telugu.take(4).map { it.name })
        assertEquals(telugu.take(4), policy.suggestionTopics(emptyList(), telugu))
        assertEquals(listOf("Music"), policy.suggestionTopics(listOf("Music"), telugu).map { it.name })
        assertFalse(hindi.any { it.name == "Music" })
        assertEquals(telugu.size, telugu.distinctBy { it.name }.size)
    }

    @Test fun selectedTopicsSurviveLanguageChangesAndCanBeRemovedOnReplay() {
        val selected = setOf("Music", "Tech")
        val choices = policy.topicsFor("en", selected)
        assertTrue(choices.map { it.name }.containsAll(selected))
        assertEquals(setOf("Tech"), policy.mergeTopics(selected, listOf("Tech"), true, choices))
        assertEquals(listOf(1310, 1489), BrinkPodcastCharts.categories(setOf("Music", "News")).map { it.genre })
    }

    @Test fun directorySearchSeparatesLanguagesSharingTheSameStorefront() {
        val space = policy.topics.single { it.name == "Space" }
        assertEquals("Hindi अंतरिक्ष", policy.directoryQuery(space, "Hindi", "अंतरिक्ष"))
        assertEquals("Telugu అంతరిక్షం", policy.directoryQuery(space, "Telugu", "అంతరిక్షం"))
        assertEquals(space.query, policy.directoryQuery(space, "", "Space"))
    }

    @Test fun firstRunIncludesImportAndReplayStartsAtTopics() {
        assertEquals(BrinkOnboardingPage.Welcome, policy.firstPage(replay = false, signedInWithGoogle = false))
        assertEquals(BrinkOnboardingPage.Intro, policy.firstPage(replay = false, signedInWithGoogle = true))
        assertEquals(BrinkOnboardingPage.Topics, policy.firstPage(replay = true, signedInWithGoogle = true))
        assertEquals(BrinkOnboardingPage.Import, policy.back(BrinkOnboardingPage.Topics, replay = false))
        assertEquals(BrinkOnboardingPage.Intro, policy.back(BrinkOnboardingPage.Import, replay = false))
        assertNull(policy.back(BrinkOnboardingPage.Topics, replay = true))
        assertEquals(BrinkOnboardingPage.Topics, policy.back(BrinkOnboardingPage.Suggestions, replay = true))
    }

    @Test fun firstRunPickDoesNotClearRestoredTopics() {
        val restored = setOf("True Crime", "History")
        assertEquals(restored, policy.mergeTopics(restored, emptyList(), replay = false))
    }

    @Test fun catalogUsesFeaturedOrderAndCuratedNicheCharts() {
        assertEquals(listOf("Tech", "Design", "Product", "True Crime"), policy.topics.take(4).map { it.name })
        assertEquals(19, policy.topics.map { it.name }.toSet().size)
        val crypto = policy.topics.first { it.name == "Crypto" }
        assertEquals(listOf(1499409058, 1123922160, 1434060078, 1482455669), crypto.pinned)
        assertEquals(listOf(1412), crypto.genres)
    }

    @Test fun importedFollowsIncludeExistingSubscriptionsAndRejectOnlyFailedBatch() {
        assertTrue(policy.imported(BrinkSubscriptionImportProgress(added = 1, failed = 2)))
        assertTrue(policy.imported(BrinkSubscriptionImportProgress(alreadyFollowed = 1)))
        assertFalse(policy.imported(BrinkSubscriptionImportProgress(total = 2, processed = 2, failed = 2)))
    }

    @Test fun completionCountsDistinctPicksAndOffersAnExitWhenCatalogCannotReachThree() {
        val followed = setOf("https://a.example/rss")
        val second = show("https://b.example/rss")
        val third = show("https://c.example/rss")
        val target = policy.followTarget(replay = true)
        assertEquals(1, policy.remaining(followed, listOf(second.feedUrl, second.feedUrl, followed.single()), target))
        assertEquals(0, policy.remaining(followed, listOf(second.feedUrl, third.feedUrl), target))
        assertFalse(policy.canContinueWithCurrentLibrary(loading = true, followed, listOf(second), emptyList()))
        assertTrue(policy.canContinueWithCurrentLibrary(loading = false, followed, listOf(second, second), emptyList()))
        assertFalse(policy.canContinueWithCurrentLibrary(loading = false, followed, listOf(second, third), emptyList()))
        assertFalse(policy.canContinueWithCurrentLibrary(loading = false, followed, listOf(second), listOf(third.feedUrl)))
    }

    @Test fun firstRunRequiresSixDistinctSavedFollows() {
        val followed = (1..5).map { "https://show-$it.example/rss" }.toSet()
        val sixth = "https://show-6.example/rss"
        val target = policy.followTarget(replay = false)
        assertEquals(6, target)
        assertEquals(1, policy.remaining(followed, listOf(followed.first(), followed.first()), target))
        assertEquals(0, policy.remaining(followed, listOf(sixth, sixth), target))
        assertTrue(policy.canFinish(replay = false, followedCount = followed.size))
        assertTrue(policy.canFinish(replay = false, followedCount = (followed + sixth).size))
        assertTrue(policy.canFinish(replay = true, followedCount = 0))
        assertTrue(policy.suggestionTopics(emptyList()).isNotEmpty())
    }

    @Test fun firstRunCanSkipFollowsOnlyWhenNothingCanBePicked() {
        assertTrue(policy.offersFollowSkip(replay = false, offline = true, loading = false, hasSuggestions = false))
        assertTrue(policy.offersFollowSkip(replay = false, offline = true, loading = false, hasSuggestions = true))
        assertTrue(policy.offersFollowSkip(replay = false, offline = false, loading = false, hasSuggestions = false))
        assertFalse(policy.offersFollowSkip(replay = false, offline = false, loading = false, hasSuggestions = true))
        assertFalse(policy.offersFollowSkip(replay = false, offline = false, loading = true, hasSuggestions = false))
        assertFalse(policy.offersFollowSkip(replay = true, offline = true, loading = false, hasSuggestions = false))
        assertTrue(policy.canFinish(replay = false, followedCount = 0, skippedFollows = true))
        assertTrue(policy.canFinish(replay = false, followedCount = 0, skippedFollows = false))
    }

    @Test fun firstRunMergesRestoredTopicsWhileReplayUpdatesOnlyCurrentCatalogChoices() {
        val saved = setOf("True Crime", "History")
        assertEquals(saved, policy.mergeTopics(saved, emptyList(), replay = false))
        assertEquals(saved + "Gaming", policy.mergeTopics(saved, listOf("Gaming"), replay = false))
        assertEquals(setOf("History", "Gaming"), policy.mergeTopics(saved, listOf("Gaming"), replay = true))
    }

    @Test fun candidateShelfIsBoundedAndDoesNotRetainRichPayloads() {
        val first = show("https://a.example/rss").copy(description = "Long description", episodes = listOf(
            Episode("id", "show", "An episode", "A show", "Body", "audio", 12, "Date", 1)))
        val candidates = policy.candidates(sequenceOf(show(""), first, first, show("https://b.example/rss"),
            show("https://c.example/rss")), limit = 2)
        assertEquals(listOf(first.feedUrl, "https://b.example/rss"), candidates.map { it.feedUrl })
        assertTrue(candidates.all { it.description.isEmpty() && it.episodes.isEmpty() })
    }

    @Test fun opmlReviewUsesSourceTitlesWithoutChangingTheSharedFeedList() {
        val file = File.createTempFile("onboarding-opml", ".opml")
        try {
            file.writeText("""
                <opml version="2.0"><body>
                    <outline text="A shared folder">
                        <outline text="A &amp; B" xmlUrl="https://a.example/rss"/>
                        <outline title="Second show" text="Fallback" xmlUrl="https://b.example/rss"/>
                        <outline text="Duplicate" xmlUrl="https://a.example/rss"/>
                    </outline>
                </body></opml>
            """.trimIndent())
            val titles = mutableMapOf<String, String>()
            val urls = BrinkImportFiles.opml(file) { url, title -> titles[url] = title }
            assertEquals(BrinkImportFiles.opml(file), urls)
            assertEquals(mapOf("https://a.example/rss" to "A & B", "https://b.example/rss" to "Second show"), titles)
            val cancelled = runCatching { BrinkImportFiles.opml(file, checkActive = { throw CancellationException("Stopped") }) }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
        } finally {
            file.delete()
        }
    }

    @Test fun opmlKeepsValidSchemeVariantsAndDeduplicatesTrimmedUrls() {
        val xml = """
            <opml version="2.0"><body><outline text="Folder">
                <outline text="First" xmlUrl="HTTPS://first.example/rss?one=1&amp;two=2"/>
                <outline text="Second" xmlUrl="  https://second.example/rss  "/>
                <outline text="Duplicate" xmlUrl="https://second.example/rss"/>
                <outline text="Local file" xmlUrl="file:///not-a-feed"/>
                <outline text="Malformed HTTP URL" xmlUrl="https:///missing-host"/>
            </outline></body></opml>
        """.trimIndent()
        val expected = listOf("HTTPS://first.example/rss?one=1&two=2", "https://second.example/rss")
        val fixture = File.createTempFile("opml-variants", ".opml")
        try {
            fixture.writeText(xml)
            val titles = mutableMapOf<String, String>()
            val read = BrinkImportFiles.readOpml(fixture) { url, title -> titles[url] = title }
            assertEquals(expected, read.urls)
            assertEquals(BrinkOpmlSkips(duplicates = 1, invalid = 2), read.skipped)
            assertEquals(read, BrinkImportFiles.readOpml(xml.reader()))
            assertEquals(mapOf(expected[0] to "First", expected[1] to "Second"), titles)
            assertEquals(expected, BrinkFeedParser.parseOpml(xml))

            val invalid = xml.replace("&amp;", "&")
            fixture.writeText(invalid)
            val notice = BrinkNotice.text(R.string.brink_ui2_opml_invalid_file)
            assertEquals(notice, runCatching { BrinkImportFiles.opml(fixture) }.exceptionOrNull()?.brinkNotice())
            assertEquals(notice, runCatching { BrinkFeedParser.parseOpml(invalid) }.exceptionOrNull()?.brinkNotice())
        } finally {
            fixture.delete()
        }
    }

    @Test fun screenshotCandidatesFilterPocketCastsChromeAndRepeatedOrPrivateText() {
        val lines = listOf(
            BrinkScreenshotLine("Pocket Casts", .04f),
            BrinkScreenshotLine("12:45 PM", .04f),
            BrinkScreenshotLine("someone@example.com", .04f),
            BrinkScreenshotLine(" 99% Invisible ", .03f),
            BrinkScreenshotLine("99% INVISIBLE", .02f),
            BrinkScreenshotLine("Tiny footer", .001f),
        )
        assertEquals(listOf("99% Invisible"), BrinkOnboardingScreenshots.candidates(lines))
        val manyTitles = List(40) { BrinkScreenshotLine("Distinct podcast $it", .02f) }
        assertEquals(24, BrinkOnboardingScreenshots.candidates(manyTitles).size)
    }

    @Test fun screenshotMatchesPreferExactTitlesAndRejectUnrelatedShows() {
        val acquired = show("https://acquired.example/rss").copy(title = "Acquired")
        val similar = show("https://similar.example/rss").copy(title = "Acqulred")
        val daily = show("https://daily.example/rss").copy(title = "The Daily Show")
        assertEquals(listOf(acquired), BrinkOnboardingScreenshots.matches("Acquired", listOf(similar, acquired, acquired)).map { it.show })
        assertEquals(listOf(acquired), BrinkOnboardingScreenshots.matches("Acqulred", listOf(daily, acquired)).map { it.show })
        assertTrue(BrinkOnboardingScreenshots.matches("Daily", listOf(daily)).isEmpty())
    }

    private fun show(url: String) = Show(url, "A podcast", "A publisher", "Podcast", "", 1, emptyList(), url)
}
