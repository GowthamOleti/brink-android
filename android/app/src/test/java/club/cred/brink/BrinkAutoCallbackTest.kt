package club.cred.brink

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Callback ownership tests with controlled persistence futures; no service, engine or UI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAutoCallbackTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private var intent = 0L
    private fun media(id: String) = MediaItem.Builder().setMediaId(id).setUri("file:///untrusted").build()
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-retention", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val episodes = listOf("a", "b").map { Episode(it, "show", it, "Show", "", "https://example.invalid/$it.mp3", 60, "", R.drawable.vergecast) }
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, episodes)))
    }
    @After fun teardown() {
        scope.cancel(); BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS); BrinkStorage.closeForTests()
    }
    private fun plan() = PlaybackRestorePlan(listOf(episodeMediaItem(context, BrinkCatalogStore.preview(context, "a")!!)),
        12_000, BrinkStorage.playbackRevision(), BrinkStorage.restoreEpoch())
    @Test fun lateColdResumeCannotReplaceAnExplicitSetThatArrivedDuringItsIo() {
        val delayed = CompletableFuture<PlaybackRestorePlan?>()
        val callback = BrinkAutoLibraryCallback(context, scope, { delayed }, { intent }, { false })
        val resume = callback.resume()
        val selected = callback.setItems(listOf(media("b")), 0, 0).get(5, TimeUnit.SECONDS)
        assertEquals("b", selected.mediaItems.single().mediaId)
        delayed.complete(plan())
        assertThrows(ExecutionException::class.java) { resume.get(5, TimeUnit.SECONDS) }
    }
    @Test fun pauseIntentCancelsPendingResumptionAndSuccessfulResumeKeepsItsSavedPosition() {
        val delayed = CompletableFuture<PlaybackRestorePlan?>()
        val callback = BrinkAutoLibraryCallback(context, scope, { delayed }, { intent }, { false })
        val resume = callback.resume(); intent++
        delayed.complete(plan())
        assertThrows(ExecutionException::class.java) { resume.get(5, TimeUnit.SECONDS) }
        val fresh = BrinkAutoLibraryCallback(context, scope, { CompletableFuture.completedFuture(plan()) }, { intent }, { false })
        assertEquals(12_000L, fresh.resume().get(5, TimeUnit.SECONDS).startPositionMs)
    }
    @Test fun ownAppLargeQueuesResolveInChunksWhileExternalRequestsStayBounded() {
        val episodes = (0 until 201).map { Episode("large-$it", "show", "Episode", "Show", "", "https://example.invalid/$it.mp3", 60, "", R.drawable.vergecast) }
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, episodes)))
        val callback = BrinkAutoLibraryCallback(context, scope, { CompletableFuture.completedFuture(null) }, { intent }, { false })
        val items = episodes.map { media(it.id) }
        val selected = callback.setItems(items, 0, 0, own = true).get(5, TimeUnit.SECONDS)
        assertEquals(episodes.map { it.id }, selected.mediaItems.map { it.mediaId })
        assertThrows(ExecutionException::class.java) { callback.setItems(items, 0, 0).get(5, TimeUnit.SECONDS) }
    }
    @Test fun queueAdditionsDoNotCancelEachOtherAndSanitizedSetRestoresSavedResume() {
        val callback = BrinkAutoLibraryCallback(context, scope, { CompletableFuture.completedFuture(null) }, { intent }, { false })
        val first = callback.addItems(listOf(media("a")))
        intent++ // Independent transport requests must not discard queue edits.
        val second = callback.addItems(listOf(media("b")))
        assertEquals("a", first.get(5, TimeUnit.SECONDS).single().mediaId)
        assertEquals("b", second.get(5, TimeUnit.SECONDS).single().mediaId)
        BrinkProgress(context).record("b", 23_000, 1000)
        val selected = callback.setItems(listOf(media("b")), C.INDEX_UNSET, C.TIME_UNSET).get(5, TimeUnit.SECONDS)
        assertEquals(23_000L, selected.startPositionMs)
        assertEquals("https://example.invalid/b.mp3", selected.mediaItems.single().localConfiguration!!.uri.toString())
    }
}
