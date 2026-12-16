package club.cred.brink

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaConstants
import club.cred.brink.wear.protocol.BrinkWearBrowseRequest
import club.cred.brink.wear.protocol.BrinkWearProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAutoBrowseTest {
    private lateinit var context: Context
    private lateinit var repository: BrinkAutoBrowseRepository
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-retention", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        repository = BrinkAutoBrowseRepository(context)
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    private fun seed(count: Int = 300): List<Episode> {
        val rows = (0 until count).map { i -> Episode("episode-$i", "show", "Episode $i", "Show", "", "https://example.invalid/$i.mp3", 60, "", R.drawable.vergecast,
            publishedAt = i.toLong(), notesHtml = "<p>Rich notes not allowed in browse responses</p>".repeat(100)) }
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "Publisher", "", "", R.drawable.vergecast, rows)))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show")).commit()
        return rows
    }
    private fun ids(rows: List<MediaItem>) = rows.filter { it.mediaMetadata.isPlayable == true }
        .map { requireNotNull(BrinkAutoBrowseRepository.parse(it.mediaId)).id }
    private fun collect(parent: String): List<String> {
        val result = mutableListOf<String>(); var next: String? = parent
        repeat(20) {
            val rows = repository.children(next ?: return result)
            assertTrue(rows.size <= 50)
            assertTrue(rows.all { it.localConfiguration == null })
            result.addAll(ids(rows))
            next = rows.lastOrNull { it.mediaMetadata.isBrowsable == true }?.mediaId
        }
        error("Continuation did not terminate")
    }
    @Test fun rootHasFourBrowsableTabsAndAllThreeHundredEpisodesRemainReachable() {
        val source = seed()
        val root = repository.children(BrinkAutoBrowseRepository.ROOT)
        assertEquals(4, root.size)
        assertTrue(root.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        val all = collect(BrinkAutoBrowseRepository.node("show", "show"))
        assertEquals(source.map { it.id }, all)
        assertEquals(all.size, all.distinct().size)
    }
    @Test fun rootTabsPublishWhiteResourceIconsAndPodcastsPreferGrid() {
        seed(1)
        val root = repository.children(BrinkAutoBrowseRepository.ROOT)
        root.forEach { tab ->
            val uri = requireNotNull(tab.mediaMetadata.artworkUri)
            assertEquals("android.resource", uri.scheme)
            assertTrue(uri.toString().contains("/drawable/brink_car_tab_"))
        }
        val podcasts = root.first { BrinkAutoBrowseRepository.parse(it.mediaId)?.kind == "podcasts" }
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            podcasts.mediaMetadata.extras?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
    }
    @Test fun badgesOnlyMarkQueuedDownloadsAndLeaveFoldersAlone() {
        seed(3)
        BrinkStorage.preferences(context, "brink-downloads").edit()
            .putString("pending", JSONObject().put("episode-1", JSONObject().put("automatic", false)).toString()).commit()
        val rows = repository.badged(repository.children(BrinkAutoBrowseRepository.node("show", "show")))
        val status = rows.filter { it.mediaMetadata.isPlayable == true }.associate {
            requireNotNull(BrinkAutoBrowseRepository.parse(it.mediaId)).id to
                it.mediaMetadata.extras?.getLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, -1L)
        }
        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADING, status["episode-1"])
        assertEquals(-1L, status["episode-0"])
        val root = repository.children(BrinkAutoBrowseRepository.ROOT)
        assertSame(root, repository.badged(root))
    }
    @Test fun projectedAutoExplainsAnEmptyLibraryWithoutAParkedActivity() {
        assertNull(BrinkCarSetup.error(context))
        val error = requireNotNull(BrinkCarSetup.error(context, projected = true))
        assertEquals(androidx.media3.session.SessionError.ERROR_SESSION_SETUP_REQUIRED, error.code)
        assertNull(error.extras.getParcelable<android.app.PendingIntent>(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT))
        seed(1)
        assertNull(BrinkCarSetup.error(context, projected = true))
    }
    @Test fun filtersHidePlayedAndArchivedButExplicitQueueRetainsCurrentEpisode() {
        seed(10)
        BrinkProgress(context).markCompleted("episode-0", true)
        BrinkArchiveStore(context).archive(listOf("episode-1"))
        assertEquals((2 until 10).map { "episode-$it" }, collect(BrinkAutoBrowseRepository.node("show", "show")))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("episode-0", listOf("episode-1", "episode-2")))
        assertEquals(listOf("episode-0", "episode-1", "episode-2"), collect(BrinkAutoBrowseRepository.node("upnext")))
        assertEquals(listOf("episode-0"), collect(repository.root(true).mediaId))
    }
    @Test fun manualFoldersAndSmartWindowsKeepTheirSemanticsAndSortWithinWindow() {
        seed(140)
        BrinkCollectionsStore(context).save(BrinkCollections(listOf(BrinkFolder("folder", "Folder", listOf("show"))),
            listOf(BrinkSmartPlaylist("smart", "Smart", BrinkSmartRules(sort = BrinkSmartSort.Newest)))))
        val manual = JSONArray().put(JSONObject().put("id", "manual").put("name", "Manual")
            .put("episodes", JSONArray(listOf("episode-3", "episode-2", "episode-1"))))
        BrinkStorage.preferences(context, "brink-native").edit().putString("playlists", manual.toString()).commit()
        assertEquals(listOf("episode-3", "episode-2", "episode-1"), collect(BrinkAutoBrowseRepository.node("manual", "manual")))
        val folder = repository.children(BrinkAutoBrowseRepository.node("folder", "folder"))
        assertEquals("show", BrinkAutoBrowseRepository.parse(folder.single().mediaId)!!.id)
        val smart = collect(BrinkAutoBrowseRepository.node("smart", "smart"))
        assertEquals((127 downTo 1).map { "episode-$it" } + "episode-0" + (139 downTo 128).map { "episode-$it" }, smart)
    }
    @Test fun boundedLocalSearchOffersMoreWindowsRatherThanMissingLaterMatches() {
        seed(600)
        assertEquals(listOf("episode-299"), ids(repository.search("Episode 299")))
        assertEquals(listOf("episode-599"), collect(BrinkAutoBrowseRepository.node("search", "Episode 599")))
        assertTrue(repository.search(" ").isEmpty())
        assertTrue(repository.search("x".repeat(201)).isEmpty())
    }
    @Test fun watchSearchUsesTheSameCatalogAndBrowseContinuation() {
        seed(600)
        val node = requireNotNull(BrinkWearProtocol.searchNode(" Episode 599 "))
        val more = BrinkWearBrowseReader.page(context, BrinkWearBrowseRequest(1, node)).entries.single()
        val result = BrinkWearBrowseReader.page(context, BrinkWearBrowseRequest(2, more.folderId)).entries.single()
        assertEquals("episode-599", result.episode?.id)
    }
    @Test fun continueListeningKeepsUnfinishedEpisodesWithTheirPlaybackMetadata() {
        seed(6)
        val progress = BrinkProgress(context)
        (0..4).forEach { progress.record("episode-$it", 15_000, 15_000) }
        progress.markCompleted("episode-2", true)
        BrinkArchiveStore(context).archive(listOf("episode-3"))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("episode-4", emptyList()))
        val library = repository.children(BrinkAutoBrowseRepository.node("library"))
        val resume = library.single { BrinkAutoBrowseRepository.parse(it.mediaId)?.kind == "continue" }
        val rows = repository.children(resume.mediaId)
        assertEquals(setOf("episode-0", "episode-1"), ids(rows).toSet())
        val metadata = rows.first().mediaMetadata
        assertEquals(60_000L, metadata.durationMs ?: 0L)
        assertEquals(0.25, metadata.extras!!.getDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE), 0.0)
    }
    @Test fun resumePagesSurviveClearedHistoryAndSkipMissingPreviews() {
        seed(55)
        val progress = BrinkProgress(context)
        repeat(55) { progress.record("episode-$it", 15_000, 15_000) }
        progress.record("missing", 15_000, 15_000)
        progress.clearHistory()
        val parent = BrinkAutoBrowseRepository.node("continue")
        val expected = progress.snapshot().resumes.values.filter { it.episodeId != "missing" }
            .sortedWith(compareByDescending<ListeningEntry> { it.lastPlayedAt }.thenBy { it.episodeId })
        assertEquals(55, expected.size)
        assertEquals(expected.map { it.episodeId }, collect(parent))
        val metadata = repository.children(parent).first().mediaMetadata
        assertEquals("Show", metadata.artist.toString())
        assertTrue(metadata.subtitle.toString().endsWith(" · Show"))
    }

    @Test fun newEpisodesPicksOneRecentUnplayedReleasePerFollowedShow() {
        val base = seed(1).single()
        val now = System.currentTimeMillis()
        fun show(id: String, vararg ages: Long) = Show(id, id, "", "", "", R.drawable.vergecast,
            ages.mapIndexed { index, age -> base.copy(id = "$id-$index", showId = id, showTitle = id,
                audio = "https://example.com/$id-$index.mp3", publishedAt = now - age) })
        val shows = listOf(show("a", 1000, 4000, 5000), show("b", 2000, 6000), show("c", 15L * 86_400_000),
            show("d", -86_400_000), show("e", 1000), show("f", 1000))
        BrinkCatalogStore.save(context, shows)
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", shows.map { it.id }.toSet()).commit()
        BrinkProgress(context).markCompleted("a-0", true)
        BrinkArchiveStore(context).archive(listOf("e-0"))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("f-0", emptyList()))
        val releases = repository.children(BrinkAutoBrowseRepository.node("library")).single {
            BrinkAutoBrowseRepository.parse(it.mediaId)?.kind == "releases"
        }
        assertEquals(listOf("b-0", "a-1"), collect(releases.mediaId))
        assertEquals(2, BrinkWearBrowseReader.page(context, BrinkWearBrowseRequest(1, releases.mediaId)).entries.size)
    }

    @Test fun upNextGroupsTheCurrentEpisodeAndOnlyOffersRemovalForPendingItems() {
        seed(3)
        BrinkPlaybackStore(context).save(PlaybackSnapshot("episode-0", listOf("episode-1")))
        val rows = repository.children(BrinkAutoBrowseRepository.node("upnext")).map { it.mediaMetadata }
        val key = MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE
        assertNotEquals(rows.first().extras!!.getString(key), rows.last().extras!!.getString(key))
        assertTrue(rows.first().supportedCommands.isEmpty())
        assertEquals(BrinkCarBrowseAction.Remove.commandId, rows.last().supportedCommands.first())
        assertFalse(BrinkCarBrowseAction.Remove.commandId in repository.children(
            BrinkAutoBrowseRepository.node("show", "show")).first().mediaMetadata.supportedCommands)
    }

    @Test fun voiceCanNameAnEpisodeInsteadOfAlwaysPlayingTheLatestShowRelease() {
        seed(8)
        assertEquals("episode-2", repository.voice("Episode 2 from Show").single().mediaId)
        assertEquals("episode-7", repository.voice("Show").single().mediaId)
    }

    @Test fun carBrowseActionsAcceptOnlyCanonicalEpisodeTokens() {
        fun request(id: String) = BrinkCarBrowseAction.episodeId(Bundle().apply { putString(MediaConstants.EXTRA_KEY_MEDIA_ID, id) })
        assertEquals("episode-1", request(BrinkAutoBrowseRepository.node("episode", "episode-1")))
        assertNull(request(BrinkAutoBrowseRepository.node("show", "episode-1")))
        assertNull(request(BrinkAutoBrowseRepository.node("episode", "episode-1", offset = 1)))
        assertNull(request("file:///audio.mp3"))
    }
    @Test fun carBrowseActionsPublishResourceIconUrisForLegacyHosts() {
        for (action in BrinkCarBrowseAction.entries) {
            val button = action.button(context)
            val uri = requireNotNull(button.iconUri)
            assertEquals("android.resource", uri.scheme)
            assertEquals(context.packageName, uri.authority)
            assertEquals("drawable", uri.pathSegments.first())
            assertEquals(button.iconResId, context.resources.getIdentifier(uri.lastPathSegment, "drawable", uri.authority))
            assertNotEquals(0, button.iconResId)
        }
    }
    @Test fun transportResolutionAcceptsOnlyKnownIdsAndRebuildsCanonicalMediaSource() {
        val episode = seed(1).single()
        val browse = repository.children(BrinkAutoBrowseRepository.node("show", "show")).single()
        val malicious = browse.buildUpon().setUri("file:///private/secret").build()
        val resolved = repository.resolve(listOf(malicious.mediaId)).single()
        assertEquals(episode.id, resolved.mediaId)
        assertEquals(episode.audio, resolved.localConfiguration!!.uri.toString())
        assertTrue(resolved.mediaMetadata.artworkUri!!.scheme in setOf("content", "android.resource"))
        assertThrows(IllegalArgumentException::class.java) { repository.resolve(listOf("https://attacker.invalid/audio")) }
        assertThrows(IllegalArgumentException::class.java) { repository.resolve(List(101) { "episode-0" }) }
        assertThrows(IllegalArgumentException::class.java) { repository.resolve(listOf(episode.id, browse.mediaId)) }
    }
    @Test fun getItemPreservesRequestedCanonicalIdAndVoiceTargetsFollowedShowBeyondGlobalWindow() {
        val unrelated = seed()
        val target = Episode("target-episode", "target", "Latest interview", "Target Podcast", "", "https://example.invalid/target.mp3", 60, "", R.drawable.vergecast)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, unrelated),
            Show("target", "Target Podcast", "", "", "", R.drawable.vergecast, listOf(target))))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("target")).commit()
        assertEquals(target.id, repository.item(target.id)!!.mediaId)
        val voice = repository.voice("Target Podcast").single()
        assertEquals(target.id, voice.mediaId)
        assertEquals(target.audio, voice.localConfiguration!!.uri.toString())
        BrinkProgress(context).markCompleted(target.id, true)
        assertThrows(IllegalArgumentException::class.java) { repository.voice("Target Podcast") }
    }
    @Test fun veryLongUnicodeIdsFitTokensAndByteBudgetWithoutLosingContinuationItems() {
        val rows = (0 until 5).map { index -> Episode("漢".repeat(3000) + index, "show", "Episode", "Show", "", "https://example.invalid/$index.mp3", 60, "", R.drawable.vergecast) }
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, rows)))
        assertEquals(rows.map { it.id }, collect(BrinkAutoBrowseRepository.node("show", "show")))
        val first = repository.children(BrinkAutoBrowseRepository.node("show", "show"))
        assertTrue(first.size < 5)
        assertEquals(rows.first().id, repository.resolve(listOf(first.first().mediaId)).single().mediaId)
    }
    @Test fun encodedIdsRoundTripDelimitersAndRejectOverflowAndMalformedTokens() {
        val id = "show:#/ episode?\uD83D\uDE00"
        assertEquals(id, BrinkAutoBrowseRepository.parse(BrinkAutoBrowseRepository.node("show", id, 128))!!.id)
        assertNull(BrinkAutoBrowseRepository.parse("brink:auto:v1:show:%%%:0:0"))
        assertNull(BrinkAutoBrowseRepository.parse("brink:auto:v1:show::2147483648:0"))
        assertNull(BrinkAutoBrowseRepository.parse("brink:auto:v1:show::-1:0"))
    }
    @Test fun historyResolutionSkipsMissingIdsAndReusesCapturedProgressWithoutChangingOrder() {
        seed(3)
        val progress = BrinkProgress(context).snapshot().copy(completed = setOf("episode-2"))
        val rows = repository.resolveAvailable(listOf("episode-2", "missing", "episode-0"), progress)
        assertEquals(listOf("episode-2", "episode-0"), rows.map { it.mediaId })
        assertEquals(2, rows.first().mediaMetadata.extras!!.getInt(androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_STATUS))
        assertEquals(0, rows.last().mediaMetadata.extras!!.getInt(androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_STATUS))
    }

}
