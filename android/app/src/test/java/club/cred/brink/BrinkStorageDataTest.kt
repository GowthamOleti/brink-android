package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStorageDataTest {
    private val ok = DownloadManager.STATUS_SUCCESSFUL
    private fun episode(id: String, title: String = id, audio: String = "https://example.com/$id.mp3", date: Long = 1, duration: Long = 60) =
        Episode(id, "show", title, "Show", "", audio, duration, "", 0, publishedAt = date)

    @Test fun cleanupCategoriesSplitByListeningStatusAndCanKeepLiked() {
        val p = BrinkDownloadManagementPolicy
        assertTrue(p.matches(BrinkDownloadManagementAction.DeleteUnplayed, ok, false, completed = false, inProgress = false))
        assertFalse(p.matches(BrinkDownloadManagementAction.DeleteUnplayed, ok, false, completed = false, inProgress = true))
        assertTrue(p.matches(BrinkDownloadManagementAction.DeleteInProgress, ok, false, completed = false, inProgress = true))
        assertFalse(p.matches(BrinkDownloadManagementAction.DeleteInProgress, ok, false, completed = true, inProgress = true))
        assertTrue(p.matches(BrinkDownloadManagementAction.DeletePlayed, ok, false, completed = true))
        assertFalse(p.matches(BrinkDownloadManagementAction.DeletePlayed, ok, false, completed = true, liked = true, keepLiked = true))
        assertTrue(p.matches(BrinkDownloadManagementAction.DeletePlayed, ok, false, completed = true, liked = true, keepLiked = false))
        // Keep-liked never blocks non-deletion actions.
        assertTrue(p.matches(BrinkDownloadManagementAction.RetryFailed, DownloadManager.STATUS_FAILED, false, false, liked = true, keepLiked = true))
        assertFalse(p.matches(BrinkDownloadManagementAction.DeleteUnplayed, DownloadManager.STATUS_RUNNING, false, false))
    }

    @Test fun batchFourSettingsRoundTripInEveryCodec() {
        val library = BrinkLibrarySettings(backgroundRefresh = false, filesSort = BrinkFilesSort.TitleDescending, deleteFileAfterPlaying = true)
        assertEquals(library, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(library)))
        assertTrue(BrinkLibrarySettingsCodec.decode(JSONObject()).backgroundRefresh)
        assertTrue(runCatching { BrinkLibrarySettingsCodec.decode(JSONObject().put("filesSort", "Random")) }.isFailure)
        val playback = BrinkPlaybackSettings(warnBeforeStreaming = true, videoAsAudio = true)
        assertEquals(playback, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(playback)))
        val automation = BrinkDownloadAutomationSettings(playlistIds = setOf("manual:a"), playlistLimits = mapOf("manual:a" to 10))
        assertEquals(automation, BrinkDownloadAutomationCodec.decode(BrinkDownloadAutomationCodec.encode(automation)))
        assertFalse(BrinkDownloadAutomationCodec.encode(BrinkDownloadAutomationSettings()).has("playlistLimits"))
        assertTrue(runCatching { BrinkDownloadAutomationCodec.decode(JSONObject().put("playlistLimits", JSONObject().put("manual:a", 7))) }.isFailure)
        assertTrue(runCatching { BrinkDownloadAutomationCodec.decode(JSONObject().put("playlistLimits", JSONObject().put("manual:a", "10"))) }.isFailure)
    }

    @Test fun mediaTypeRuleUsesTheMediaUrlAndRoundTrips() {
        assertTrue(BrinkMediaTypePolicy.isVideo(episode("v", audio = "https://example.com/show/ep.MP4?token=1")))
        assertFalse(BrinkMediaTypePolicy.isVideo(episode("a", audio = "https://example.com/ep.m4a")))
        assertFalse(BrinkMediaTypePolicy.isVideo(episode("n", audio = "https://example.com/stream")))
        val rows = listOf(episode("audio"), episode("video", audio = "https://example.com/v.mp4"))
        val context = BrinkSmartPlaylistContext(setOf("show"), emptyList(), emptySet(), emptySet(), emptySet(), emptySet(), 0)
        fun evaluate(type: BrinkSmartMediaType) = BrinkSmartPlaylistEngine.evaluate(rows.asSequence(), BrinkSmartRules(mediaType = type), context).ids
        assertEquals(listOf("video"), evaluate(BrinkSmartMediaType.Video))
        assertEquals(listOf("audio"), evaluate(BrinkSmartMediaType.Audio))
        assertEquals(2, evaluate(BrinkSmartMediaType.Any).size)
        val playlist = BrinkSmartPlaylist("s", "Video", BrinkSmartRules(mediaType = BrinkSmartMediaType.Video, sort = BrinkSmartSort.TitleAscending))
        assertEquals(playlist, BrinkSmartPlaylistCodec.decode(BrinkSmartPlaylistCodec.encode(playlist)))
        assertFalse(BrinkSmartPlaylistCodec.encode(BrinkSmartPlaylist("s", "All")).getJSONObject("rules").has("mediaType"))
    }

    @Test fun titleSortsAndFilesSortMapping() {
        val rows = listOf(episode("1", "beta"), episode("2", "Alpha"), episode("3", "gamma"))
        val context = BrinkSmartPlaylistContext(setOf("show"), emptyList(), emptySet(), emptySet(), emptySet(), emptySet(), 0)
        assertEquals(listOf("2", "1", "3"), BrinkSmartPlaylistEngine.evaluate(rows.asSequence(), BrinkSmartRules(sort = BrinkSmartSort.TitleAscending), context).ids)
        assertEquals(listOf("3", "1", "2"), BrinkSmartPlaylistEngine.evaluate(rows.asSequence(), BrinkSmartRules(sort = BrinkSmartSort.TitleDescending), context).ids)
        BrinkFilesSort.entries.forEach { assertNotNull(brinkFilesSmartSort(it)) }
        assertEquals(BrinkSmartSort.Longest, brinkFilesSmartSort(BrinkFilesSort.Longest))
    }

    @Test fun streamingWarningAndImportLinks() {
        assertTrue(BrinkStreamingPolicy.warn("https://example.com/a.mp3", metered = true))
        assertFalse(BrinkStreamingPolicy.warn("https://example.com/a.mp3", metered = false))
        assertFalse(BrinkStreamingPolicy.warn("file:///data/user/0/club.cred.brink/files/audio/a.audio", metered = true))
        assertTrue(BrinkImportGuide.validLink("https://example.com/subscriptions.opml"))
        assertFalse(BrinkImportGuide.validLink("content://com.android.providers/opml"))
    }

    @Test fun importGuideLinksOnlyAndroidApps() {
        val linked = BrinkImportGuide.apps.filter { it.packageName != null }
        assertEquals(listOf("Pocket Casts", "Spotify", "Podcast Addict", "AntennaPod", "Castbox",
            "YouTube Music / Google Podcasts"), linked.map { it.name })
        assertEquals("com.google.android.apps.youtube.music", linked.last().packageName)
    }
}
