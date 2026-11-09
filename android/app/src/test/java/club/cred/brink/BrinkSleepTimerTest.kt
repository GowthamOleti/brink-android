package club.cred.brink

import android.app.Application
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import club.cred.brink.thirdparty.PocketCastsSleepTimerPolicy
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BrinkSleepTimerTest {
    private lateinit var context: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var controller: BrinkSleepTimerController? = null
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() {
        controller?.close(); scope.cancel()
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests()
    }
    @Test fun allTimerModesAndSettingsRoundTripWithBoundedInputsAndNoCustomPresetOverwrite() {
        BrinkSleepStore.saveSettings(context, BrinkSleepSettings(autoRestart = true, shakeToRestart = true, customMinutes = 73))
        BrinkSleepStore.startMinutes(context, 15)
        assertEquals(73, BrinkSleepStore.settings(context).customMinutes)
        val timed = BrinkSleepStore.snapshot(context)
        assertEquals(15 * 60_000L, timed.durationMs)
        assertEquals(timed, BrinkSleepStore.decode(BrinkSleepStore.encode(timed)))
        BrinkSleepStore.addMinutes(context, 5)
        assertEquals(timed.deadlineMs + 300_000, BrinkSleepStore.snapshot(context).deadlineMs)
        assertEquals(timed.durationMs, BrinkSleepStore.snapshot(context).durationMs)
        BrinkSleepStore.startEpisodes(context, 3)
        assertEquals(3, BrinkSleepStore.snapshot(context).remainingCount)
        BrinkSleepStore.startChapters(context, 2)
        assertEquals(BrinkSleepMode.Chapters, BrinkSleepStore.snapshot(context).mode)
        assertEquals(2, BrinkSleepStore.settings(context).chapterCount)
        BrinkSleepStore.cancel(context)
        assertFalse(BrinkSleepStore.snapshot(context).active)
        assertEquals(0L, BrinkStorage.preferences(context, "brink-native").getLong("sleepUntil", 0))
        assertThrows(IllegalArgumentException::class.java) { BrinkSleepStore.startMinutes(context, 0) }
        assertThrows(IllegalArgumentException::class.java) { BrinkSleepStore.startEpisodes(context, 241) }
    }
    @Test fun automaticRestartWindowIsBoundedAndEpisodeIdentityIsRespected() {
        val expired = BrinkSleepTimerState(lastMode = BrinkSleepMode.Episodes, requestedCount = 2,
            finishedAtMs = 100_000, lastEndedEpisodeId = "ended")
        assertTrue(PocketCastsSleepTimerPolicy.canAutoRestart(expired, 120_000, "next"))
        assertFalse(PocketCastsSleepTimerPolicy.canAutoRestart(expired, 120_000, "ended"))
        assertFalse(PocketCastsSleepTimerPolicy.canAutoRestart(expired, 160_000, "next"))
        assertFalse(PocketCastsSleepTimerPolicy.canAutoRestart(expired, 99_000, "next"))
        assertFalse(PocketCastsSleepTimerPolicy.canAutoRestart(expired.copy(mode = BrinkSleepMode.Episodes), 120_000, "next"))
        assertEquals(.5f, PocketCastsSleepTimerPolicy.fade(2_500), .001f)
        assertFalse(PocketCastsSleepTimerPolicy.shaken(0f, 0f, 9.81f))
        assertTrue(PocketCastsSleepTimerPolicy.shaken(25f, 0f, 9.81f))
    }
    private class FakePlayer {
        var id = "one"
        var position = 0L
        var gain = .8f
        var playing = true
        var pauses = 0
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> MediaItem.Builder().setMediaId(id).setUri("https://example.com/audio.mp3").build()
                "getCurrentPosition" -> position
                "getDuration" -> 60_000L
                "isPlaying", "getPlayWhenReady" -> playing
                "getVolume" -> gain
                "setVolume" -> { gain = args!![0] as Float; null }
                "toString" -> "FakePlayer"
                else -> when (method.returnType) { Boolean::class.javaPrimitiveType -> false; Int::class.javaPrimitiveType -> 0; Long::class.javaPrimitiveType -> 0L; else -> null }
            }
        } as Player
    }
    @Test fun episodeCompletionIsConsumedOnceAndPausesWithoutNeedingAnActivity() {
        val fake = FakePlayer()
        BrinkSleepStore.startEpisodes(context, 2)
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++; fake.playing = false }).also { it.reload() }
        controller!!.onEnded(); controller!!.onEnded()
        assertEquals(0, fake.pauses)
        fake.id = "two"
        controller!!.onTransition("two", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(0, fake.pauses)
        controller!!.onEnded()
        assertEquals(1, fake.pauses)
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        assertFalse(BrinkSleepStore.snapshot(context).active)
    }
    @Test fun countdownFadesAndRestoresOriginalGainAndRestoreCancelsResources() {
        val fake = FakePlayer()
        BrinkSleepStore.startMinutes(context, 1)
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++; fake.playing = false }).also { it.reload() }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(57))
        assertTrue(fake.gain < .8f)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(1, fake.pauses)
        assertEquals(.8f, fake.gain, .001f)
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkSleepStore.startMinutes(context, 1); controller!!.reload()
        BrinkStorage.restoring = true
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        BrinkStorage.restoring = false
        controller!!.onLibraryRestored()
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        assertFalse(BrinkSleepStore.snapshot(context).active)
        assertEquals(.8f, fake.gain, .001f)
    }

    @Test fun chapterMetadataEstablishesBaselineAndChapterChangesConsumeExactlyOneBoundary() {
        val fake = FakePlayer().apply { position = 5_000 }
        BrinkSleepStore.startChapters(context, 2)
        controller = BrinkSleepTimerController(context, fake.player, scope,
            pauseForSleep = { fake.pauses++; fake.playing = false },
            chaptersForEpisode = { listOf(Chapter(0, "First"), Chapter(10_000, "Second"), Chapter(20_000, "Third")) }).also { it.reload() }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(0, fake.pauses)
        fake.position = 11_000
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(0, fake.pauses)
        fake.position = 21_000
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1, fake.pauses)
    }
    @Test fun aQueuedBoundaryWriteCannotBeRolledBackByAnUnrelatedPreferenceReload() {
        val fake = FakePlayer()
        BrinkSleepStore.startEpisodes(context, 2)
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++ }).also { it.reload() }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        BrinkPersistenceExecutor.submit { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        try {
            controller!!.onEnded() // Locally remaining=1, durable remaining=2 while writer is busy.
            controller!!.reload()
            fake.id = "two"
            controller!!.onTransition("two", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            controller!!.onEnded()
            assertEquals(1, fake.pauses)
        } finally { release.countDown() }
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        assertFalse(BrinkSleepStore.snapshot(context).active)
    }
    @Test fun explicitPlayAfterAnOverdueTimerDoesNotReceiveALatePauseAndCanRestart() {
        val fake = FakePlayer().apply { playing = false }
        BrinkSleepStore.saveSettings(context, BrinkSleepSettings(autoRestart = true))
        BrinkSleepStore.startMinutes(context, 1)
        val old = BrinkSleepStore.snapshot(context).generation
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++ }).also { it.reload() }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        controller!!.onPlay()
        assertEquals(0, fake.pauses)
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        assertTrue(BrinkSleepStore.snapshot(context).active)
        assertNotEquals(old, BrinkSleepStore.snapshot(context).generation)
    }
    @Test fun staleBoundaryWritesCannotCancelAReplacementTimer() {
        BrinkSleepStore.startEpisodes(context, 1)
        val old = BrinkSleepStore.snapshot(context)
        BrinkSleepStore.startMinutes(context, 30)
        assertFalse(BrinkSleepStore.update(context, old.generation) { PocketCastsSleepTimerPolicy.finish(it, 10, "episode") })
        assertEquals(BrinkSleepMode.Time, BrinkSleepStore.snapshot(context).mode)
    }
    @Test fun explicitMarkPlayedThenNativeRemovalConsumesAnEpisodeEndOnlyOnce() {
        val fake = FakePlayer()
        BrinkSleepStore.startEpisodes(context, 2)
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++; fake.playing = false }).also { it.reload() }
        controller!!.onTransition("two", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) // Accepted Mark played before engine edit.
        fake.id = "two"
        controller!!.onTransition("two", Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        assertEquals(1, BrinkSleepStore.snapshot(context).remainingCount)
        assertEquals(0, fake.pauses)
        controller!!.onEnded()
        assertEquals(1, fake.pauses)
    }
    @Test fun manualNextKeepsEpisodeTimerCountAndFinishingLastPausesOnce() {
        val fake = FakePlayer()
        BrinkSleepStore.startEpisodes(context, 1)
        controller = BrinkSleepTimerController(context, fake.player, scope, pauseForSleep = { fake.pauses++; fake.playing = false }).also { it.reload() }
        fake.id = "two"
        controller!!.onTransition("two", Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertEquals(0, fake.pauses)
        controller!!.onTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        controller!!.onTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertEquals(1, fake.pauses)
    }

}
