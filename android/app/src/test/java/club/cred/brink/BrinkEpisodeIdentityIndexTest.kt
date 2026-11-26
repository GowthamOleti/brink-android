package club.cred.brink

import android.app.Application
import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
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
class BrinkEpisodeIdentityIndexTest {
    private lateinit var context: Context
    private lateinit var temporary: File
    private fun episode(id: String, audio: String = "https://example.org/$id.mp3", guid: String = "guid-$id") =
        Episode(id, "show", "Episode $id", "Show", "", audio, 60, "", 0, feedUrl = "https://example.org/feed", guid = guid)
    private fun show(episodes: List<Episode> = emptyList()) = Show("show", "Show", "Publisher", "", "", 0,
        episodes, "https://example.org/feed")
    private fun build(episodes: List<Episode>) = BrinkEpisodeIdentityIndex.build(temporary,
        show(episodes.take(128)), episodes.chunked(128).asSequence())
    private fun normalFingerprint(ids: Sequence<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        ids.distinct().sorted().forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads", "brink-feed-validators").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
        temporary = Files.createTempDirectory("brink-identity-test-").toFile()
    }
    @After fun finish() {
        temporary.deleteRecursively()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }

    @Test fun allSavedPagesPreserveCustomGuidAndAudioIdsOutsideFirstPreviewWindow() {
        val rows = (0..299).map { episode("legacy-$it", guid = "guid-$it") }
        build(rows).use { index ->
            assertEquals(128, index.original.episodes.size)
            val xml = """<rss><channel><title>Show</title><item><title>Old by GUID</title><guid>guid-250</guid><enclosure url="https://example.org/moved.mp3"/></item><item><title>Old by audio</title><guid>new-guid</guid><enclosure url="https://example.org/legacy-280.mp3"/></item></channel></rss>"""
            val parsed = BrinkFeedParser.parse(xml, index.original, index::existingId)
            assertEquals(setOf("legacy-250", "legacy-280"), parsed.episodes.map { it.id }.toSet())
        }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
    }

    @Test fun earliestGlobalGuidOrAudioMatchWinsOverLaterLocalOrRemoteCandidates() {
        val rows = (0..299).map { episode("legacy-$it") }.toMutableList()
        rows[5] = episode("first-guid", guid = "shared")
        rows[250] = episode("later-audio", audio = "https://example.org/shared.mp3", guid = "other")
        rows[270] = episode("later-guid", guid = "shared")
        build(rows).use { index ->
            assertEquals("first-guid", index.existingId("https://example.org/shared.mp3", "https://example.org/shared.mp3", "shared"))
            assertEquals("later-audio", index.existingId("https://example.org/shared.mp3", "https://example.org/shared.mp3", ""))
            assertEquals("first-guid", index.existingId("https://example.org/unmatched", "https://example.org/unmatched", "shared"))
        }
    }

    @Test fun historicalHttpAudioMatchesUpgradedHttpsEnclosureWithoutChangingId() {
        val rows = listOf(episode("original", audio = "http://example.org/audio.mp3", guid = ""))
        build(rows).use { index ->
            val xml = """<rss><channel><item><enclosure url="https://example.org/audio.mp3"/></item></channel></rss>"""
            assertEquals("original", BrinkFeedParser.parse(xml, index.original, index::existingId).episodes.single().id)
        }
    }

    @Test fun fingerprintUsesJavaUtf16OrderingIncludingSupplementaryUnicodeAndDeduplicatesUnion() {
        val ids = listOf("z", "हिन्दी", "😀", "\uE000", "a", "😀", "తెలుగు")
        build(ids.map { episode(it) }).use { index ->
            assertEquals(normalFingerprint(ids.asSequence()), index.fingerprint())
            val extra = listOf("new", "😀", "new", "\uD800\uDC00")
            assertEquals(normalFingerprint((ids + extra).asSequence()), index.fingerprintIncluding(extra.asSequence()))
        }
    }

