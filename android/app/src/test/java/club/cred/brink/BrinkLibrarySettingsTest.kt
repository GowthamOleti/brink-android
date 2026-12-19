package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale

class BrinkLibrarySettingsTest {
    @Test fun smallLibraryPresentationUsesFollowCountAndExcludesImportedAudio() {
        val shows = listOf("one", "two", "three", "four")
        for (count in 0..shows.size) {
            val followed = shows.take(count).toSet()
            assertEquals(count in 1..3, BrinkLibraryPolicy.hasFewFollowedShows(followed))
            assertEquals(count in 1..3, BrinkLibraryPolicy.hasFewFollowedShows(followed + "local-files"))
        }
    }

    @Test fun hidingPlayedShowsKeepsNewFeedsAndFindsUnplayedEpisodesBeyondThePreviewWindow() {
        assertFalse(BrinkLibraryPolicy.hasOnlyPlayedEpisodes(emptySequence(), emptySet(), emptySet()))
        assertTrue(BrinkLibraryPolicy.hasOnlyPlayedEpisodes(sequenceOf("played", "archived"), setOf("played"), setOf("archived")))
        val completed = (0 until 130).map { "e$it" }.toSet()
        assertFalse(BrinkLibraryPolicy.hasOnlyPlayedEpisodes((0..130).asSequence().map { "e$it" }, completed, emptySet()))
        var inspected = 0
        assertFalse(BrinkLibraryPolicy.hasOnlyPlayedEpisodes(generateSequence(0) { it + 1 }.map { "e$it" }, emptySet(), emptySet()) { inspected++ })
        assertEquals(1, inspected)
    }
    private fun episode(id: String, show: String, date: Long) = Episode(id, show, id, show, "", "https://example.com/$id.mp3", 60, "", 0, publishedAt = date)
    private fun show(id: String, title: String, category: String = "", vararg episodes: Episode) = Show(id, title, "", category, "", 0, episodes.toList(), "https://example.com/$id")

