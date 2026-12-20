package club.cred.brink

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkRedirectMemoTest {
    @get:Rule val folder = TemporaryFolder()
    private val original = "https://dts.podtrac.com/redirect.mp3/pdst.fm/e/tracking.swap.fm/track/x/nyt.simplecastaudio.com/a/default.mp3"
    private val final = "https://nyt.simplecastaudio.com/a/default.mp3?token=signed"
    private val defaultWalk = BrinkRedirectMemo.walk
    private val defaultReachable = BrinkRedirectMemo.reachable
    private val walks = mutableListOf<String>()
    private val checks = mutableListOf<String>()
    private lateinit var saved: File

    /** Follows the chain on every open of [original], like DefaultHttpDataSource, and records what was opened. */
    private class Network(
        private val chains: Map<String, String>,
        val failing: MutableSet<String> = mutableSetOf(),
        private val redirects: Map<String, String> = emptyMap(),
    ) : DataSource {
        val requests = mutableListOf<DataSpec>()
        val opened get() = requests.map { it.uri.toString() }
        private var current: Uri? = null
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long {
            val requested = dataSpec.uri.toString()
            requests += dataSpec
            redirects[requested]?.let {
                throw HttpDataSource.InvalidResponseCodeException(
                    302, "Found", null, mapOf("Location" to listOf(it)), dataSpec, ByteArray(0),
                )
            }
            if (requested in failing) throw HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0))
            current = Uri.parse(chains[requested] ?: requested)
            return 1_000
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
        override fun getUri(): Uri? = current
        override fun close() { current = null }
    }

    @Before fun setup() {
        saved = File(folder.root, "redirect-ends-v1")
        BrinkRedirectMemo.resetForTests(saved)
        BrinkRedirectMemo.walk = { walks += it; null }
        BrinkRedirectMemo.reachable = { checks += it; true }
    }
    @After fun teardown() {
        BrinkRedirectMemo.walk = defaultWalk
        BrinkRedirectMemo.reachable = defaultReachable
        BrinkRedirectMemo.resetForTests()
    }

    private fun spec(uri: String, position: Long = 0) = DataSpec.Builder().setUri(uri).setPosition(position).setKey("episode").build()
    private fun prewarm() {
        BrinkRedirectMemo.prewarm(RuntimeEnvironment.getApplication(), original)
        BrinkRedirectMemo.flushForTests()
    }
    /** Writes the memory to disk and reads it back as the next launch would. */
    private fun relaunch() {
        BrinkRedirectMemo.flushForTests()
        BrinkRedirectMemo.resetForTests(saved)
    }

    @Test fun theResumeSeekAndLaterOpensSkipTheChain() {
        val network = Network(mapOf(original to final))
        val source = BrinkRedirectMemoDataSource(network)
        source.open(spec(original)); source.close()
        source.open(spec(original, position = 12_000_000)); source.close()
        source.open(spec(original, position = 30_000_000)); source.close()
        assertEquals(listOf(original, final, final), network.opened)
    }

    @Test fun anExpiredSignedLinkWalksTheChainAgain() {
        val network = Network(mapOf(original to final))
        val source = BrinkRedirectMemoDataSource(network)
        source.open(spec(original)); source.close()
        network.failing += final
        source.open(spec(original, position = 5_000)); source.close()
        assertEquals(listOf(original, final, original), network.opened)
        assertEquals("the fresh walk is remembered again", final, BrinkRedirectMemo.target(original))
    }

    @Test fun retriesChartableSoundCloudStreamsWithMedia3IcyOptInAndKeepsTheByteRange() {
        val tracker = "https://chtbl.com/track/example/episode"
        val soundCloud = "feeds.soundcloud.com/stream/123-sample.mp3?source=feed%2Ftest"
        val secure = "https://$soundCloud"
        val cdn = "https://cdn.example/signed.mp3"
        val network = Network(mapOf(secure to cdn), redirects = mapOf(tracker to "http://$soundCloud"))
        val source = BrinkRedirectMemoDataSource(network)
        val icy = mapOf("Icy-MetaData" to "1")
        val range = spec(tracker, position = 1_048_576).buildUpon()
            .setLength(8192).setHttpRequestHeaders(icy).build()

        assertEquals(1_000L, source.open(range))
        source.close()

        assertEquals(listOf(tracker, secure), network.opened)
        assertEquals(range.position, network.requests.last().position)
        assertEquals(range.length, network.requests.last().length)
        assertEquals(range.key, network.requests.last().key)
        assertEquals(icy, network.requests.last().httpRequestHeaders)
        assertEquals(cdn, BrinkRedirectMemo.target(tracker))

        source.open(spec(tracker, position = 2_097_152).withAdditionalHeaders(icy))
        source.close()
        assertEquals(listOf(tracker, secure, cdn), network.opened)
    }

    @Test fun leavesCredentialedAndUnrecognizedRedirectsUnchanged() {
        val tracker = "https://chtbl.com/track/example/episode"
        val target = "http://feeds.soundcloud.com/stream/123-sample.mp3"
        val unrelated = "https://tracker.example/track/episode"
        val cases = listOf(
            spec(tracker).withAdditionalHeaders(mapOf("Icy-MetaData" to "1", "Authorization" to "test")) to target,
            spec(tracker).withAdditionalHeaders(mapOf("Icy-MetaData" to "1", "Cookie" to "test")) to target,
            spec(tracker).withAdditionalHeaders(mapOf("Icy-MetaData" to "1", "If-Range" to "\"old-validator\"")) to target,
            spec(tracker).withAdditionalHeaders(mapOf("Icy-MetaData" to "0")) to target,
            spec(unrelated) to target,
            spec(tracker) to "http://feeds.soundcloud.com.evil.example/stream/sample.mp3",
            spec(tracker) to "http://test@feeds.soundcloud.com/stream/sample.mp3",
            spec(tracker) to "http://feeds.soundcloud.com:81/stream/sample.mp3",
        )
        for ((request, location) in cases) {
            val canonical = request.uri.toString()
            val network = Network(emptyMap(), redirects = mapOf(canonical to location))
            val source = BrinkRedirectMemoDataSource(network)
            val failure = assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { source.open(request) }
            source.close()
            assertEquals(302, failure.responseCode)
            assertEquals(listOf(canonical), network.opened)
            assertNull(BrinkRedirectMemo.target(canonical))
        }
    }

    @Test fun preservesIcyOptInForAnUnrelatedStream() {
        val live = "https://radio.example/live"
        val icy = mapOf("Icy-MetaData" to "1")
        val network = Network(emptyMap())
        val source = BrinkRedirectMemoDataSource(network)

        source.open(spec(live).withAdditionalHeaders(icy))
        source.close()

        assertEquals(listOf(live), network.opened)
        assertEquals(icy, network.requests.single().httpRequestHeaders)
    }

    @Test fun localFilesAndUnredirectedStreamsPassStraightThrough() {
        val network = Network(emptyMap())
        val source = BrinkRedirectMemoDataSource(network)
        source.open(spec("file:///storage/emulated/0/Android/data/club.cred.brink/files/Podcasts/a.audio")); source.close()
        source.open(spec("https://cdn.example/a.mp3")); source.close()
        source.open(spec("https://cdn.example/a.mp3")); source.close()
        assertNull(BrinkRedirectMemo.target("https://cdn.example/a.mp3"))
        assertEquals(3, network.opened.size)
    }

    @Test fun entriesExpireOnTheWallClockAndNeverDowngradeToCleartext() {
        BrinkRedirectMemo.remember(original, final, now = 1_000)
        assertEquals(final, BrinkRedirectMemo.target(original, now = 1_000 + BrinkRedirectMemo.TTL_MS))
        assertNull(BrinkRedirectMemo.target(original, now = 1_001 + BrinkRedirectMemo.TTL_MS))
        BrinkRedirectMemo.remember(original, "http://cdn.example/a.mp3", now = 5_000)
        assertNull(BrinkRedirectMemo.target(original, now = 5_000))
    }

    @Test fun aClockSetBackwardsDoesNotKeepAnEntryAlive() {
        BrinkRedirectMemo.remember(original, final, now = 50_000)
        assertNull(BrinkRedirectMemo.target(original, now = 49_000))
    }

    @Test fun endsSurviveARelaunchButMustBeCheckedAgain() {
        BrinkRedirectMemo.remember(original, final)
        relaunch()
        assertEquals(final, BrinkRedirectMemo.target(original))
        prewarm()
        assertEquals("a saved end is checked, not walked", listOf(final), checks)
        assertTrue(walks.isEmpty())
        prewarm()
        assertEquals("once confirmed it is not checked again", 1, checks.size)
    }

    @Test fun aSavedEndThatNoLongerServesAudioIsWalkedAgain() {
        BrinkRedirectMemo.remember(original, final)
        relaunch()
        BrinkRedirectMemo.reachable = { checks += it; false }
        BrinkRedirectMemo.walk = { walks += it; "https://nyt.simplecastaudio.com/a/default.mp3?token=renewed" }
        prewarm()
        assertEquals(listOf(original), walks)
        assertEquals("https://nyt.simplecastaudio.com/a/default.mp3?token=renewed", BrinkRedirectMemo.target(original))
    }

    @Test fun anEndConfirmedInThisProcessNeedsNoBackgroundWork() {
        BrinkRedirectMemo.remember(original, final)
        prewarm()
        assertTrue(checks.isEmpty()); assertTrue(walks.isEmpty())
    }

    @Test fun playingFromASavedEndConfirmsIt() {
        BrinkRedirectMemo.remember(original, final)
        relaunch()
        val network = Network(emptyMap())
        BrinkRedirectMemoDataSource(network).open(spec(original, position = 12_000_000))
        assertEquals(listOf(final), network.opened)
        prewarm()
        assertTrue("the open already proved it", checks.isEmpty())
    }

    @Test fun anUnknownChainIsWalkedAndRemembered() {
        BrinkRedirectMemo.walk = { walks += it; final }
        prewarm()
        assertEquals(listOf(original), walks)
        assertEquals(final, BrinkRedirectMemo.target(original))
    }

    @Test fun damagedOrCleartextLinesInTheFileAreIgnored() {
        saved.writeText("only\ttwo\n$original\thttp://cdn.example/a.mp3\t${System.currentTimeMillis()}\n" +
            "$original\t$final\tnot-a-time\n")
        BrinkRedirectMemo.resetForTests(saved)
        assertNull(BrinkRedirectMemo.target(original))
    }
}
