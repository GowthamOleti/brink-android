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
