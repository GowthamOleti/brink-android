package club.cred.brink

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaMetadata as CastMetadata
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

    @Test fun castUsesPublisherArtworkInsteadOfThePhoneOnlyBrowseUri() {
        val artwork = "https://cdn.example.invalid/cover.jpg"
        val episode = Episode("cast", "show", "Episode", "Show", "", "https://example.invalid/cast.mp3", 60, "", R.drawable.vergecast)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, listOf(episode), artworkUrl = artwork)))
        val canonical = BrinkAutoBrowseRepository(context).resolve(listOf(episode.id)).single()
        assertEquals("content", canonical.mediaMetadata.artworkUri?.scheme)
        val converter = BrinkCastItemConverter()
        val castItem = converter.toMediaQueueItem(canonical)
        val castMedia = requireNotNull(castItem.media)
        assertEquals(artwork, castMedia.metadata?.images?.firstOrNull()?.url.toString())
        val castMetadata = requireNotNull(castMedia.metadata)
        assertEquals(CastMetadata.MEDIA_TYPE_MUSIC_TRACK, castMetadata.mediaType)
        assertEquals(episode.title, castMetadata.getString(CastMetadata.KEY_TITLE))
        assertEquals(episode.showTitle, castMetadata.getString(CastMetadata.KEY_ARTIST))
        assertFalse(castMetadata.containsKey(CastMetadata.KEY_ALBUM_TITLE))
        assertFalse(castMetadata.containsKey(CastMetadata.KEY_SUBTITLE))
        assertEquals("audio/mpeg", castMedia.contentType)
        assertEquals(episode.id, converter.toMediaItem(castItem).mediaId)
        assertNull(BrinkCast.artworkUri("content://club.cred.brink/artwork/cover"))
    }
    @Test fun canonicalPlaybackResolvesPublisherVideoAndRespectsAudioOnlyClients() {
        val video = "https://example.invalid/manifest"
        val episode = BrinkCatalogStore.preview(context, "a")!!.copy(publisherHlsUrl = video, detailsLoaded = true)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, listOf(episode))))
        val repository = BrinkAutoBrowseRepository(context)
        val videoItem = repository.resolve(listOf(episode.id)).single()
        assertEquals(video, videoItem.localConfiguration?.uri.toString())
        assertTrue(videoItem.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true)
        assertEquals(episode.audio, repository.resolve(listOf(episode.id), allowVideo = false).single().localConfiguration?.uri.toString())
        BrinkStorage.preferences(context, "brink-native").edit().putBoolean("videoAsAudio", true).commit()
        assertEquals(episode.audio, repository.resolve(listOf(episode.id)).single().localConfiguration?.uri.toString())
    }
    @Test fun voiceEpisodeAndColdResumeBothHonorTheAudioOnlyRequest() {
        val video = "https://example.invalid/manifest.m3u8"
        val episode = BrinkCatalogStore.preview(context, "a")!!.copy(title = "Distinct episode title", publisherHlsUrl = video, detailsLoaded = true)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, listOf(episode))))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show")).commit()
        val repository = BrinkAutoBrowseRepository(context)
        assertEquals(episode.audio, repository.voice(episode.title).single().localConfiguration?.uri.toString())
        assertEquals(video, repository.voice(episode.title, allowVideo = true).single().localConfiguration?.uri.toString())

        BrinkPlaybackStore(context).save(PlaybackSnapshot(episode.id, positionMs = 12_000))
        val writer = BrinkPlaybackPersistence(context)
        val callback = BrinkAutoLibraryCallback(context, scope, { allowVideo -> writer.restorePlan(allowVideo = allowVideo) }, { intent }, { false })
        val result = callback.resume(allowVideo = false).get(5, TimeUnit.SECONDS)
        assertEquals(12_000L, result.startPositionMs)
        assertEquals(episode.audio, result.mediaItems.single().localConfiguration?.uri.toString())
    }
    @Test fun browserPagesAreDisjointAndKeepTheMoreChild() {
        val rows = listOf("first", "second", "third", "more")
        assertEquals(listOf("first", "second"), brinkBrowserPage(rows, 0, 2))
        assertEquals(listOf("third", "more"), brinkBrowserPage(rows, 1, 2))
        assertEquals(rows, brinkBrowserPage(rows, 0, Int.MAX_VALUE))
        assertTrue(brinkBrowserPage(rows, Int.MAX_VALUE, Int.MAX_VALUE).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { brinkBrowserPage(rows, 0, 0) }
    }
    private fun plan() = PlaybackRestorePlan(listOf(episodeMediaItem(context, BrinkCatalogStore.preview(context, "a")!!)),
        12_000, BrinkStorage.playbackRevision(), BrinkStorage.restoreEpoch())
    @Test fun legacyAdmissionCompletesInlineWithoutWaitingForMainOrPersistence() {
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val job = BrinkPersistenceExecutor.submit {
            held.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val callback = BrinkAutoLibraryCallback(context, mainScope, { error("Admission touched restore") }, { 0 }, { false },
                episodeCommand = { error("Admission invoked command") })
            fun legacy(name: String, uid: Int, trusted: Boolean) =
                androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                    name, 1, uid, androidx.media3.session.MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION,
                    androidx.media3.session.MediaSession.ControllerInfo.LEGACY_CONTROLLER_INTERFACE_VERSION,
                    trusted, android.os.Bundle.EMPTY, true)
            val own = callback.connectController(legacy(context.packageName, android.os.Process.myUid(), false))
            val foreign = callback.connectController(legacy(context.packageName, android.os.Process.myUid() + 73, true))
            assertTrue("The legacy caller may already be blocking this looper", own.isDone)
            assertTrue(foreign.isDone)
            assertTrue(own.get().isAccepted)
            assertTrue(own.get().availableSessionCommands.contains(BrinkEpisodeCommands.command))
            assertFalse("Spoofed caller must still fail existing UID/package admission", foreign.get().isAccepted)
            val pkg = "brink.test.approvedbrowser"
            val uid = android.os.Process.myUid() + 74
            val manager = org.robolectric.Shadows.shadowOf(context.packageManager)
            manager.setPackagesForUid(uid, pkg)
            val browser = callback.connectController(legacy(pkg, uid, true))
            assertTrue(browser.isDone)
            assertTrue(browser.get().isAccepted)
            assertFalse(browser.get().availableSessionCommands.contains(BrinkEpisodeCommands.command))
            val modern = androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                pkg, 1, uid, 1, 1, true, android.os.Bundle.EMPTY, false)
            val pending = callback.connectController(modern)
            assertFalse("Modern admission stays off the calling looper", pending.isDone)
            pending.cancel(false)
        } finally {
            release.countDown()
            job.get(5, TimeUnit.SECONDS)
            mainScope.cancel()
        }
    }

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
        val selected = callback.setItems(items, 150, 77_000, own = true).get(5, TimeUnit.SECONDS)
        assertEquals(episodes.map { it.id }, selected.mediaItems.map { it.mediaId })
        assertEquals(150, selected.startIndex)
        assertEquals(77_000L, selected.startPositionMs)
        assertEquals(episodes[150].audio, selected.mediaItems[150].localConfiguration!!.uri.toString())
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
    @Test fun aCarSelectionKeepsLiveAndDetachedUpNextWithoutRepeatingTheSelectedEpisode() {
        val callback = BrinkAutoLibraryCallback(context, scope, { CompletableFuture.completedFuture(null) }, { intent }, { false })
        val live = callback.setItems(listOf(media("b")), C.INDEX_UNSET, 0, carQueue = { listOf("a", "b") })
            .get(5, TimeUnit.SECONDS)
        assertEquals(listOf("b", "a"), live.mediaItems.map { it.mediaId })
        BrinkPlaybackStore(context).detachedQueue(listOf("a", "b"))
        val cold = callback.setItems(listOf(media("a")), C.INDEX_UNSET, 0, carQueue = { null }).get(5, TimeUnit.SECONDS)
        assertEquals(listOf("a", "b"), cold.mediaItems.map { it.mediaId })
    }
}
