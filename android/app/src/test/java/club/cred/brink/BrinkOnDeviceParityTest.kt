package club.cred.brink

import android.app.Application
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringWriter
import java.time.ZoneId
import java.time.ZonedDateTime
import club.cred.brink.wear.protocol.BrinkWearPlayEpisode
import club.cred.brink.wear.protocol.BrinkWearBrowseRequest
import club.cred.brink.wear.protocol.BrinkWearProtocol

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkOnDeviceParityTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        BrinkCatalogStore.clearMemory()
    }
    @After fun teardown() { BrinkStorage.closeForTests(); BrinkCatalogStore.clearMemory() }
    private fun episode(id: String, audio: String = "https://example.com/$id.mp4", mime: String = "") = Episode(
        id, "s", id, "Show", "", audio, 60, "", 0, mimeType = mime)

    @Test fun declaredMimeOverridesUrlSuffixAndSurvivesBothCatalogShapes() {
        val audio = episode("a", mime = "audio/mp4")
        val video = episode("b", "https://example.com/media?id=1", "video/mp4")
        assertFalse(BrinkMediaTypePolicy.isVideo(audio)); assertTrue(BrinkMediaTypePolicy.isVideo(video))
        assertTrue(BrinkMediaTypePolicy.isVideo(episode("legacy")))
        assertEquals("video/mp4", BrinkMediaTypePolicy.normalize(" Video/MP4; codecs=avc1 "))
        assertEquals("", BrinkMediaTypePolicy.normalize("text/html"))
        val raw = BrinkCatalogCodec.episode(video)
        assertEquals("video/mp4", BrinkCatalogCodec.episode(raw).mimeType)
        val preview = BrinkCatalogCodec.episode(BrinkCatalogCodec.preview(raw), detailsLoaded = false)
        assertEquals("video/mp4", preview.mimeType); assertFalse(preview.detailsLoaded)
    }

    @Test fun rssAtomAndMediaContentCarryTheirChosenEnclosureTypes() {
        val original = Show("s", "Show", "", "", "", 0, emptyList(), "https://example.com/feed")
        fun parse(xml: String) = BrinkFeedParser.parse(xml, original).episodes.single()
        val rss = parse("""<rss><channel><title>Show</title><item><guid>1</guid><enclosure url="https://example.com/1" type="video/mp4"/></item></channel></rss>""")
        assertEquals("video/mp4", rss.mimeType)
        val atom = parse("""<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>2</id><link rel="enclosure" href="https://example.com/2.mp4" type="audio/mp4"/></entry></feed>""")
        assertEquals("audio/mp4", atom.mimeType); assertFalse(BrinkMediaTypePolicy.isVideo(atom))
        val content = parse("""<rss xmlns:media="http://search.yahoo.com/mrss/"><channel><item><guid>3</guid><media:content url="https://example.com/3" type="video/webm"/></item></channel></rss>""")
        assertEquals("video/webm", content.mimeType)
    }

    @Test fun networkReferencesAreBoundedPortableAndDoNotBecomeEpisodes() {
        val original = Show("s", "Show", "", "", "", 0, emptyList(), "https://example.com/feed")
        val parsed = BrinkFeedParser.parse("""<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>Show</title>
            <podcast:publisher><podcast:remoteItem feedGuid="g" feedUrl="https://example.com/network" title="Network"/><podcast:remoteItem feedGuid="unresolvable"/></podcast:publisher>
            <item><guid>one</guid><enclosure url="https://example.com/one.mp3" type="audio/mpeg"/></item></channel></rss>""", original)
        assertEquals(listOf(BrinkPodrollItem("https://example.com/network", "Network")), parsed.publisherFeeds)
        assertEquals(1, parsed.episodes.size)
        val header = BrinkCatalogCodec.header(parsed)
        assertEquals(parsed.publisherFeeds, BrinkCatalogCodec.show(header, emptyList()).publisherFeeds)
    }

    @Test fun independentBookmarkAndLocalPreferencesRoundTripWithStrictAdditiveDefaults() {
        val value = BrinkLibrarySettings(bookmarkSortEpisode = BrinkBookmarkSort.Oldest, bookmarkSortPlayer = BrinkBookmarkSort.Newest,
            bookmarkSortShow = BrinkBookmarkSort.Timestamp, notifyRefresh = true, reminder = BrinkReminderSettings(true, 23, 45),
            hidePlayedPodcasts = true, addImportedFilesToQueue = true, collectDetailedStats = false, carShowPlayed = true)
        assertEquals(value, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(value)))
        assertEquals(BrinkLibrarySettings(), BrinkLibrarySettingsCodec.decode(JSONObject()))
        assertEquals(BrinkBookmarkSort.Oldest, BrinkLibrarySettingsCodec.decode(JSONObject().put("bookmarkSortEpisode", "Oldest")).bookmarkSortPlayer)
        for (json in listOf(JSONObject().put("notifyRefresh", "true"), JSONObject().put("bookmarkSortPlayer", "Unknown"),
            JSONObject().put("reminder", JSONObject().put("hour", 24)), JSONObject().put("reminder", JSONObject().put("minute", 1.5)))) {
            assertTrue(runCatching { BrinkLibrarySettingsCodec.decode(json) }.isFailure)
        }
    }

    @Test fun remindersUseLocalCalendarTimeAcrossDaylightSavingAndNeverRepeatAtTheExactMinute() {
        val zone = ZoneId.of("America/New_York")
        val now = ZonedDateTime.of(2026, 3, 8, 1, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(3_600_000L, BrinkReminders.nextDelay(now, BrinkReminderSettings(true, 2, 30), zone))
        val india = ZoneId.of("Asia/Kolkata")
        val eight = ZonedDateTime.of(2026, 11, 10, 8, 0, 0, 0, india).toInstant().toEpochMilli()
        assertEquals(86_400_000L, BrinkReminders.nextDelay(eight, BrinkReminderSettings(true, 8, 0), india))
    }

    @Test fun cleanupIsOptInPagedAndPreservesProtectedFilesAndRichUnrelatedEpisodes() {
        val root = File(context.filesDir, "audio").apply { mkdirs() }
        val local = (0 until 70).map { index ->
            val file = File(root, "cleanup-$index.audio").apply { writeText("Audio $index") }
            episode("file-$index", Uri.fromFile(file).toString()).copy(showId = "local-files")
        }
        val original = episode("podcast").copy(notesHtml = "<p>Rich notes stay intact</p>")
        BrinkCatalogStore.save(context, listOf(Show("local-files", "Files", "", "", "", 0, local), Show("s", "Show", "", "", "", 0, listOf(original))))
        val completed = local.map { it.id }.toSet()
        assertFalse(BrinkLocalFileCleanup.runOnce(context, completed, emptySet()))
        assertTrue(File(root, "cleanup-0.audio").exists())
        BrinkLibrarySettingsStore(context).save(BrinkLibrarySettings(deleteFileAfterPlaying = true))
        assertTrue(BrinkLocalFileCleanup.runOnce(context, completed, setOf("file-0")))
        assertEquals(39, BrinkCatalogStore.showPreviewPage(context, "local-files", 0, 128).total)
        assertTrue(File(root, "cleanup-0.audio").exists()); assertFalse(File(root, "cleanup-1.audio").exists())
        while (BrinkLocalFileCleanup.runOnce(context, completed, setOf("file-0"))) { }
        assertEquals(listOf("file-0"), BrinkCatalogStore.showPreviewPage(context, "local-files", 0, 128).episodes.map { it.id })
        assertEquals(original.notesHtml, BrinkCatalogStore.episode(context, "podcast")?.notesHtml)
    }

    @Test fun cleanupRejectsOutsideFilesAndSymlinksAndWatchCommandsCannotRetarget() {
        val root = File(context.filesDir, "audio").apply { mkdirs() }
        val outside = File(context.cacheDir, "kept-audio").apply { writeText("Kept") }
        assertNull(BrinkLocalFileCleanup.ownedFile(root, Uri.fromFile(outside).toString()))
        assertNull(BrinkLocalFileCleanup.ownedFile(root, "https://example.com/audio"))
        val link = File(root, "linked-audio"); link.delete()
        java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertNull(BrinkLocalFileCleanup.ownedFile(root, Uri.fromFile(link).toString()))
        assertTrue(outside.exists())
        val detached = BrinkWearPlayEpisode("next", "")
        assertTrue(BrinkWearEpisodeActionReceiver.valid(detached, null, listOf("next")))
        assertFalse(BrinkWearEpisodeActionReceiver.valid(detached, "current", listOf("next")))
        val request = BrinkWearPlayEpisode("next", "current")
        assertTrue(BrinkWearEpisodeActionReceiver.valid(request, "current", listOf("next")))
        assertFalse(BrinkWearEpisodeActionReceiver.valid(request, "other", listOf("next")))
        assertFalse(BrinkWearEpisodeActionReceiver.valid(request, "current", emptyList()))
    }

    @Test fun portableListsEscapeTheirNameAndKeepSubscriptionOrder() {
        val output = StringWriter()
        val rows = sequenceOf(BrinkOpmlExport.Subscription("A", "https://example.com/a"), BrinkOpmlExport.Subscription("B", "https://example.com/b"))
        assertEquals(2, BrinkOpmlExport.write(output, rows, title = "A & <B>"))
        assertTrue(output.toString().contains("<title>A &amp; &lt;B&gt;</title>"))
        assertEquals(listOf("https://example.com/a", "https://example.com/b"), BrinkFeedParser.parseOpml(output.toString()))
        assertNull(BrinkIncomingPodcastLists.parse(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(Uri.parse("file:///private/list.opml"), "text/x-opml")))
    }

    @Test fun videoClipFormatsHaveEvenBoundedFramesAndFullWidthProgress() {
        for (format in BrinkCardFormat.entries) {
            val geometry = BrinkClipVideo.Geometry.forFormat(format)
            assertEquals(0, geometry.width % 2); assertEquals(0, geometry.height % 2)
            assertTrue(geometry.width * geometry.height <= 1280 * 720)
            assertEquals(geometry.width - 2 * geometry.margin, BrinkClipVideo.filled(59, 60, geometry))
            assertTrue(geometry.barTop + BrinkClipVideo.BAR_HEIGHT < geometry.height)
        }
    }

    @Test fun watchBrowsesEverySavedEpisodeThroughSmallPagesWithoutRichNotesOrCarSettingCoupling() {
        val episodes = (0 until 140).map { episode("e$it").copy(notesHtml = "private large body".repeat(1000)) }
        BrinkCatalogStore.save(context, listOf(Show("s", "Show", "", "", "", 0, episodes)))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("s")).commit()
        BrinkProgress(context).markCompleted("e0", true)
        val roots = BrinkWearBrowseReader.page(context, BrinkWearBrowseRequest(1, BrinkWearProtocol.BROWSE_ROOT))
        assertEquals(listOf("Up Next", "Podcasts", "Playlists", "Library"), roots.entries.map { it.title })
        var node = BrinkAutoBrowseRepository.node("show", "s")
        var offset = 0; val found = mutableListOf<String>()
        repeat(100) { ticket ->
            val page = BrinkWearBrowseReader.page(context, BrinkWearBrowseRequest(ticket, node, offset))
            assertTrue(page.entries.size <= 4)
            page.entries.mapNotNullTo(found) { it.episode?.id }
            if (page.nextOffset >= 0) offset = page.nextOffset
            else {
                val more = page.entries.lastOrNull { it.episode == null }?.folderId
                if (more == null) {
                    assertEquals(episodes.map { it.id }, found)
                    assertEquals(found.size, found.distinct().size)
                    return
                }
                node = more; offset = 0
            }
        }
        fail("Watch browse continuations did not terminate")
    }

    @Test fun carSetupIsOnlyRequiredForAnEntirelyEmptyLibrary() {
        assertTrue(BrinkCarSetup.needsSetup(false, false, false, false))
        assertFalse(BrinkCarSetup.needsSetup(true, false, false, false))
        assertFalse(BrinkCarSetup.needsSetup(false, true, false, false))
        assertFalse(BrinkCarSetup.needsSetup(false, false, true, false))
        assertFalse(BrinkCarSetup.needsSetup(false, false, false, true))
    }

    @Test fun automotiveExcludesOrdinaryNotificationsEvenBeforeRuntimePermissionApis() {
        val manager = org.robolectric.Shadows.shadowOf(context.packageManager)
        manager.setSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE, false)
        assertTrue(BrinkLocalNotifications.allowed(context))
        manager.setSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE, true)
        try { assertFalse(BrinkLocalNotifications.allowed(context)) }
        finally { manager.setSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE, false) }
    }
}
