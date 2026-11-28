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
    private class Network(private val chains: Map<String, String>, val failing: MutableSet<String> = mutableSetOf()) : DataSource {
        val opened = mutableListOf<String>()
        private var current: Uri? = null
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long {
            val requested = dataSpec.uri.toString()
            opened += requested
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