    @Test fun settingsRoundTripStrictlyAndDropUnknownShows() {
        val value = BrinkLibrarySettings(BrinkLibraryLayout.List, BrinkLibrarySort.Custom, BrinkLibraryBadge.Count, listOf("b", "a"),
            mapOf("folder" to BrinkLibrarySort.Name), mapOf("a" to 5L), true, setOf(BrinkArtworkSurface.Player), BrinkThemeMode.Dark, true, "us")
        assertEquals(value, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(value)))
        val filtered = BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(value)) { it == "a" }
        assertEquals(listOf("a"), filtered.customOrder)
        assertEquals(BrinkLibrarySettings(), BrinkLibrarySettingsCodec.decode(JSONObject()))
        val initialized = value.copy(playlistStartersInitialized = true)
        assertEquals(initialized, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(initialized)))
        fun rejects(key: String, raw: Any) = assertTrue(key, runCatching { BrinkLibrarySettingsCodec.decode(JSONObject().put(key, raw)) }.isFailure)
        rejects("layout", "Huge")
        rejects("presentation", "Unknown")
        rejects("bottomPlayerStyle", "Unknown")
        rejects("region", "USA")
        rejects("showArchived", "yes")
        rejects("playlistStartersInitialized", "yes")
        rejects("customOrder", "a,b")
        rejects("episodeArtwork", JSONArray().put("Everywhere"))
        rejects("followedAt", JSONObject().put("a", -1))
    }

    @Test fun playlistFolderColorsAreIndependentAndRoundTripThroughSettings() {
        val ordinary = BrinkLibrarySettings(folderColors = mapOf("manual:shared" to 0))
        val colored = ordinary.withPlaylistFolderColor("manual:shared", 2).withPlaylistFolderColor("smart:shared", 5)
        val restored = BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(colored))
        assertEquals(colored, restored)
        assertEquals(ordinary.folderColors, restored.folderColors)
        assertEquals(mapOf("smart:shared" to 5), restored.withPlaylistFolderColor("manual:shared", null).playlistFolderColors)
        assertEquals(ordinary, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(colored).apply {
            remove("playlistFolderColors")
        }))
    }

    @Test fun playlistFolderColorsRejectInvalidKeysAndPaletteIndices() {
        for ((key, index) in listOf("unknown:playlist" to 1, "manual:" to 2, "smart:playlist" to 8, "manual:playlist" to 1.5)) {
            val encoded = JSONObject().put("playlistFolderColors", JSONObject().put(key, index))
            assertThrows(IllegalArgumentException::class.java) { BrinkLibrarySettingsCodec.decode(encoded) }
        }
    }

    @Test fun bottomPlayerDefaultsToClassicAndPersistsStrip() {
        assertEquals(BrinkBottomPlayerStyle.Classic, BrinkLibrarySettings().bottomPlayerStyle)
        assertEquals(BrinkBottomPlayerStyle.Classic, BrinkLibrarySettingsCodec.decode(JSONObject()).bottomPlayerStyle)
        val strip = BrinkLibrarySettings(bottomPlayerStyle = BrinkBottomPlayerStyle.Strip)
        assertEquals(strip, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(strip)))
    }

    @Test fun openingViewPersistsAndExistingLayoutSurvivesWithoutTheNewField() {
        val settings = BrinkLibrarySettings(layout = BrinkLibraryLayout.List, presentation = BrinkLibraryPresentation.Shelf)
        val encoded = BrinkLibrarySettingsCodec.encode(settings)
        assertEquals(settings, BrinkLibrarySettingsCodec.decode(encoded))
        encoded.remove("presentation")
        assertEquals(settings.copy(presentation = BrinkLibraryPresentation.Folders), BrinkLibrarySettingsCodec.decode(encoded))
    }

    @Test fun storefrontFallsBackToTheDeviceThenIndia() {
        assertEquals("gb", BrinkLibrarySettings(region = "gb").storefront(Locale.US))
        assertEquals("us", BrinkLibrarySettings().storefront(Locale.US))
        assertEquals("in", BrinkLibrarySettings().storefront(Locale.ENGLISH))
    }

    @Test fun inboxSettingsRoundTripAndLegacyBackupsUseTheNewDefaults() {
        val inbox = BrinkInboxSettings(grouping = BrinkInboxGrouping.Show, compact = true, windowDays = 7,
            hiddenScopes = emptySet(), hiddenShows = setOf("show"), contentFilters = false, sort = BrinkInboxSort.Shortest)
        val encoded = BrinkLibrarySettingsCodec.encode(BrinkLibrarySettings(inbox = inbox))
        assertEquals(inbox, BrinkLibrarySettingsCodec.decode(encoded).inbox)
        encoded.remove("inbox")
        assertEquals(BrinkInboxSettings(), BrinkLibrarySettingsCodec.decode(encoded).inbox)
        assertThrows(IllegalArgumentException::class.java) {
            BrinkInboxSettingsCodec.decode(JSONObject().put("hiddenScopes", JSONArray().put("All")))
        }
    }

    @Test fun hidingFeaturedEpisodesIsIndependentOfInboxRowsAndContinueListening() {
        val hidden = BrinkInboxSettings(showFeaturedEpisodes = false, compact = false, showContinueListening = true)
        val encoded = BrinkInboxSettingsCodec.encode(hidden)
        assertEquals(hidden, BrinkInboxSettingsCodec.decode(encoded))
        encoded.remove("showFeaturedEpisodes")
        assertEquals(hidden.copy(showFeaturedEpisodes = true), BrinkInboxSettingsCodec.decode(encoded))
    }

    @Test fun inboxDailyLimitKeepsExplicitUnlimitedAndDefaultsOldBackupsToThree() {
        // iPhone 12-13 default is no limit; settings saved before then (they always carry a grouping) keep 3.
        assertEquals(BrinkInboxDailyLimit.Unlimited, BrinkInboxSettingsCodec.decode(JSONObject()).dailyReleaseLimit)
        assertEquals(BrinkInboxDailyLimit.Three, BrinkInboxSettingsCodec.decode(JSONObject().put("grouping", "Day")).dailyReleaseLimit)
        val noLimit = BrinkInboxSettings(dailyReleaseLimit = BrinkInboxDailyLimit.Unlimited)
        assertEquals(noLimit, BrinkInboxSettingsCodec.decode(BrinkInboxSettingsCodec.encode(noLimit)))
        for (invalid in listOf(-1, 4, 2.5, "3", JSONObject.NULL)) {
            assertThrows(IllegalArgumentException::class.java) {
                BrinkInboxSettingsCodec.decode(JSONObject().put("dailyReleaseLimit", invalid))
            }
        }
    }

    @Test fun showBookmarkSortIsIndependentPortableAndAdditiveForExistingBackups() {
        val settings = BrinkLibrarySettings(bookmarkSortLibrary = BrinkBookmarkSort.Oldest,
            bookmarkSortEpisode = BrinkBookmarkSort.Timestamp, bookmarkSortShow = BrinkBookmarkSort.Newest)
        assertEquals(settings, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(settings)))
        val old = BrinkLibrarySettingsCodec.encode(settings).apply { remove("bookmarkSortShow") }
        assertEquals(BrinkBookmarkSort.Newest, BrinkLibrarySettingsCodec.decode(old).bookmarkSortShow)
        for (invalid in listOf("Unknown", 4, JSONObject.NULL)) {
            assertTrue(runCatching { BrinkLibrarySettingsCodec.decode(JSONObject().put("bookmarkSortShow", invalid)) }.isFailure)
        }
    }

    @Test fun factsAndBadgesUseTheEpisodeWindow() {
        val s = show("s", "Show", "", episode("new", "s", 30), episode("old", "s", 10))
        val facts = BrinkLibraryPolicy.facts(s, completed = setOf("old"), archived = emptySet(), lastPlayedByEpisode = mapOf("old" to 99L))
        assertEquals(BrinkLibraryShowFacts(30, 99, 1, true), facts)
        assertEquals("1", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Count, facts))
        assertEquals("", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Latest, facts))
        assertNull(BrinkLibraryPolicy.badge(BrinkLibraryBadge.Off, facts))
        assertNull(BrinkLibraryPolicy.badge(BrinkLibraryBadge.Latest, facts.copy(newestUnplayed = false)))
        assertEquals("99+", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Count, facts.copy(unplayed = 150, recentUnplayed = 150)))
        // iPhone: the count covers the Inbox window; the latest dot reads NEW within a week of release.
        val windowed = BrinkLibraryPolicy.facts(sequenceOf("old" to 10L, "new" to 1_000L), emptySet(), emptySet(), emptyMap(), emptyMap(), recentSince = 500L)
        assertEquals("1", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Count, windowed))
        assertEquals(BrinkLibraryPolicy.NEW_BADGE, BrinkLibraryPolicy.badge(BrinkLibraryBadge.Latest, windowed, now = 2_000L))
        assertEquals("", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Latest, windowed, now = 1_000L + 8 * 86_400_000L))
        assertNull(BrinkLibraryPolicy.badge(BrinkLibraryBadge.Unfinished, facts))
        val resumes = listOf("new", "old").associateWith { ListeningEntry(it, 200, 200, 100) }
        val started = BrinkLibraryPolicy.facts(s, setOf("old"), emptySet(), emptyMap(), resumes)
        assertEquals("1", BrinkLibraryPolicy.badge(BrinkLibraryBadge.Unfinished, started))
    }

    @Test fun everySortIsDeterministic() {
        val a = show("a", "Alpha"); val b = show("b", "beta"); val c = show("c", "Gamma")
        val facts = mapOf("a" to BrinkLibraryShowFacts(1, 300, 0, false), "b" to BrinkLibraryShowFacts(3, 100, 0, false), "c" to BrinkLibraryShowFacts(2, 0, 0, false))
        fun sorted(sort: BrinkLibrarySort, settings: BrinkLibrarySettings = BrinkLibrarySettings()) =
            BrinkLibraryPolicy.sort(listOf(c, b, a), sort, settings) { facts.getValue(it.id) }.map { it.id }
        assertEquals(listOf("a", "b", "c"), sorted(BrinkLibrarySort.Name))
        assertEquals(listOf("b", "c", "a"), sorted(BrinkLibrarySort.LatestRelease))
        assertEquals(listOf("a", "b", "c"), sorted(BrinkLibrarySort.RecentlyPlayed))
        assertEquals(listOf("c", "a", "b"), sorted(BrinkLibrarySort.DateFollowed, BrinkLibrarySettings(followedAt = mapOf("c" to 9L))))
        assertEquals(listOf("c", "a", "b"), sorted(BrinkLibrarySort.Custom, BrinkLibrarySettings(customOrder = listOf("c", "a"))))
    }

    @Test fun customOrderKeepsKnownShowsAndAppendsNewFollows() {
        val settings = BrinkLibrarySettings(customOrder = listOf("gone", "b", "a"))
        assertEquals(listOf("b", "a", "c"), BrinkLibraryPolicy.customOrder(settings, listOf("a", "b", "c")))
    }

    @Test fun automaticFoldersUsePrimaryGenreAndRespectCustomAssignments() {
        val shows = listOf(
            show("a", "A", "News").copy(genres = listOf("Podcasts", "Society & Culture", "Documentary")),
            show("b", "B", "society & culture"),
            show("c", "C", "Comedy/Improv"),
            show("d", "D", "News"),
            show("e", "E", "Podcasts"),
            show("local-files", "Files", "Audio"),
        )
        val custom = listOf(BrinkFolder("f", "Favorites", listOf("d")))
        fun groups(followed: List<Show>, folders: List<BrinkFolder>) =
            BrinkLibraryPolicy.automaticFolders(followed, folders).map { it.name to it.shows.map(Show::id) }

        assertEquals(listOf("Comedy" to listOf("c")), groups(listOf(shows[2]), emptyList()))
        assertEquals(listOf("Comedy" to listOf("c"), "Society & Culture" to listOf("a", "b"), null to listOf("e")), groups(shows, custom))
        assertEquals(listOf("News" to listOf("d")), groups(listOf(shows[3]), emptyList()))
    }

    @Test fun showLinksAreHttpsBoundedAndSurviveTheCatalogCodec() {
        assertEquals("", BrinkShowLinksPolicy.web("http://example.com"))
        assertEquals("", BrinkShowLinksPolicy.web("javascript:alert(1)"))
        val rows = JSONArray().put(JSONObject().put("feedUrl", "http://example.com/a").put("title", "A"))
            .put(JSONObject().put("feedUrl", "ftp://bad")).put(JSONObject().put("feedUrl", "https://example.com/a"))
        assertEquals(listOf(BrinkPodrollItem("https://example.com/a", "A")), BrinkShowLinksPolicy.podroll(rows))
        val original = Show("s", "Show", "", "", "", 0, emptyList(), "https://example.com/feed", "", "https://example.com",
            listOf(BrinkPodrollItem("https://example.org/feed", "Friend")))
        assertEquals(original.copy(artwork = BrinkArtworkFallback.forShow("s")), BrinkCatalogCodec.show(BrinkCatalogCodec.header(original), emptyList()))
        assertFalse(BrinkCatalogCodec.header(original.copy(link = "", podroll = emptyList())).has("podroll"))
    }

    @Test fun untitledRecommendationsAreNamedFromTheLibraryOrTellTheirHostsApart() {
        // Buzzcast's podroll: six feed-URL-only entries, five on feeds.buzzsprout.com.
        val picks = listOf(BrinkPodrollItem("https://feeds.buzzsprout.com/2208836.rss"), BrinkPodrollItem("https://feeds.buzzsprout.com/2366845.rss"),
            BrinkPodrollItem("https://mp3s.nashownotes.com/pc20rss.xml"), BrinkPodrollItem("https://feeds.buzzsprout.com/1.rss", "Named by feed"),
            BrinkPodrollItem("https://www.example.org/solo.xml"))
        val known = listOf(Show("pc20", "Podcasting 2.0", "", "", "", 0, emptyList(), "https://mp3s.nashownotes.com/pc20rss.xml/"))
        assertEquals(mapOf(
            "https://feeds.buzzsprout.com/2208836.rss" to "buzzsprout.com 1",
            "https://feeds.buzzsprout.com/2366845.rss" to "buzzsprout.com 2",
            "https://mp3s.nashownotes.com/pc20rss.xml" to "Podcasting 2.0",
            "https://feeds.buzzsprout.com/1.rss" to "Named by feed",
            "https://www.example.org/solo.xml" to "example.org",
        ), BrinkShowLinksPolicy.labels(picks, known))
    }

    @Test fun recommendationsWithoutAHostUseTheTranslatedNumberedName() {
        val picks = listOf(BrinkPodrollItem("https:///first.xml"), BrinkPodrollItem("https:///second.xml"))
        assertEquals(mapOf("https:///first.xml" to "Podcast-1", "https:///second.xml" to "Podcast-2"),
            BrinkShowLinksPolicy.labels(picks, emptyList()) { "Podcast-$it" })
    }

    @Test fun feedParserReadsWebsiteAndPodroll() {
        val xml = """<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>Show</title><link>https://example.com/site</link>
            <podcast:funding url="https://example.com/support">Support</podcast:funding>
            <podcast:podroll><podcast:remoteItem feedGuid="g1" feedUrl="https://friend.example/feed" title="Friend"/><podcast:remoteItem feedGuid="g2"/></podcast:podroll>
            <podcast:publisher><podcast:remoteItem feedGuid="p" feedUrl="https://publisher.example/feed"/></podcast:publisher>
            <item><title>One</title><guid>1</guid><enclosure url="https://example.com/1.mp3" type="audio/mpeg"/></item></channel></rss>"""
        val parsed = BrinkFeedParser.parse(xml, Show("s", "Show", "", "", "", 0, emptyList(), "https://example.com/feed"))
        assertEquals("https://example.com/site", parsed.link)
        assertEquals(listOf(BrinkPodrollItem("https://friend.example/feed", "Friend")), parsed.podroll)
    }

    @Test fun backupValidatesLibrarySettingsAndShowLinks() {
        fun fixture(): JSONObject {
            val episode = JSONObject().put("id", "ep").put("showId", "show").put("title", "Episode").put("audio", "https://example.com/audio.mp3")
            val show = JSONObject().put("id", "show").put("title", "Show").put("episodes", JSONArray().put(episode))
            return JSONObject().put("format", "brink-android").put("version", 1).put("catalog", JSONArray().put(show))
                .put("liked", JSONArray()).put("followed", JSONArray().put("show")).put("queue", JSONArray())
                .put("bookmarks", JSONArray()).put("playlists", JSONArray())
                .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
        }
        fun validate(json: JSONObject) = BrinkBackup.validateDocument(json, File(System.getProperty("java.io.tmpdir"), "brink-backup-test-audio"))
        validate(fixture().put("librarySettings", BrinkLibrarySettingsCodec.encode(BrinkLibrarySettings(region = "us"))))
        assertTrue(runCatching { validate(fixture().put("librarySettings", JSONObject().put("theme", "Neon"))) }.isFailure)
        val linked = fixture().apply { getJSONArray("catalog").getJSONObject(0).put("link", "https://example.com")
            .put("podroll", JSONArray().put(JSONObject().put("feedUrl", "https://example.org/feed").put("title", "Friend"))) }
        validate(linked)
        assertTrue(runCatching { validate(fixture().apply { getJSONArray("catalog").getJSONObject(0).put("link", "javascript:alert(1)") }) }.isFailure)
        assertTrue(runCatching { validate(fixture().apply { getJSONArray("catalog").getJSONObject(0).put("podroll", JSONArray().put(JSONObject().put("feedUrl", "ftp://x"))) }) }.isFailure)
    }
}
