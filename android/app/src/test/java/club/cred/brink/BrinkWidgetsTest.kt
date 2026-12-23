package club.cred.brink

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.Player
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkWidgetsTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        BrinkSurfaceArtwork.clear()
    }
    @After fun close() { BrinkStorage.closeForTests(); BrinkSurfaceArtwork.clear() }
    private fun episode(id: String = "episode") = Episode(id, "show", "Episode title", "Show title", "rich notes", "https://example.invalid/audio", 120, "", 0)
    private fun catalog() = BrinkCatalogStore.save(context, listOf(Show("show", "Show title", "", "", "", 0, listOf(episode()))))
    @Test
    @Config(sdk = [28, 36])
    fun newWidgetsInflateWithExplicitLaunchActions() {
        val episode = episode()
        for ((inbox, entries) in listOf(true to listOf(episode), false to listOf(episode), true to emptyList())) {
            val result = BrinkHomeWidgets.views(context, 42, inbox, entries).apply(context, android.widget.FrameLayout(context))
            val title = result.findViewById<android.widget.TextView>(R.id.brink_home_widget_title)
            val action = result.findViewById<android.widget.ImageView>(R.id.brink_home_widget_action)
            assertTrue(title.text.isNotBlank())
            assertTrue(action.contentDescription.isNotBlank())
            assertEquals(android.view.View.GONE, result.findViewById<android.view.View>(R.id.brink_home_widget_row_one).visibility)
            if (inbox && entries.isNotEmpty()) assertTrue(action.contentDescription.contains(episode.title))
        }
    }

    @Test
    @Config(sdk = [28, 36])
    fun playerWidgetLogoUsesFrameworkTintInRemoteViews() {
        val layouts = listOf(
            Triple(R.layout.brink_widget_compact, R.id.widget_logo_bg, R.id.widget_logo_fg),
            Triple(R.layout.brink_widget_wide, R.id.widget_logo_bg, R.id.widget_logo_fg),
            Triple(R.layout.brink_widget_large, R.id.widget_art_logo_bg, R.id.widget_art_logo_fg),
            Triple(R.layout.brink_widget_large_queue_row, R.id.queue_widget_logo_bg, R.id.queue_widget_logo_fg),
        )
        for ((layout, background, foreground) in layouts) {
            val view = android.widget.RemoteViews(context.packageName, layout).apply(context, android.widget.FrameLayout(context))
            val backgroundTint = view.findViewById<android.widget.ImageView>(background).imageTintList?.defaultColor
            val foregroundTint = view.findViewById<android.widget.ImageView>(foreground).imageTintList?.defaultColor
            assertEquals(context.getColor(R.color.brink_widget_accent), backgroundTint)
            assertEquals(context.getColor(R.color.brink_widget_accent_ink), foregroundTint)
        }
    }

    @Test fun homeWidgetsAdaptToTallSizeAndLargeFonts() {
        assertEquals(1, BrinkHomeWidgets.visibleRows(110, 1f))
        assertEquals(2, BrinkHomeWidgets.visibleRows(150, 1f))
        assertEquals(3, BrinkHomeWidgets.visibleRows(190, 1f))
        assertEquals(1, BrinkHomeWidgets.visibleRows(190, 2f))
    }

    @Test fun quickActionsKeepDistinctImmutableDestinations() {
        val routes = mapOf(
            R.id.widget_search to BrinkShortcutTarget.Search,
            R.id.widget_go_resume to BrinkShortcutTarget.Resume,
            R.id.widget_go_inbox to BrinkShortcutTarget.Inbox,
            R.id.widget_go_queue to BrinkShortcutTarget.UpNext,
            R.id.widget_go_downloads to BrinkShortcutTarget.Downloads,
        )
        val pending = routes.map { (view, target) -> widgetDestination(context, view, target) }
        assertEquals(routes.size, pending.distinct().size)
        pending.zip(routes.values).forEach { (action, target) ->
            val saved = Shadows.shadowOf(action)
            assertTrue(saved.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            assertEquals(target, BrinkLauncherShortcuts.parse(saved.savedIntent)?.target)
        }
    }

    @Test fun recentWidgetReadsBoundedHistoryAndHonorsRemoval() {
        val progress = BrinkProgress(context)
        assertTrue(progress.widgetHistory().isEmpty())
        repeat(12) { progress.record("episode-$it", 1000L, 1000L) }
        assertEquals((11 downTo 3).map { "episode-$it" }, progress.widgetHistory())
        progress.removeFromHistory("episode-11")
        assertEquals("episode-10", progress.widgetHistory().first())
        progress.clearHistory()
        assertTrue(progress.widgetHistory().isEmpty())
    }

    @Test fun recentAndInboxPlaybackGrantsAreDistinctForTheSameEpisode() {
        val inbox = BrinkHomeWidgetPlayActivity.pending(context, "episode")
        val recent = BrinkHomeWidgetPlayActivity.pending(context, "episode", recent = true)
        assertNotEquals(inbox, recent)
        assertEquals("recent", Shadows.shadowOf(recent).savedIntent.data?.authority)
        assertEquals("play", Shadows.shadowOf(inbox).savedIntent.data?.authority)
    }

    @Test fun publicInboxIntentCannotForgeWidgetPlayback() {
        val intent = BrinkLauncherShortcuts.intent(context, BrinkShortcutTarget.Inbox)
            .setComponent(android.content.ComponentName(BuildConfig.APPLICATION_ID, MainActivity::class.java.name))
            .setPackage(BuildConfig.APPLICATION_ID)
            .putExtra("brink.widget.play.grant", "forged")
        assertEquals(BrinkShortcutTarget.Inbox, BrinkExternalLaunchIntents.parse(intent)?.target)
    }

    @Test
    @Config(sdk = [28, 36])
    fun pocketCastsPlayerWidgetsInflateAcrossSizesAndStates() {
        val loaded = BrinkWidgetState(
            episodeId = "ep-0",
            title = "Current episode",
            showTitle = "Brink Radio",
            positionMs = 60_000L,
            durationMs = 600_000L,
            phase = BrinkWidgetPhase.Paused,
            upcoming = (1..9).map { BrinkWidgetEpisode("ep-$it", "Up next $it", it * 60_000L) },
        )
        val empty = BrinkWidgetState(phase = BrinkWidgetPhase.Empty)

        // Small: hides play button when empty, shows when episode loaded.
        val smallEmpty = BrinkPlayerWidgets.views(context, 1, empty, bitmap = null, compact = true, tall = false)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals(android.view.View.GONE, smallEmpty.findViewById<android.view.View>(R.id.widget_play).visibility)
        val smallLoaded = BrinkPlayerWidgets.views(context, 1, loaded, bitmap = null, compact = true, tall = false)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals(android.view.View.VISIBLE, smallLoaded.findViewById<android.view.View>(R.id.widget_play).visibility)

        // Medium: shows controls when loaded, empty state when empty.
        val mediumEmpty = BrinkPlayerWidgets.views(context, 2, empty, bitmap = null, compact = false, tall = false)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals(android.view.View.GONE, mediumEmpty.findViewById<android.view.View>(R.id.widget_controls).visibility)
        assertEquals(android.view.View.VISIBLE, mediumEmpty.findViewById<android.view.View>(R.id.widget_empty).visibility)
        val mediumLoaded = BrinkPlayerWidgets.views(context, 2, loaded, bitmap = null, compact = false, tall = false)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals(android.view.View.VISIBLE, mediumLoaded.findViewById<android.view.View>(R.id.widget_controls).visibility)
        assertEquals(android.view.View.GONE, mediumLoaded.findViewById<android.view.View>(R.id.widget_empty).visibility)

        // Large: shows header + 9 queue rows when loaded, empty Up Next when queue is empty.
        val largeEmpty = BrinkPlayerWidgets.views(context, 3, empty, bitmap = null, compact = false, tall = true)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals(android.view.View.GONE, largeEmpty.findViewById<android.view.View>(R.id.widget_queue).visibility)
        assertEquals(android.view.View.VISIBLE, largeEmpty.findViewById<android.view.View>(R.id.widget_queue_empty).visibility)
        val largeLoaded = BrinkPlayerWidgets.views(context, 3, loaded, bitmap = null, compact = false, tall = true)
            .apply(context, android.widget.FrameLayout(context))
        assertEquals("Current episode", largeLoaded.findViewById<android.widget.TextView>(R.id.widget_title).text.toString())
        val queue = largeLoaded.findViewById<android.widget.LinearLayout>(R.id.widget_queue)
        assertEquals(android.view.View.VISIBLE, queue.visibility)
        assertEquals(9, queue.childCount)
        assertEquals(android.view.View.GONE, largeLoaded.findViewById<android.view.View>(R.id.widget_queue_empty).visibility)
    }

    @Test
    @Config(sdk = [28, 36])
    fun tallWideWidgetInflatesInRemoteViewsHost() {
        val state = BrinkWidgetState(phase = BrinkWidgetPhase.Restoring)
        val remoteViews = BrinkPlayerWidgets.views(context, 1, state, bitmap = null, compact = false, tall = true)
        val widget = remoteViews.apply(context, android.widget.FrameLayout(context))
        assertNotNull(widget.findViewById<android.view.View>(R.id.widget_title))
        assertFalse(widget.findViewById<android.view.View>(R.id.widget_play).isEnabled)
    }

    @Test fun coldWidgetReadsSavedPreviewAsPausedWithoutStartingPlayback() {
        catalog()
        BrinkStorage.write(context, "playback", PlaybackSnapshot("episode", positionMs = 30_000).json().toString())
        val state = BrinkWidgetStateReader.read(context, null)
        assertEquals(BrinkWidgetPhase.Paused, state.phase); assertEquals("episode", state.episodeId)
        assertEquals("Episode title", state.title); assertEquals(250, state.progress)
        assertFalse(state.pause); assertTrue(state.enabled)
    }
    @Test fun queueOnlySavedSessionCanOfferItsFirstEpisode() {
        catalog()
        BrinkStorage.write(context, "playback", PlaybackSnapshot(queue = listOf("episode")).json().toString())
        assertEquals("episode", BrinkWidgetStateReader.read(context, null).episodeId)
    }
    @Test fun emptyWidgetNeverInvokesLegacyFullLibraryInitialization() {
        BrinkStorage.write(context, "catalog", "malformed legacy catalog")
        assertEquals(BrinkWidgetPhase.Empty, BrinkWidgetStateReader.read(context, null).phase)
        assertNull(BrinkStorage.read(context, "playback"))
    }
    @Test fun restoreStateClearsEpisodeAndDisablesControls() {
        catalog()
        val state = BrinkWidgetStateReader.read(context, BrinkWidgetLiveState("episode", "Old title", playWhenReady = true), true)
        assertEquals(BrinkWidgetPhase.Restoring, state.phase); assertNull(state.episodeId); assertFalse(state.enabled)
        assertEquals("", state.artworkUrl)
    }
    @Test fun staleLiveGenerationCannotReplaceCurrentSavedSelection() {
        catalog(); BrinkStorage.write(context, "playback", PlaybackSnapshot("episode").json().toString())
        val stale = BrinkWidgetLiveState("other", "Wrong episode", restoreEpoch = BrinkStorage.restoreEpoch() - 1)
        assertEquals("episode", BrinkWidgetStateReader.read(context, stale).episodeId)
    }
    @Test fun shutdownFreezesTheFinalPlayerPositionInsteadOfAnOldProjection() {
        val initial = BrinkWidgetLiveState("episode", "Episode", positionMs = 12_000, durationMs = 120_000,
            playbackState = Player.STATE_READY, playWhenReady = true)
        try {
            BrinkPlayerWidgets.publish(context, initial)
            BrinkPlayerWidgets.serviceStopped(context, initial.copy(positionMs = 93_000))
            val stopped = requireNotNull(BrinkPlayerWidgets.liveSnapshot())
            assertEquals(93_000L, stopped.positionMs)
            assertFalse(stopped.isPlaying)
            assertFalse(stopped.playWhenReady)
        } finally {
            BrinkPlayerWidgets.restoring(context, true)
            BrinkPlayerWidgets.restoring(context, false)
        }
    }
    @Test fun bufferingAndErrorRemainDistinctAndTransportStaysAvailableOffline() {
        assertEquals(BrinkWidgetPhase.Buffering, BrinkWidgetStateReader.phase("episode", Player.STATE_BUFFERING, true, false, false))
        assertEquals(BrinkWidgetPhase.Paused, BrinkWidgetStateReader.phase("episode", Player.STATE_READY, false, false, false))
        val state = BrinkWidgetState(episodeId = "episode", phase = BrinkWidgetPhase.Error, offline = true)
        assertTrue(state.enabled); assertFalse(state.pause); assertTrue(state.detail.contains("retry"))
        assertEquals(BrinkWidgetPhase.Error, BrinkWidgetStateReader.phase("episode", Player.STATE_IDLE, true, true, false))
    }
    @Test fun endedOrErroredPlayIntentRetriesRatherThanPausingAndColdPlayAwaitsRealItem() {
        assertTrue(BrinkWidgetCommandPolicy.shouldPause(true, Player.STATE_BUFFERING, false))
        assertFalse(BrinkWidgetCommandPolicy.shouldPause(true, Player.STATE_ENDED, false))
        assertFalse(BrinkWidgetCommandPolicy.shouldPause(true, Player.STATE_IDLE, true))
        assertFalse(BrinkWidgetCommandPolicy.readyAfterPlay(false, true))
        assertFalse(BrinkWidgetCommandPolicy.readyAfterPlay(true, false))
        assertTrue(BrinkWidgetCommandPolicy.readyAfterPlay(true, true))
    }
    @Test fun commandsHaveDistinctImmutableExplicitPendingIntentsAndRejectMalformedActions() {
        val back = BrinkWidgetIntents.action(context, 11, BrinkWidgetAction.Back)
        val forward = BrinkWidgetIntents.action(context, 11, BrinkWidgetAction.Forward)
        val otherWidget = BrinkWidgetIntents.action(context, 12, BrinkWidgetAction.Back)
        assertNotEquals(back, forward); assertNotEquals(back, otherWidget)
        val saved = Shadows.shadowOf(back)
        assertTrue(saved.isBroadcast); assertTrue(saved.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertEquals(BrinkWidgetActionReceiver::class.java.name, saved.savedIntent.component!!.className)
        assertEquals(BrinkWidgetAction.Back, BrinkWidgetIntents.parse(saved.savedIntent))
        assertNull(BrinkWidgetIntents.parse(Intent(BrinkWidgetIntents.ACTION).setData(Uri.parse("https://control/11/Back"))))
        assertNull(BrinkWidgetIntents.parse(Intent(BrinkWidgetIntents.ACTION).setData(Uri.parse("brink-widget://control/-1/Back"))))
    }
    @Test fun artworkAndTitleUseDirectActivityPendingIntentWithSharedTypedPlayerRoute() {
        val pending = Shadows.shadowOf(BrinkWidgetIntents.open(context, 10, "episode"))
        assertTrue(pending.isActivity); assertTrue(pending.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertNull(pending.savedIntent.data)
        assertEquals(BrinkShortcutTarget.Player, BrinkLauncherShortcuts.parse(pending.savedIntent)!!.target)
    }
    @Test fun receiverGateAllowsDoubleTapBoundsBurstsAndReleasesExactlyOnce() {
        val gate = BrinkWidgetCommandGate()
        val first = gate.acquire()!!; val second = gate.acquire()!!
        assertNull(gate.acquire())
        first.close(); val third = gate.acquire()!!
        first.close(); assertNull(gate.acquire()) // A duplicate completion cannot free another command's slot.
        second.close(); third.close()
        assertNotNull(gate.acquire()); assertNotNull(gate.acquire()); assertNull(gate.acquire())
    }
    @Test fun bundledLargeRasterIsSampledBeforeAllocationAndFinalSurfaceIsBounded() {
        val decoded = CompletableFuture.supplyAsync { BrinkSurfaceArtwork.loadResource(context, R.drawable.masters, 256) }.get(5, TimeUnit.SECONDS)
        assertNotNull(decoded)
        assertTrue(decoded!!.width <= 512 && decoded.height <= 512)
        assertTrue(decoded.allocationByteCount <= 1024 * 1024)
        val final = CompletableFuture.supplyAsync { BrinkSurfaceArtwork.load(context, "", R.drawable.masters, 256) }.get(5, TimeUnit.SECONDS)
        assertNotNull(final); assertTrue(final!!.width <= 256 && final.height <= 256)
    }
    @Test fun timeoutAndLateAcknowledgementReleaseReceiverExactlyOnce() {
        val outcomes = ArrayList<Boolean>()
        val pending = BrinkWidgetCommandLifetime { outcomes.add(it) }
        pending.expire(); pending.finish(false); pending.expire()
        assertEquals(listOf(true), outcomes); assertTrue(pending.finished)
        val success = BrinkWidgetCommandLifetime { outcomes.add(it) }
        success.finish(false); success.expire()
        assertEquals(listOf(true, false), outcomes)
    }
    @Test fun coalescingRetainsOneScheduledRenderAcrossBurstAndAllowsNextBurst() {
        val gate = BrinkWidgetUpdateGate(); var scheduled = 0
        repeat(100) { gate.request { scheduled++ } }
        assertEquals(1, scheduled)
        gate.consume(); gate.request { scheduled++ }
        assertEquals(2, scheduled)
    }
    @Test fun progressProjectionHonorsActualPlaybackSpeedPauseAndDurationWithoutSecondTimer() {
        val playing = BrinkWidgetLiveState(positionMs = 10_000, durationMs = 60_000, playbackState = Player.STATE_READY,
            playWhenReady = true, playbackSpeed = 2f)
        assertEquals(40_000L, BrinkPlayerWidgets.projectedPosition(playing, 15_000))
        assertEquals(60_000L, BrinkPlayerWidgets.projectedPosition(playing, 60_000))
        assertEquals(10_000L, BrinkPlayerWidgets.projectedPosition(playing.copy(isPlaying = false), 15_000))
        assertEquals(0, BrinkWidgetState(positionMs = Long.MAX_VALUE, durationMs = 0).progress)
    }
    @Test fun artworkBoundsAndCacheMissesCannotTriggerNetworkOrLargeDecode() {
        assertEquals(256, BrinkSurfaceArtwork.boundedSize(4096)); assertEquals(1, BrinkSurfaceArtwork.boundedSize(-1))
        val sample = BrinkSurfaceArtwork.sampleSize(32768, 16384, 256)
        assertTrue(32768 / sample <= 512); assertTrue(16384 / sample <= 512)
        val image = CompletableFuture.supplyAsync { BrinkSurfaceArtwork.load(context, "", R.drawable.ic_launcher_foreground, 4096) }.get(5, TimeUnit.SECONDS)
        assertNotNull(image); assertTrue(image!!.width <= 256 && image.height <= 256)
        val miss = CompletableFuture.supplyAsync { BrinkSurfaceArtwork.load(context, "https://example.invalid/not-in-cache", 0, 256) }.get(5, TimeUnit.SECONDS)
        assertNull(miss)
    }
}
