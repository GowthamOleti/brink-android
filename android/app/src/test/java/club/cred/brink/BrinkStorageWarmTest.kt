package club.cred.brink

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Warm families never wait on a writer holding the app lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStorageWarmTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    @After fun tearDown() {
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    @Test fun warmedFamilyIsReusedAndReadsItsDurableValue() {
        BrinkStorage.preferences(context, "brink-native").edit().putFloat("speed", 1.5f).commit()
        BrinkStorage.closeForTests()
        BrinkStorage.initialize(context)
        BrinkStorage.warmPreferences(context, BrinkApplication.PLAYBACK_PREFERENCE_FAMILIES)
        val warmed = BrinkStorage.preferences(context, "brink-native")
        assertSame(warmed, BrinkStorage.preferences(context, "brink-native"))
        assertEquals(1.5f, warmed.getFloat("speed", 1f))
    }

    @Test fun warmedFamilyReadsWhileAnotherThreadHoldsALongTransaction() {
        BrinkStorage.initialize(context)
        BrinkStorage.warmPreferences(context, BrinkApplication.PLAYBACK_PREFERENCE_FAMILIES)
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer = Thread {
            BrinkStorage.transaction(context) {
                writing.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }.apply { start() }
        assertTrue(writing.await(5, TimeUnit.SECONDS))
        // Simulates the playback service's main-thread read during a feed publish.
        val started = System.nanoTime()
        assertEquals(1f, BrinkStorage.preferences(context, "brink-native").getFloat("speed", 1f))
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        release.countDown()
        writer.join(5_000)
        assertTrue("A warm family must not wait for the writer (waited $waitedMs ms)", waitedMs < 1_000)
    }

    @Test fun warmingUnknownOrRepeatedFamiliesIsHarmless() {
        BrinkStorage.initialize(context)
        BrinkStorage.warmPreferences(context, listOf("brink-native", "brink-native"))
        BrinkStorage.warmPreferences(context, BrinkApplication.PLAYBACK_PREFERENCE_FAMILIES)
    }
}
