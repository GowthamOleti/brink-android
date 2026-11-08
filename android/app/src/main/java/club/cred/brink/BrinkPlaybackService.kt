package club.cred.brink

import kotlinx.coroutines.*
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.ForwardingPlayer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import club.cred.brink.thirdparty.BrinkAudioRenderersFactory
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Player access stays on main. Catalog decoding and ordered durable checkpoints never run there. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BrinkPlaybackService : MediaSessionService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var engine: ExoPlayer? = null
    private var sleepTimer: BrinkSleepTimerController? = null
    private var headphoneControls: BrinkHeadphoneControls? = null
    private val playbackSettings by lazy { BrinkPlaybackSettingsStore(this) }
    private var appliedTrimMode: BrinkTrimMode? = null
    private var sleepStopSerial = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val preferences by lazy { BrinkStorage.preferences(this, "brink-native") }
    private val progressPreferences by lazy { BrinkStorage.preferences(this, "brink-progress") }
    private val persistence by lazy { BrinkPlaybackPersistence(this) }
    private val renderers by lazy { BrinkAudioRenderersFactory(this) }
    private var persistenceReady = false
    @Volatile private var closing = false
    private var lastId = ""
    private var lastPosition = 0L
    private var lastDuration = 0L
    private var lastTick = SystemClock.elapsedRealtime()
    private var wasPlaying = false
    private var lastQueue: List<String> = emptyList()
    private var protectedDownloadIds: Set<String> = emptySet()
    private fun publishDownloadProtection() {
        val player = engine ?: return
        val ids = (player.currentMediaItemIndex.coerceAtLeast(0) until player.mediaItemCount)
            .map { player.getMediaItemAt(it).mediaId }.filter { it.isNotBlank() }.toSet()
        BrinkDownloadPlaybackProtection.update(ids)
        if (ids != protectedDownloadIds) {
            protectedDownloadIds = ids
            BrinkPersistenceExecutor.submit { BrinkDownloadAutomation.requestRun(this) }
        }
    }
    private var timelineSerial = 0L
    private var transitionSerial = 0L
    private var playIntentSerial = 0L
    private var playRequestedAt = 0L
    private var seekIntentSerial = 0L
    private var advancing = false
    private var explicitlyCleared = false
    @Volatile private var showStore: BrinkShowPreferencesStore? = null
    private var showSettings: Map<String, BrinkShowPreferences> = emptyMap()
    private var showLoadSerial = 0L
    private var pauseAt = 0L
    private var pausedId: String? = null
    private var pauseSeekSerial = -1L
    private var outroAppliedId: String? = null
    private val showReload = Runnable { if (!closing) reloadShowPreferences() }
    private fun scheduleShowReload() {
        if (closing) return
        // Restore can change many show keys in one transaction; decode its snapshot once.
        handler.removeCallbacks(showReload)
        handler.post(showReload)
    }
    private val showRestoreListener: () -> Unit = { sleepTimer?.onLibraryRestored(); scheduleShowReload() }
    private val showPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> scheduleShowReload() }
    private fun reloadShowPreferences() {
        val token = ++showLoadSerial
        val epoch = BrinkStorage.restoreEpoch()
        BrinkPersistenceExecutor.submit {
            val store = showStore ?: BrinkShowPreferencesStore(this).also {
                showStore = it
                it.preferences.registerOnSharedPreferenceChangeListener(showPreferenceListener)
            }
            store.snapshot()
        }.whenComplete { loaded, failure -> handler.post {
            if (closing) showStore?.preferences?.unregisterOnSharedPreferenceChangeListener(showPreferenceListener)
            if (!closing && token == showLoadSerial && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring) {
                if (failure != null) logFailure(failure) else { showSettings = loaded; applyEffects() }
            }
        } }
    }
    private fun currentShowSettings(): BrinkShowPreferences =
        showSettings[engine?.currentMediaItem?.mediaMetadata?.extras?.getString("brink.showId")] ?: BrinkShowPreferences()
    private fun checkOutro() {
        val player = engine ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (closing || advancing || BrinkStorage.restoring || !persistenceReady || !player.isPlaying || id == outroAppliedId) return
        if (BrinkShowPlaybackPolicy.reachesOutro(player.currentPosition, player.duration, currentShowSettings().skipOutroSeconds)) {
            outroAppliedId = id
            // Let Media3 perform its normal ended/automatic transition so completion and queue
            // publication still go through the existing ordered persistence transition.
            player.seekTo(player.duration)
        }
    }
    private val ticker = object : Runnable {
        override fun run() { checkOutro(); checkpoint(); handler.postDelayed(this, 2_000) }
    }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "sleepTimer", "sleepSettings", "sleepUntil" -> sleepTimer?.reload()
            "skipSilence", "trimMode", "volumeBoost", "speed" -> applyEffects()
        }
    }
    private val progressListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "revision" && !closing) observe(persistence.refreshProgress())
    }
    private fun checkpoint() {
        val player = engine ?: return
        if (closing || advancing) return
        val now = SystemClock.elapsedRealtime()
        if (BrinkStorage.restoring || !persistenceReady) {
            lastId = ""; wasPlaying = false; lastTick = now; explicitlyCleared = false
            return
        }
        val id = player.currentMediaItem?.mediaId.orEmpty()
        if (id.isEmpty() && lastId.isEmpty() && !explicitlyCleared) return
        val position = player.currentPosition.coerceAtLeast(0)
        val queue = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
            .map { player.getMediaItemAt(it).mediaId }.distinct().filter { it != id }
        if (!wasPlaying && !player.isPlaying && id == lastId && position == lastPosition && queue == lastQueue && !explicitlyCleared) return
        val update = if (lastId.isNotEmpty() && (wasPlaying || player.isPlaying || lastPosition != position)) {
            PlaybackProgressUpdate(lastId, if (id == lastId) position else lastPosition,
                if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0)
        } else null
        observe(persistence.checkpoint(BrinkStorage.restoreEpoch(), update,
            PlaybackSnapshot(id.takeIf { it.isNotEmpty() }, queue, position)))
        explicitlyCleared = false
        lastId = id; lastQueue = queue; lastPosition = position
        lastDuration = player.duration.coerceAtLeast(0); lastTick = now; wasPlaying = player.isPlaying
    }
    private suspend fun restoreSession(player: ExoPlayer) {
        val owner = timelineSerial
        val restored = persistence.restorePlan().awaitResult()
        if (restored != null && owner == timelineSerial && player.currentMediaItem == null &&
            restored.restoreEpoch == BrinkStorage.restoreEpoch() &&
            restored.revision.playback == BrinkStorage.playbackRevision().playback &&
            restored.revision.progress == BrinkStorage.playbackRevision().progress && !BrinkStorage.restoring && !closing) {
            player.setMediaItems(restored.items, 0, restored.positionMs)
        }
    }
    private fun effectivePlaybackSettings(): BrinkPlaybackSettings = BrinkPlaybackSettingsPolicy.effective(currentShowSettings(), playbackSettings.snapshot())
    private fun applyEffects() {
        val player = engine ?: return
        val effective = effectivePlaybackSettings()
        if (appliedTrimMode != effective.trimMode && player.skipSilenceEnabled) player.skipSilenceEnabled = false
        renderers.setTrimMode(effective.trimMode)
        player.skipSilenceEnabled = effective.skipSilence
        appliedTrimMode = effective.trimMode
        player.setPlaybackSpeed(effective.speed)
        renderers.setBoostEnabled(effective.volumeBoost)
    }
    private fun headphone(action: BrinkHeadphoneAction) {
        if (action != BrinkHeadphoneAction.AddBookmark) seekIntentSerial++
        headphoneControls?.handle(action)
    }
    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(BrinkMediaSourceResolver.factory(this))
            .setLoadControl(brinkPlaybackLoadControl(BrinkDeviceProfile.from(this).constrained))
            .build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            setPlaybackSpeed(preferences.getFloat("speed", 1f))
        }
        engine = player
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun play() {
                if (!player.isPlaying) playRequestedAt = SystemClock.elapsedRealtime()
                playIntentSerial++
                sleepTimer?.onPlay()
                player.currentMediaItem?.mediaId?.let { id ->
                    if (player.playbackState == Player.STATE_ENDED || persistence.isCompleted(id)) {
                        observe(persistence.replay(BrinkStorage.restoreEpoch(), id))
                        player.seekTo(0)
                        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) player.prepare()
                    }
                }
                if (pausedId == player.currentMediaItem?.mediaId && pauseSeekSerial == seekIntentSerial && pauseAt > 0) {
                    val position = BrinkShowPlaybackPolicy.resumePosition(player.currentPosition,
                        SystemClock.elapsedRealtime() - pauseAt, currentShowSettings().resumeRewind)
                    if (position != player.currentPosition) player.seekTo(position)
                }
                pauseAt = 0; pausedId = null
                super.play()
            }
            override fun pause() {
                playRequestedAt = 0
                playIntentSerial++
                if (player.playWhenReady) { pauseAt = SystemClock.elapsedRealtime(); pausedId = player.currentMediaItem?.mediaId; pauseSeekSerial = seekIntentSerial }
                super.pause()
            }
            override fun getSeekBackIncrement(): Long = effectivePlaybackSettings().skipBackSeconds * 1000L
            override fun getSeekForwardIncrement(): Long = effectivePlaybackSettings().skipForwardSeconds * 1000L
            override fun seekBack() { seekTo((player.currentPosition - seekBackIncrement).coerceAtLeast(0)) }
            override fun seekForward() {
                val target = player.currentPosition.coerceAtLeast(0) + seekForwardIncrement
                seekTo(if (player.duration >= 0) target.coerceAtMost(player.duration) else target)
            }
            override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon().apply {
                if (player.currentMediaItem != null) addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }.build()
            override fun isCommandAvailable(command: Int): Boolean = command in availableCommands
            override fun seekToNext() { headphone(playbackSettings.snapshot().headphoneNext) }
            override fun seekToNextMediaItem() { headphone(playbackSettings.snapshot().headphoneNext) }
            override fun seekToPrevious() { headphone(playbackSettings.snapshot().headphonePrevious) }
            override fun seekToPreviousMediaItem() { headphone(playbackSettings.snapshot().headphonePrevious) }
            override fun seekTo(positionMs: Long) { seekIntentSerial++; super.seekTo(positionMs) }
            override fun seekTo(mediaItemIndex: Int, positionMs: Long) { seekIntentSerial++; super.seekTo(mediaItemIndex, positionMs) }
            override fun clearMediaItems() {
                // Even clearing an already empty player revokes ownership of a pending startup plan.
                timelineSerial++; explicitlyCleared = true
                super.clearMediaItems()
                checkpoint()
            }
        }
        headphoneControls = BrinkHeadphoneControls(this, player, { playbackSettings.snapshot() },
            { effectivePlaybackSettings().let { it.skipBackSeconds to it.skipForwardSeconds } }, serviceScope)
        session = MediaSession.Builder(this, sessionPlayer).build()
        sleepTimer = BrinkSleepTimerController(this, player, serviceScope, pauseForSleep = {
            sleepStopSerial++
            sessionPlayer.pause()
        }).also { it.reload() }
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { timelineSerial++; publishDownloadProtection() }
            override fun onEvents(player: Player, events: Player.Events) {
                if (!persistenceReady && !BrinkStorage.restoring && player.currentMediaItem != null) persistenceReady = true
                checkpoint()
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                publishDownloadProtection()
                sleepTimer?.onTransition(mediaItem?.mediaId, reason)
                val token = ++transitionSerial
                outroAppliedId = null; pauseAt = 0; pausedId = null
                applyEffects()
                if (BrinkStorage.restoring || !persistenceReady || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    advancing = false
                    return
                }
                val now = SystemClock.elapsedRealtime()
                val previous = lastId
                val previousDuration = lastDuration
                val elapsed = if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0
                val id = mediaItem?.mediaId
                val queue = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                    .map { player.getMediaItemAt(it).mediaId }.distinct().filter { it != id }
                val library = BrinkStorage.restoreEpoch()
                val playIntent = playIntentSerial
                val seekIntent = seekIntentSerial
                val sleepSerial = sleepStopSerial
                val resume = player.playWhenReady
                // Resolve a saved resume before emitting audio from the next item. The database
                // may be busy, but the UI and all transport controls remain responsive.
                advancing = true
                player.pause()
                lastId = ""; wasPlaying = false; lastTick = now
                persistence.advance(library, previous, previousDuration, elapsed, id, queue).whenComplete { position, failure ->
                    handler.post {
                        if (closing || token != transitionSerial) return@post
                        advancing = false
                        if (failure != null) logFailure(failure)
                        if (position != null && player.currentMediaItem?.mediaId == id &&
                            library == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring) {
                            if (seekIntent == seekIntentSerial) player.seekTo(BrinkShowPlaybackPolicy.initialPosition(position, currentShowSettings().skipIntroSeconds))
                            if (resume && playIntent == playIntentSerial && sleepSerial == sleepStopSerial) player.play()
                            checkpoint()
                        }
                    }
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) sleepTimer?.onEnded()
                if (!closing && !BrinkStorage.restoring && persistenceReady && playbackState == Player.STATE_ENDED) {
                    player.currentMediaItem?.mediaId?.let { id ->
                        observe(persistence.complete(BrinkStorage.restoreEpoch(), id, player.currentPosition.coerceAtLeast(0)))
                    }
                }
            }
        })
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioPositionAdvancing(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                if (playRequestedAt > 0) {
                    if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.d("BrinkPlaybackStart",
                        "request_to_audio_ms=${SystemClock.elapsedRealtime() - playRequestedAt}")
                    playRequestedAt = 0
                }
            }
            override fun onAudioSessionIdChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSessionId: Int) {
                renderers.onAudioSessionIdChanged(audioSessionId)
                applyEffects()
            }
        })
        serviceScope.launch {
            try { restoreSession(player); persistenceReady = true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { logFailure(failure) }
        }
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        progressPreferences.registerOnSharedPreferenceChangeListener(progressListener)
        BrinkShowPreferencesEvents.addRestoreListener(showRestoreListener)
        reloadShowPreferences()
        applyEffects(); handler.post(ticker)
    }
    private fun observe(future: CompletableFuture<*>) {
        future.whenComplete { _, failure -> if (failure != null) logFailure(failure) }
    }
    private fun logFailure(failure: Throwable) {
        android.util.Log.e("BrinkPlayback", "Playback persistence failed; previous committed state retained", failure)
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.isTrusted || controllerInfo.packageName == packageName }
    override fun onDestroy() {
        checkpoint()
        closing = true
        sleepTimer?.close(); sleepTimer = null
        headphoneControls?.release(); headphoneControls = null
        BrinkShowPreferencesEvents.removeRestoreListener(showRestoreListener)
        serviceScope.cancel()
        handler.removeCallbacksAndMessages(null)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        progressPreferences.unregisterOnSharedPreferenceChangeListener(progressListener)
        showStore?.preferences?.unregisterOnSharedPreferenceChangeListener(showPreferenceListener)
        session?.run { player.release(); release() }
        session = null; engine = null
        BrinkDownloadPlaybackProtection.update(emptySet())
        renderers.release()
        persistence.closeAfterDrain()
        super.onDestroy()
    }
}

/** Cancelling the service abandons applying a plan, without cancelling already queued durable writes. */
private suspend fun <T> CompletableFuture<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    whenComplete { value, failure ->
        if (continuation.isActive) {
            if (failure != null) continuation.resumeWithException(failure) else continuation.resume(value)
        }
    }
}