    @Test fun canceledOrOversizedBuildClosesAndDeletesEveryTemporaryCompanion() {
        val rows = (0..299).map { episode("saved-$it") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            BrinkEpisodeIdentityIndex.build(temporary, show(rows.take(128)), rows.chunked(128).asSequence(),
                checkActive = { if (++checks == 150) throw CancellationException("Stopped") })
        }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            BrinkEpisodeIdentityIndex.build(temporary, show(rows.take(128)), rows.chunked(128).asSequence(), maxMetadataChars = 64)
        }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
        assertThrows(Exception::class.java) {
            BrinkEpisodeIdentityIndex.build(temporary, show(rows.take(128)), rows.chunked(128).asSequence(), maxDiskBytes = 8192)
        }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
    }

    @Test fun sourceGenerationChangeAbortsWithoutKeepingPartialIndex() {
        val rows = (0..299).map { episode("saved-$it") }
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            BrinkEpisodeIdentityIndex.build(temporary, show(rows.take(128)), rows.chunked(128).asSequence(),
                checkSource = { check(++checks < 170) { "Library replaced" } })
        }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
    }

    @Test fun conditional304UsesTheFingerprintOfAllSavedIdsBeyond128() = runBlocking {
        val rows = (0..299).map { episode("legacy-$it", guid = "guid-$it") }
        BrinkCatalogStore.save(context, listOf(show(rows)))
        val xml = """<rss><channel><title>Show</title><item><title>Preserved</title><guid>guid-250</guid><enclosure url="https://example.org/moved.mp3"/></item></channel></rss>"""
        val connections = ArrayList<Connection>()
        val repository = BrinkRepository(context)
        val first = repository.refreshSavedShow("show") { target -> Connection(target, 200, xml).also(connections::add) }
        assertTrue(first.episodes.any { it.id == "legacy-250" })
        assertEquals(300, BrinkCatalogStore.showPreviewPage(context, "show", 0, 128).total)
        val second = repository.refreshSavedShow("show") { target -> Connection(target, 304, "").also(connections::add) }
        assertEquals(128, second.episodes.size)
        assertEquals("\"saved-feed\"", connections[1].getRequestProperty("If-None-Match"))
        assertTrue(connections.all { it.disconnected })
        val key = BrinkFeedParser.stableId("https://example.org/feed")
        val stored = JSONObject(context.getSharedPreferences("brink-feed-validators", Context.MODE_PRIVATE).getString(key, null)!!)
        assertEquals(normalFingerprint(rows.asSequence().map { it.id }), stored.getString("catalog"))
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("brink-feed-identities-") })
    }

    @Test fun onlyAPublishedFullRefreshCanValidateExistingEpisodeEdits() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("saved")))))
        val xml = """<rss><channel><title>Updated show</title><item><title>New episode title</title><guid>guid-saved</guid><enclosure url="https://example.org/moved.mp3"/></item></channel></rss>"""
        val repository = BrinkRepository(context)
        repository.refreshSavedShow("show") { url -> Connection(url, 200, xml) }
        assertEquals("Episode saved", BrinkCatalogStore.preview(context, "saved")?.title)
        val unpublished = ArrayList<Connection>()
        repository.refreshCatalogShow("show", commit = false) { url -> Connection(url, 200, xml).also(unpublished::add) }
        assertNull(unpublished.single().getRequestProperty("If-None-Match"))
        assertEquals("Episode saved", BrinkCatalogStore.preview(context, "saved")?.title)

        val published = ArrayList<Connection>()
        repository.refreshCatalogShow("show") { url -> Connection(url, 200, xml).also(published::add) }
        assertNull(published.single().getRequestProperty("If-None-Match"))
        assertEquals("New episode title", BrinkCatalogStore.preview(context, "saved")?.title)
        assertEquals("https://example.org/moved.mp3", BrinkCatalogStore.preview(context, "saved")?.audio)
        assertNull(repository.refreshCatalogShow("show") { url -> Connection(url, 304, "").also(published::add) })
        assertEquals("\"saved-feed\"", published.last().getRequestProperty("If-None-Match"))

        val key = BrinkFeedParser.stableId("show|https://example.org/feed")
        val prefs = BrinkStorage.preferences(context, "brink-full-feed-validators")
        val validator = JSONObject(prefs.getString(key, null)!!)
        assertEquals(BrinkCatalogStore.showEpisodeVersion(context, "show"), validator.getString("idVersion"))
        assertTrue(prefs.edit().putString(key, validator.put("catalog", "stale fingerprint from an older build").toString()).commit())
        assertNull(repository.refreshCatalogShow("show") { url -> Connection(url, 304, "").also(published::add) })
        assertEquals("\"saved-feed\"", published.last().getRequestProperty("If-None-Match"))

        BrinkCatalogStore.upsertShow(context, show(listOf(episode("other"))), retainOlder = false)
        val refreshed = repository.refreshCatalogShow("show") { url -> Connection(url, 200, xml).also(published::add) }
        assertNotNull(refreshed)
        assertNull(published.last().getRequestProperty("If-None-Match"))
    }

    @Test fun committedFeedKeepsRichDetailsAndRetainedEpisodesWithLateHeaderMetadata() = runBlocking {
        val older = episode("older").copy(notesHtml = "Keep this body")
        BrinkCatalogStore.save(context, listOf(show(listOf(episode("saved"), older))))
        val notes = "<p>Notes &amp; more 🎙️</p>".repeat(4_000)
        val xml = """<rss><channel>
            <item><title>First match</title><guid>guid-saved</guid><enclosure url="https://example.org/moved.mp3"/>
              <description><![CDATA[$notes]]></description></item>
            <item><title>Duplicate</title><guid>guid-saved</guid><enclosure url="https://example.org/duplicate.mp3"/></item>
            <item><title>Latest</title><guid>new</guid><enclosure url="https://example.org/new.mp3"/>
              <pubDate>Tue, 10 Nov 2026 12:00:00 GMT</pubDate></item>
            <title>Final show title</title><image><url>https://example.org/cover.png</url></image>
            </channel></rss>"""
        val result = requireNotNull(BrinkRepository(context).refreshCatalogShow("show") { Connection(it, 200, xml) })
        assertTrue(result.episodes.isEmpty())
        val previews = BrinkCatalogStore.showPreviewPage(context, "show", 0).episodes
        assertEquals(listOf("Latest", "First match", "Episode older"), previews.map(Episode::title))
        assertEquals("Final show title", previews[1].showTitle)
        assertEquals("https://example.org/cover.png", previews[1].artworkUrl)
        assertTrue(previews[1].notesHtml.isEmpty())
        assertEquals(notes, BrinkCatalogStore.episode(context, "saved")?.notesHtml)
        assertEquals(older.notesHtml, BrinkCatalogStore.episode(context, "older")?.notesHtml)
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("brink-feed-") })
    }

    @Test fun malformedNewFeedNeverPublishesPartialRowsAndCanBeRetried() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show()))
        val repository = BrinkRepository(context)
        val feed = "https://example.org/new-feed"
        val start = """<rss><channel><item><guid>new</guid><enclosure url="https://example.org/new.mp3"/></item>"""
        val id = "feed-" + BrinkFeedParser.stableId(feed)
        val before = BrinkStorage.playbackRevision().library
        try {
            repository.addFeed(feed) { Connection(it, 200, start) }
            fail("Truncated XML must not publish its staged episodes")
        } catch (_: IllegalArgumentException) { }
        assertFalse(BrinkCatalogStore.containsShow(context, id))
        assertEquals(before, BrinkStorage.playbackRevision().library)

        val result = repository.addFeed(feed) { Connection(it, 200, "$start</channel></rss>") }
        assertEquals(id, result.id)
        assertTrue(result.episodes.isEmpty())
        assertEquals("new", BrinkCatalogStore.showPreviewPage(context, id, 0).episodes.single().guid)
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("brink-feed-") })
    }

    @Test fun identicalPublisherResponseKeepsTheExistingCatalogRevision() = runBlocking {
        val xml = """<rss><channel><title>Show</title><item><guid>saved</guid>
            <enclosure url="https://example.org/saved.mp3"/><description>Full episode notes</description>
            </item></channel></rss>"""
        val parsed = BrinkFeedParser.parse(xml, show())
        BrinkCatalogStore.save(context, listOf(parsed))
        val before = BrinkStorage.playbackRevision().library
        BrinkRepository(context).refreshCatalogShow("show") { Connection(it, 200, xml) }
        assertEquals(before, BrinkStorage.playbackRevision().library)
    }

    @Test fun automaticDownloadRefreshAppendsNewReleasesOnlyWhileCurrent() = runBlocking {
        val saved = episode("saved").copy(notesHtml = "Keep saved notes")
        val rows = listOf(saved) + List(150) { episode("older-$it") }
        BrinkCatalogStore.save(context, listOf(show(rows)))
        val xml = """<rss><channel><title>New Show Title</title>
            <item><title>Edited</title><guid>guid-saved</guid><enclosure url="https://example.org/moved.mp3"/></item>
            <item><guid>new</guid><enclosure url="https://example.org/new.mp3"/><description>New notes</description></item>
            </channel></rss>"""
        val repository = BrinkRepository(context)
        val calls = ArrayList<Connection>()
        repository.refreshDownloadFeed("show", { false }) { Connection(it, 200, xml).also(calls::add) }
        assertEquals(rows.size, BrinkCatalogStore.showPreviewPage(context, "show", 0).total)
        repository.refreshDownloadFeed("show", { true }) { Connection(it, 200, xml).also(calls::add) }
        assertNull(calls.last().getRequestProperty("If-None-Match"))
        val page = BrinkCatalogStore.showPreviewPage(context, "show", 0)
        assertEquals(rows.size + 1, page.total)
        assertEquals("new", page.episodes.first().guid)
        assertEquals("New notes", BrinkCatalogStore.episode(context, page.episodes.first().id)?.notesHtml)
        assertEquals(saved, BrinkCatalogStore.episode(context, "saved")?.copy(artwork = saved.artwork))
        assertEquals("older-149", BrinkCatalogStore.showPreviewPage(context, "show", 150).episodes.last().id)
        assertEquals("Show", BrinkCatalogStore.header(context, "show").getString("title"))
        repository.refreshDownloadFeed("show", { true }) { Connection(it, 304, "").also(calls::add) }
        assertEquals("\"saved-feed\"", calls.last().getRequestProperty("If-None-Match"))
        repository.refreshCatalogShow("show") { Connection(it, 200, xml).also(calls::add) }
        assertNull(calls.last().getRequestProperty("If-None-Match"))
        assertEquals("Edited", BrinkCatalogStore.preview(context, "saved")?.title)
    }

    @Test fun interruptedCatalogPublicationRollsBackStagedRows() {
        val original = show(listOf(episode("saved"), episode("older")))
        BrinkCatalogStore.save(context, listOf(original))
        val before = BrinkStorage.playbackRevision().library
        BrinkFeedEpisodeSpool.open(temporary).use { staged ->
            staged.append(episode("saved").copy(title = "Edited", publishedAt = 2))
            staged.append(episode("new").copy(publishedAt = 1))
            assertThrows(CancellationException::class.java) {
                BrinkCatalogStore.upsertFeed(context, original.copy(title = "Edited", episodes = emptyList()), staged) {
                    if (BrinkCatalogStore.episode(context, "saved")?.title == "Edited") throw CancellationException()
                }
            }
        }
        assertEquals(before, BrinkStorage.playbackRevision().library)
        assertEquals("Episode saved", BrinkCatalogStore.episode(context, "saved")?.title)
        assertNull(BrinkCatalogStore.episode(context, "new"))
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
    }

    @Test fun priorProcessOrphansAreRemovedWhileConcurrentLiveIndexesRemainUsable() {
        val first = build(listOf(episode("first")))
        try {
            val liveDirectory = temporary.listFiles().orEmpty().single()
            val orphan = File(temporary, "brink-feed-identities-${java.util.UUID.randomUUID()}").also { assertTrue(it.mkdir()) }
            File(orphan, ".owner").writeText("prior-process-owner")
            File(orphan, "identities.db").writeText("abandoned")
            File(orphan, "identities.db-wal").writeText("abandoned journal")
            val unrelated = File(temporary, "unrelated-cache").also { assertTrue(it.mkdir()) }
            File(unrelated, "keep").writeText("unrelated")
            build(listOf(episode("second"))).use { second ->
                assertFalse(orphan.exists())
                assertTrue(liveDirectory.exists())
                assertEquals("first", first.existingId("https://example.org/first.mp3", "https://example.org/first.mp3", ""))
                assertEquals(normalFingerprint(sequenceOf("second")), second.fingerprint())
                assertTrue(unrelated.exists())
            }
            assertTrue(liveDirectory.exists())
            unrelated.deleteRecursively()
        } finally { first.close() }
        assertTrue(temporary.listFiles().orEmpty().isEmpty())
    }

    @Test fun orphanSweepIsBoundedAndClosingAnIndexIsIdempotent() {
        repeat(10) {
            val orphan = File(temporary, "brink-feed-identities-${java.util.UUID.randomUUID()}").also { directory -> assertTrue(directory.mkdir()) }
            File(orphan, ".owner").writeText("dead-owner")
        }
        val index = build(listOf(episode("live")))
        assertEquals(3, temporary.listFiles().orEmpty().size) // Eight dead directories swept, plus one live.
        index.close(); index.close()
        assertEquals(2, temporary.listFiles().orEmpty().size)
    }

    private class Connection(target: String, private val status: Int, body: String) : HttpURLConnection(URL(target)) {
        private val bytes = body.toByteArray(Charsets.UTF_8)
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "etag" -> "\"saved-feed\""
            "content-type" -> "application/rss+xml; charset=UTF-8"
            "content-length" -> bytes.size.toString()
            else -> null
        }
    }
}
