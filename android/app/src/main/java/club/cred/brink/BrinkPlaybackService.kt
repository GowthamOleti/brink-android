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
import androidx.media3.session.MediaLibraryService
import club.cred.brink.thirdparty.BrinkAudioRenderersFactory
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val PERIODIC_CHECKPOINT_INTERVAL_MS = 10_000L

/** Player access stays on main. Catalog decoding and ordered durable checkpoints never run there. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BrinkPlaybackService : MediaLibraryService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaLibrarySession? = null
    private var libraryCallback: BrinkAutoLibraryCallback? = null
    /** The session's player: Media3 CastPlayer over [localEngine], or the local player when Cast is unavailable. */
    private var engine: Player? = null
    private var localEngine: ExoPlayer? = null
    private var sleepTimer: BrinkSleepTimerController? = null
    private var headphoneControls: BrinkHeadphoneControls? = null
    private var releaseOutputSuggestions: (() -> Unit)? = null
    private val playbackSettings by lazy { BrinkPlaybackSettingsStore(this) }
    private var cachedPlaybackSettings: BrinkPlaybackSettings? = null
    private var cachedLiked: Set<String>? = null
    private fun currentPlaybackSettings(): BrinkPlaybackSettings =
        cachedPlaybackSettings ?: playbackSettings.snapshot().also { cachedPlaybackSettings = it }
    private fun currentLiked(): Set<String> =
        cachedLiked ?: BrinkStorage.stringSet(this, "brink-native", "liked").also { cachedLiked = it }
    private var appliedTrimMode: BrinkTrimMode? = null
    private var sleepStopSerial = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val preferences by lazy { BrinkStorage.preferences(this, "brink-native") }
    private val progressPreferences by lazy { BrinkStorage.preferences(this, "brink-progress") }
    private val persistence by lazy { BrinkPlaybackPersistence(this) }
    private val renderers by lazy { BrinkAudioRenderersFactory(this) }
    private val downloadSources = lazy { BrinkDownloads(applicationContext) }
    private val playbackItems by lazy { BrinkPlaybackMediaItems(this, downloadSources) }
    private var persistenceReady = false
    private var preferencesAttached = false
    private val playbackInitialized = CompletableDeferred<Boolean>()
    @Volatile private var closing = false
    private val sourceKinds = BrinkPlaybackSourceKinds()
    /** Main thread. Re-applied when the item changes or its source opens (a preloaded next item opens early). */
    private fun applyWakeMode() {
        if (closing) return
        val local = localEngine ?: return
        local.setWakeMode(sourceKinds.wakeMode(local.currentMediaItem?.mediaId))
    }
    private var lastId = ""
    private var lastPosition = 0L
    private var lastDuration = 0L
    private var lastTick = SystemClock.elapsedRealtime()
    private var lastPeriodicCheckpointAt = 0L
    private var wasPlaying = false
    private var lastQueue: List<String> = emptyList()
    private var queueTimeline = -1L
    private var queueIndex = -1
    private var checkpointQueue: List<String> = emptyList()
    private var submittedCheckpointEpoch = -1L
    private var submittedCheckpointTimeline: PlaybackSnapshot? = null
    private var protectedDownloadIds: Set<String> = emptySet()
    private val notifyBrowsers = Runnable { if (!closing) session?.let { libraryCallback?.notifyChanged(it, playbackOnly = true) } }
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
    @Volatile private var timelineSerial = 0L
    @Volatile private var transitionSerial = 0L
    /** The item whose loaded position has not been checked against its real length yet. */
    private var resumeClampId: String? = null
    /**
     * A saved place at or past this file's real end (a position synced from a longer copy) used to seek to the end, which
     * marked the episode played and skipped it unheard (iPhone 12-12). Once the length is known, it starts 30 s before the end.
     */
    private fun clampResumeAtEnd(player: Player): Boolean {
        val id = player.currentMediaItem?.mediaId ?: return false
        if (resumeClampId != id) return false
        val duration = player.duration
        if (duration == androidx.media3.common.C.TIME_UNSET || duration <= 0) return false
        resumeClampId = null
        val target = BrinkPlaybackActionPolicy.clampResume(player.currentPosition, duration) ?: return false
        player.seekTo(target)
        return true
    }
    @Volatile private var playIntentSerial = 0L
    private var playRequestedAt = 0L
    @Volatile private var seekIntentSerial = 0L
    @Volatile private var advancing = false
    private var explicitlyCleared = false
    @Volatile private var showStore: BrinkShowPreferencesStore? = null
    private var showSettings: Map<String, BrinkShowPreferences> = emptyMap()
    private var showLoadSerial = 0L
    private var pauseAt = 0L
    private var pausedId: String? = null
    private var pauseSeekSerial = -1L
    private var outroAppliedId: String? = null
    private var lastUnfinishedSwitchId: String? = null
    // Mark as Played window: listening heard inside it, per episode. Seeks never count, so the
    // interval that contains a seek is dropped.
    private var completionWindowSeconds: Int? = null
    private var windowId: String? = null
    private var windowListenedMs = 0L
    private var windowTickAt = 0L
    private var windowSeekSerial = 0L
    /** Marked played from inside the window while still playing; resuming it must not restart from zero. */
    private var windowCompletedId: String? = null
    private var alwaysFocus: BrinkAlwaysPlayFocus? = null
    private var statsRecorder: BrinkListeningStatsRecorder? = null
    private var appliedFocusMode: BrinkPlayOverNotifications? = null
    private var pauseRecord: BrinkPauseRecord? = null
    private var pauseRecordLoaded = false
    private var autoPlayJob: Job? = null
    private var publisherFallbackJob: Job? = null
    private var publisherAudioModeJob: Job? = null
    private var cacheRequestedId: String? = null
    private val wholeEpisodeCacheStart = Runnable(::requestWholeEpisodeCache)
    private var mediaButtonsKey: String? = null
    @Volatile private var showLockScreenArtwork = true
    @Volatile private var legacyBluetoothDetails = false
    private var chapterSkipId: String? = null
    private var chapterSkips: Set<Long> = emptySet()
    private var chapterSkipTimeline: BrinkChapterTimeline? = null
    private var chapterSkipJob: Job? = null
    private var chapterSkipSerial = 0L
    private val chapterSkipPreferences by lazy { BrinkStorage.preferences(this, BrinkChapterSkipStore.FAMILY) }
    private val chapterSkipListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        handler.post {
            if (!closing && (key == null || chapterSkipId?.let(BrinkChapterSkipStore::keyFor) == key)) {
                loadChapterSkips(force = true)
            }
        }
    }
    private val chapterSkipTick = object : Runnable {
        override fun run() {
            val player = engine ?: return
            var timeline = chapterSkipTimeline ?: return
            // Duration is often unknown at transition time; rebuild once it is, so a final chapter can be skipped.
            if (timeline.durationMs == null && player.duration > 0) {
                timeline = BrinkChapterTimeline(timeline.chapters, player.duration); chapterSkipTimeline = timeline
            }
            if (closing || chapterSkips.isEmpty() || player.currentMediaItem?.mediaId != chapterSkipId) return
            if (player.isPlaying && !advancing) BrinkChapterSkipPolicy.target(timeline, chapterSkips, player.currentPosition)?.let { target ->
                val end = player.duration.takeIf { it > 0 }
                player.seekTo(if (end != null) target.coerceAtMost(end) else target)
            }
            // Sleep until just before the next skipped chapter boundary rather than polling every 300 ms.
            if (player.isPlaying) {
                val wait = BrinkChapterSkipPolicy.untilNext(timeline, chapterSkips, player.currentPosition) ?: return
                val speed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1f
                handler.postDelayed(this, ((wait / speed).toLong() - 150L).coerceIn(200L, 5_000L))
            }
        }
    }
    /** Chapters load only for episodes with deselected chapters, off the main thread. */
    private fun loadChapterSkips(force: Boolean = false) {
        val id = engine?.currentMediaItem?.mediaId
        if (!force && id == chapterSkipId) return
        val token = ++chapterSkipSerial
        handler.removeCallbacks(chapterSkipTick)
        chapterSkipJob?.cancel()
        chapterSkipId = id; chapterSkips = emptySet(); chapterSkipTimeline = null
        if (id == null || closing) return
        chapterSkipJob = serviceScope.launch {
            try {
                val app = this@BrinkPlaybackService
                val skipped = BrinkPersistenceExecutor.submit { BrinkChapterSkipStore.read(app, id) }.awaitResult()
                if (skipped.isEmpty() || token != chapterSkipSerial) return@launch
                val chapters = withContext(Dispatchers.IO) { BrinkCatalogStore.episode(app, id)?.let { BrinkRepository(app).chapters(it) } }.orEmpty()
                val player = engine ?: return@launch
                if (token != chapterSkipSerial || closing || player.currentMediaItem?.mediaId != id) return@launch
                val duration = player.duration.takeIf { it > 0 } ?: 0L
                chapterSkips = skipped; chapterSkipTimeline = BrinkChapterTimeline(chapters, duration)
                handler.removeCallbacks(chapterSkipTick); handler.post(chapterSkipTick)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { android.util.Log.w("BrinkPlayback", "Chapter choices unavailable for this episode", failure) }
        }
    }
    // Publisher-marked ads skipped automatically (Settings, Playback). As with the manual jump in the Chapters sheet,
    // only the parser's inline chapters for this exact transport count, once the real duration matches the feed's.
    private class PublisherAdSource(val id: String, val audio: String, val chapters: List<Chapter>, val declaredMs: Long)
    private val resolvedDownloads = linkedMapOf<String, OfflineDownload>()
    private val skippedBreaks = mutableListOf<BrinkAdSpan>()
    private var repeatedAdAuto: BrinkPublisherAdAutoSkip? = null
    private var repeatRecord: club.cred.brink.thirdparty.glasscast.AdPrints.Record? = null
    private var repeatJob: Job? = null
    private var repeatCopy: OfflineDownload? = null

    private fun resolvedDownload(id: String, copy: OfflineDownload?) {
        if (closing) return
        if (copy == null) resolvedDownloads.remove(id) else {
            if (resolvedDownloads.size >= 64) resolvedDownloads.remove(resolvedDownloads.keys.first())
            resolvedDownloads[id] = copy
        }
        if (id == publisherAdId) observeRepeatedAds()
    }

    private fun observeRepeatedAds() {
        val copy = resolvedDownloads[publisherAdId]?.takeIf { BrinkPlusAccess.unlocked.value && currentPlaybackSettings().skipRepeatedAds }
        if (copy == repeatCopy) return
        repeatJob?.cancel()
        repeatCopy = copy
        repeatRecord = null
        repeatedAdAuto = null
        if (copy == null || closing) return
        repeatJob = serviceScope.launch {
            val store = BrinkAdPrints.get(applicationContext)
            val key = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { BrinkAdPrints.key(copy) }
            if (key !in store.results.value) BrinkAdPrintWorker.schedule(applicationContext, copy.episodeId)
            store.results.collect { records ->
                val record = records[key]
                if (repeatCopy == copy && record?.ads != repeatRecord?.ads) {
                    repeatRecord = record
                    repeatedAdAuto = null
                    armPublisherAds()
                }
            }
        }
    }

    private var publisherAdId: String? = null
    private var publisherAdSource: PublisherAdSource? = null
    private var publisherAdAuto: BrinkPublisherAdAutoSkip? = null
    private var publisherAdJob: Job? = null
    private var publisherAdSerial = 0L
    private val publisherAdTick = Runnable { checkPublisherAd() }
    private fun loadPublisherAds(force: Boolean = false) {
        val id = engine?.currentMediaItem?.mediaId
        if (!force && id == publisherAdId) return
        val token = ++publisherAdSerial
        handler.removeCallbacks(publisherAdTick)
        publisherAdJob?.cancel()
        if (id != publisherAdId) skippedBreaks.clear()
        publisherAdId = id; publisherAdSource = null; publisherAdAuto = null
        observeRepeatedAds()
        val settings = currentPlaybackSettings()
        if (id == null || closing || !BrinkPlusAccess.unlocked.value || (!settings.skipPublisherAds && !settings.skipRepeatedAds)) return
        publisherAdJob = serviceScope.launch {
            try {
                val app = this@BrinkPlaybackService
                val episode = withContext(Dispatchers.IO) {
                    if (settings.skipPublisherAds) BrinkCatalogStore.episode(app, id)
                    else BrinkCatalogStore.preview(app, id)
                } ?: return@launch
                if (token != publisherAdSerial || closing || (!settings.skipRepeatedAds && episode.chapters.none { BrinkPublisherAdPolicy.marked(it.title) })) return@launch
                publisherAdSource = PublisherAdSource(id, episode.audio, if (settings.skipPublisherAds) episode.chapters else emptyList(),
                    episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000)
                armPublisherAds()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { android.util.Log.w("BrinkPlayback", "Ad chapters unavailable for this episode", failure) }
        }
    }
    private fun armPublisherAds() {
        handler.removeCallbacks(publisherAdTick)
        if (publisherAdSource != null && engine?.isPlaying == true && !closing) handler.post(publisherAdTick)
    }
    /** Sleeps until the next eligible publisher or fingerprint match is near. */
    private fun checkPublisherAd() {
        if (!BrinkPlusAccess.unlocked.value) return
        val player = engine ?: return
        val source = publisherAdSource ?: return
        val item = player.currentMediaItem
        if (closing || !player.isPlaying || item?.mediaId != source.id) return
        // A publisher video or another alternate transport has its own timing; local files are not feed audio.
        val uri = item.localConfiguration?.uri?.toString()
            ?.takeIf { it == source.audio && (it.startsWith("https://") || it.startsWith("http://")) } ?: return
        val auto = publisherAdAuto ?: run {
            val duration = player.duration
            // Duration is often unknown right after a transition.
            if (duration <= 0) { handler.postDelayed(publisherAdTick, 1_000); return }
            BrinkPublisherAdAutoSkip(BrinkPublisherAdPolicy.spans(source.chapters, duration, source.declaredMs), skippedBreaks).also { publisherAdAuto = it }
        }
        val detected = if (repeatRecord != null && repeatCopy?.episodeId == source.id)
            repeatedAdAuto ?: BrinkPublisherAdAutoSkip(BrinkAdPrints.spans(repeatRecord, player.duration), skippedBreaks).also { repeatedAdAuto = it }
        else null
        if (auto.isEmpty && detected == null) return
        val cleared = if (chapterSkipId == source.id) chapterSkips else emptySet()
        if (!advancing && !BrinkStorage.restoring && persistenceReady && player.isCurrentMediaItemSeekable &&
            player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL &&
            sleepTimer?.blocksChapterJump() != true) {
            val position = player.currentPosition
            val publisher = auto.take(position, cleared)
            (publisher ?: detected?.take(position, cleared))?.let { span ->
                val epoch = BrinkStorage.restoreEpoch(); val transition = transitionSerial
                statsRecorder?.markAutoSkip(span.end)
                seekIntentSerial++
                player.seekTo(span.end)
                // iPhone "Play a Sound When Skipping": a short tone so a skipped ad never feels like a glitch.
                if (currentPlaybackSettings().adSkipChime) BrinkBookmarkChime.play()
                val receipt = publisherAdUndo.offer(publisherAdReceiptKey(epoch, transition, source.id, uri),
                    seekIntentSerial, position, span.end, SystemClock.elapsedRealtime(), BrinkAssistiveTiming.undoWindowMs(this@BrinkPlaybackService, 10_000))
                announcePublisherAdSkip(source.id, receipt, publisher == null)
            }
        }
        val wait = listOfNotNull(auto.untilNext(player.currentPosition, cleared),
            detected?.untilNext(player.currentPosition, cleared)).minOrNull() ?: return
        val speed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1f
        handler.postDelayed(publisherAdTick, ((wait / speed).toLong() - 200).coerceIn(250L, 5_000L))
    }
    /** Brink's own screens offer Undo. Cars, watches and the media notification are not told. */
    private fun announcePublisherAdSkip(id: String, receipt: String, detected: Boolean) {
        val session = session ?: return
        val args = BrinkPublisherAdCommands.args(id, null, receipt).apply { putBoolean("detected", detected) }
        for (controller in session.connectedControllers) {
            if (controller.packageName == packageName && !session.isMediaNotificationController(controller))
                session.sendCustomCommand(controller, BrinkPublisherAdCommands.skipped, args)
        }
    }
    private val showReload = Runnable { if (!closing) reloadShowPreferences() }
    private fun scheduleShowReload() {
        if (closing) return
        // Restore can change many show keys in one transaction; decode its snapshot once.
        handler.removeCallbacks(showReload)
        handler.post(showReload)
    }
    private val showRestoreListener: () -> Unit = {
        cachedPlaybackSettings = null; cachedLiked = null
        sleepTimer?.onLibraryRestored(); scheduleShowReload()
    }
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
            statsRecorder?.markAutoSkip(player.duration); player.seekTo(player.duration)
        }
    }
    /** iPhone Mark as Played window: once listening reaches it, the episode is marked played and keeps playing. */
    private fun checkCompletionWindow() {
        val player = engine ?: return
        val id = player.currentMediaItem?.mediaId
        if (id == null || closing || advancing || BrinkStorage.restoring || !persistenceReady) { windowTickAt = 0; return }
        if (id != windowId) { windowId = id; windowListenedMs = 0; windowTickAt = 0 }
        if (id == windowCompletedId) return
        val now = SystemClock.elapsedRealtime()
        val window = completionWindowSeconds ?: currentPlaybackSettings().completionWindowSeconds.also { completionWindowSeconds = it }
        val position = player.currentPosition; val duration = player.duration
        val inside = player.isPlaying && duration != C.TIME_UNSET && BrinkCompletionWindow.inWindow(position, duration, window)
        if (!inside || windowSeekSerial != seekIntentSerial) {
            windowSeekSerial = seekIntentSerial
            windowTickAt = if (inside) now else 0
            return
        }
        if (windowTickAt > 0) {
            val speed = player.playbackParameters.speed.takeIf { it.isFinite() && it > 0 } ?: 1f
            windowListenedMs += ((now - windowTickAt).coerceIn(0, 5_000) * speed).toLong()
        }
        windowTickAt = now
        if (!BrinkCompletionWindow.reached(position, duration, windowListenedMs, window)) return
        windowCompletedId = id
        if (!persistence.isCompleted(id)) observe(persistence.complete(BrinkStorage.restoreEpoch(), id, position.coerceAtLeast(0)))
    }
    private val ticker = object : Runnable {
        // Runs every 2s only while playing. The tick after a pause still runs once, then stops;
        // pause, seek, queue and transition checkpoints come from onEvents and explicit calls.
        override fun run() {
            val playing = engine?.isPlaying == true
            val now = SystemClock.elapsedRealtime()
            engine?.takeIf { playing && currentPlaybackSettings().autoBookmarks }?.let {
                captures.tick(it.currentMediaItem?.mediaId, it.currentPosition)
            }
            checkOutro(); checkCompletionWindow()
            if (!playing || now - lastPeriodicCheckpointAt >= PERIODIC_CHECKPOINT_INTERVAL_MS) checkpoint()
            if (playing) handler.postDelayed(this, 2_000)
        }
    }
    private val flipPause by lazy { BrinkFlipPause(this) { engine?.takeIf { it.isPlaying }?.pause() } }
    private val captures by lazy { BrinkMomentCapture(this, serviceScope) }
    private fun syncListeningTools() {
        val player = engine
        val settings = currentPlaybackSettings()
        flipPause.watch(settings.flipToPause && player?.isPlaying == true && player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL)
        when {
            !settings.autoBookmarks || player?.currentMediaItem == null -> captures.prepare(null)
            player.isPlaying -> captures.prepare(player.currentMediaItem?.mediaId)
            else -> captures.pause()
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "liked") cachedLiked = null
        if (key != "liked") cachedPlaybackSettings = null
        when (key) {
            "sleepTimer", "sleepSettings", "sleepUntil" -> sleepTimer?.reload()
            "skipSilence", "trimMode", "volumeBoost", "speed", "playOverNotifications", "prioritizeSeekAccuracy" -> applyEffects()
            "autoBookmarks", "flipToPause" -> syncListeningTools()
            "cacheWholeEpisode" -> scheduleWholeEpisodeCache()
            "mediaActionsVisible", "mediaActions", "skipButtonsInNotification", "liked", "skipBackSeconds", "skipForwardSeconds" -> refreshMediaButtons()
            "lockScreenArtwork" -> applyEffects()
            "videoAsAudio" -> {
                applyEffects()
                updatePublisherAudioMode()
            }
            "skipPublisherAds", "skipRepeatedAds" -> loadPublisherAds(force = true)
            "lockScreenScrub" -> session?.let { libraryCallback?.refreshNotificationCommands(it) }
            "legacyBluetooth" -> applyEffects()
            "completionWindowSeconds" -> completionWindowSeconds = null
            "hideNotificationOnPause" -> triggerNotificationUpdate()
            "followed" -> scheduleAutoQueueDrain()
        }
    }
    private val progressListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "completed" && !closing) scheduleAutoQueueDrain()
    }
    /** Resolve history on IO, then atomically edit only the pending timeline on the service looper. */
    private fun restoreQueueHistory(args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        val named = args.getBoolean("named")
        val mix = args.getStringArrayList("commute")
        val id = args.getString("entry").orEmpty()
        val generation = args.getString("generation").orEmpty()
        val epoch = args.getLong("epoch", -1)
        val action = BrinkQueueHistoryAction.entries.firstOrNull { it.name == args.getString("action") }
        if (action == null || (named && (action != BrinkQueueHistoryAction.Replace || advancing || autoQueueApplying)) || id.length !in 1..100 || generation.length !in 1..100 || closing || !persistenceReady || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) {
            result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)); return result
        }
        val player = engine ?: run { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)); return result }
        val serial = timelineSerial
        val intent = playIntentSerial
        val request = libraryCallback?.generation
        val historySerial = BrinkQueueHistoryStore.invalidationSerial()
        val coldRevision = BrinkStorage.playbackRevision().playback
        val current = player.currentMediaItem?.mediaId
        fun stillCurrent() = !closing && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
            timelineSerial == serial && player.currentMediaItem?.mediaId == current && playIntentSerial == intent &&
            libraryCallback?.generation == request && BrinkQueueHistoryStore.invalidationSerial() == historySerial &&
            (current != null || BrinkStorage.playbackRevision().playback == coldRevision)
        val livePending = if (current == null) null else (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        serviceScope.launch {
            try {
                val app = this@BrinkPlaybackService
                val (savedIds, before) = withContext(Dispatchers.IO) {
                    val outgoing = livePending ?: BrinkPlaybackStore(app).snapshot().queue
                    val saved = when {
                        mix != null -> {
                            require(named && id == BrinkNamedQueues.COMMUTE)
                            BrinkNamedQueues.validateMix(mix, current, outgoing)
                            check(BrinkNamedQueues.parkedBeforeMix(app).none { it in mix })
                            mix
                        }
                        named -> BrinkNamedQueues.read(app, generation, id)
                        else -> BrinkQueueHistoryStore.load(app, id, generation)?.pendingIds ?: error("Queue history is no longer available")
                    }
                    saved to outgoing
                }
                val addMissing = action == BrinkQueueHistoryAction.AddMissing
                val candidates = BrinkQueueHistoryPolicy.missing(savedIds, if (addMissing) before else emptyList(), current)
                val items = ArrayList<androidx.media3.common.MediaItem>()
                val resolver = BrinkAutoBrowseRepository(app)
                val progress = withContext(Dispatchers.IO) { BrinkProgress(app).snapshot() }
                var missing = 0
                var resolvedBytes = 0L
                for (chunk in candidates.chunked(100)) {
                    check(stillCurrent()) { "Queue changed" }
                    val resolved = withContext(Dispatchers.IO) {
                        resolver.resolveAvailable(chunk, progress)
                    }
                    resolvedBytes += resolved.sumOf { item ->
                        512L + 2L * (item.mediaId.length + item.localConfiguration?.uri.toString().length +
                            item.mediaMetadata.title.toString().length + item.mediaMetadata.artist.toString().length +
                            item.mediaMetadata.artworkUri.toString().length)
                    }
                    require(resolvedBytes <= 8L * 1024 * 1024) { "Queue metadata budget exceeded" }
                    missing += chunk.size - resolved.size; items.addAll(resolved)
                    yield()
                }
                check(stillCurrent()) { "Queue changed" }
                val resolvedIds = items.map { it.mediaId }
                if (mix != null) check(resolvedIds == mix && mix.none { it in progress.completed })
                if (!addMissing && candidates.isNotEmpty() && resolvedIds.isEmpty()) {
                    result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE,
                        android.os.Bundle().apply { putString("message", applicationContext.getString(R.string.brink_ui2_saved_episodes_gone)) }))
                    return@launch
                }
                if (addMissing && items.isEmpty()) {
                    result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS,
                        android.os.Bundle().apply { putInt("missing", missing); putInt("added", 0) }))
                    return@launch
                }
                val accepted = BrinkPersistenceExecutor.submit {
                    if (named) {
                        val index = BrinkNamedQueues.index(app)
                        if (mix != null) index.withCommute(app.getString(R.string.brink_commute))
                        (index.revision == generation) to true
                    } else if (!BrinkQueueHistoryStore.isCurrent(app, generation, epoch)) false to false else {
                        val capture = BrinkQueueHistoryStore.capture(app, "Before restoring queue", before, epoch, expectedGeneration = generation)
                        BrinkQueueHistoryStore.isCurrent(app, generation, epoch) to
                            (capture != BrinkQueueHistoryCapture.Failed && capture != BrinkQueueHistoryCapture.TooLarge)
                    }
                }.awaitResult()
                check(accepted.first && stillCurrent()) { "Queue changed" }
                // A commute replaces the entire player timeline. Never put the interrupted episode or
                // the outgoing queue behind it. The checkpoint parks that queue in the same transaction.
                val swap = when {
                    mix != null -> BrinkNamedQueues.Swap(generation, epoch, id, mix.first(), before, mix.drop(1), newMix = true)
                    named -> BrinkNamedQueues.Swap(generation, epoch, id, current, before, resolvedIds)
                    else -> null
                }
                if (swap != null) {
                    check(!advancing && !autoQueueApplying)
                    BrinkNamedQueues.arm(swap)
                }
                try {
                    if (mix != null) {
                        val show = showSettings[items.first().mediaMetadata.extras?.getString("brink.showId")]
                        val resume = progress.resumes[mix.first()]?.positionMs ?: 0L
                        val start = BrinkShowPlaybackPolicy.initialPosition(resume, show?.skipIntroSeconds ?: 0)
                        player.setMediaItems(items, 0, start)
                        val playbackIntent = playIntentSerial
                        check(checkpoint(force = true)?.awaitResult() == true)
                        check(!closing && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring &&
                            playIntentSerial == playbackIntent && player.currentMediaItem?.mediaId == mix.first() &&
                            pendingQueue(player, mix.first()) == mix.drop(1))
                        startSessionPlayback(player, explicitStart = true)
                    } else if (current == null) {
                        val written = BrinkPersistenceExecutor.mutate(this@BrinkPlaybackService, epoch) {
                            if (named) check(BrinkNamedQueues.index(app).revision == generation)
                            else check(BrinkQueueHistoryStore.isCurrent(this@BrinkPlaybackService, generation, epoch))
                            check(BrinkQueueHistoryStore.invalidationSerial() == historySerial && BrinkStorage.playbackRevision().playback == coldRevision)
                            check(playIntentSerial == intent && libraryCallback?.generation == request)
                            check(BrinkPlaybackStore(this@BrinkPlaybackService).snapshot().currentId == null)
                            BrinkPlaybackStore(app).detachedQueue(if (addMissing) before + resolvedIds else resolvedIds)
                        }.awaitResult()
                        check(written != null && !closing && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring) { "Queue changed" }
                    } else {
                        val start = player.currentMediaItemIndex + 1
                        if (addMissing) player.addMediaItems(items)
                        else player.replaceMediaItems(start, player.mediaItemCount, items)
                        if (named) check(checkpoint(force = true)?.awaitResult() == true) else checkpoint()
                    }
                    if (named) check(BrinkPersistenceExecutor.submit { BrinkNamedQueues.index(app).active == id }.awaitResult())
                } finally {
                    if (swap != null) {
                        BrinkNamedQueues.disarm(swap)
                        if (id != BrinkNamedQueues.COMMUTE) scheduleAutoQueueDrain()
                    }
                }
                // A restored episode is back in Up Next, as Play next / Play last unarchive one. A snapshot taken before
                // an archive used to bring the episode back while it stayed archived.
                BrinkPersistenceExecutor.mutate(app, epoch) {
                    val archives = BrinkArchiveStore(app)
                    resolvedIds.filter(archives::isArchived).takeIf { it.isNotEmpty() }?.let { archives.unarchive(it) }
                }.awaitResult()
                result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS,
                    android.os.Bundle().apply {
                        putInt("missing", missing)
                        putBoolean("undoSaved", accepted.second)
                        if (addMissing) putInt("added", items.size)
                    }))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: IllegalArgumentException) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_BAD_VALUE,
                android.os.Bundle().apply { putString("message", applicationContext.getString(R.string.brink_ui2_saved_queue_too_large)) })) }
            catch (_: Exception) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)) }
        }
        return result
    }

    private val publisherAdUndo = BrinkPublisherAdUndo()
    /** An Undo receipt is good only for this restore, transition, episode and transport. */
    private fun publisherAdReceiptKey(epoch: Long, transition: Long, id: String, uri: String) = "$epoch:$transition:$id:$uri"
    private fun publisherAdCommand(args: android.os.Bundle):
        com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        fun invalid() = androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)
        fun immediate(value: androidx.media3.session.SessionResult) = com.google.common.util.concurrent.Futures.immediateFuture(value)
        val player = engine ?: return immediate(invalid())
        val id = args.getString("episode") ?: return immediate(invalid())
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return immediate(invalid())
        val epoch = BrinkStorage.restoreEpoch()
        val transition = transitionSerial
        val seek = seekIntentSerial
        val source = publisherAdReceiptKey(epoch, transition, id, uri)
        fun current() = !closing && !advancing && !BrinkStorage.restoring &&
            epoch == BrinkStorage.restoreEpoch() && transition == transitionSerial && seek == seekIntentSerial &&
            engine === player && player.currentMediaItem?.mediaId == id &&
            player.currentMediaItem?.localConfiguration?.uri?.toString() == uri &&
            player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL &&
            player.isCurrentMediaItemSeekable && sleepTimer?.blocksChapterJump() != true
        if (!current()) return immediate(invalid())
        val undo = args.getString("undo")
        if (undo != null) {
            val target = publisherAdUndo.consume(undo, source, seek, player.currentPosition, SystemClock.elapsedRealtime()) ?: return immediate(invalid())
            seekIntentSerial++
            player.seekTo(target)
            return immediate(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
        }
        val expected = args.getLong("start", -1)
        if (expected < 0 || !(uri.startsWith("https://") || uri.startsWith("http://"))) return immediate(invalid())
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        val job = serviceScope.launch {
            try {
                // Read the parser's inline publisher metadata only. Notes-derived chapters, generated
                // markers, remote enrichment and unmatched downloaded transports cannot authorize a jump.
                val episode = BrinkPersistenceExecutor.submit {
                    BrinkCatalogStore.episode(this@BrinkPlaybackService, id)
                }.awaitResult()
                ensureActive()
                if (episode == null || episode.audio != uri || !current()) {
                    result.set(invalid()); return@launch
                }
                val position = player.currentPosition
                val target = BrinkPublisherAdPolicy.target(episode.chapters, player.duration,
                    episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000,
                    position, expected)
                // Chapters cleared in the sheet have their own skip. Any other cleared chapter used to refuse this
                // jump; only the ad and the chapter it lands on matter, or Undo would land somewhere else.
                val cleared = if (chapterSkipId == id) chapterSkips else emptySet()
                if (target == null || expected in cleared || target in cleared) { result.set(invalid()); return@launch }
                seekIntentSerial++
                player.seekTo(target)
                val receipt = publisherAdUndo.offer(source, seekIntentSerial, position, target, SystemClock.elapsedRealtime(),
                    BrinkAssistiveTiming.undoWindowMs(this@BrinkPlaybackService, 10_000))
                result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS,
                    android.os.Bundle().apply { putString("undo", receipt) }))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: Exception) { result.set(invalid()) }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }

    /** With Up Next shuffle on, a random waiting episode is moved to play after the current one. */
    private fun shuffleNext(player: Player) {
        if (!currentPlaybackSettings().upNextShuffle || player.currentMediaItem == null) return
        BrinkShufflePolicy.pick(player.currentMediaItemIndex, player.mediaItemCount)?.let { from ->
            val to = player.currentMediaItemIndex + 1
            if (from != to) player.moveMediaItem(from, to)
        }
    }
    private val playerMenuAuthority = BrinkPlayerMenuAuthority()
    private fun playerMenuSource(): BrinkPlayerMenuSource? {
        val player = engine ?: return null
        val id = player.currentMediaItem?.mediaId ?: return null
        if (closing || advancing || !persistenceReady || BrinkStorage.restoring) return null
        val next = (player.currentMediaItemIndex + 1).takeIf { it < player.mediaItemCount }?.let { player.getMediaItemAt(it).mediaId }
        // Not tied to the catalogue revision: any feed refresh moves it, so Mark played, Next episode and Archive and
        // play next failed during a refresh. The commit still checks that the next episode exists.
        return BrinkPlayerMenuSource(BrinkStorage.restoreEpoch(), id, next, timelineSerial, playIntentSerial,
            seekIntentSerial, transitionSerial, libraryCallback?.generation, 0L)
    }
    private fun playerMenuCurrent(source: BrinkPlayerMenuSource): Boolean = !closing && !BrinkStorage.restoring &&
        source.epoch == BrinkStorage.restoreEpoch() && source.timeline == timelineSerial && source.intent == playIntentSerial &&
        source.seek == seekIntentSerial && source.transition == transitionSerial && source.request == libraryCallback?.generation

    private fun playerMenuCommand(command: androidx.media3.session.SessionCommand, args: android.os.Bundle, play: Boolean = false):
        com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        fun invalid() = com.google.common.util.concurrent.Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE))
        val source = playerMenuSource() ?: return invalid()
        if (command.customAction == BrinkPlayerMenuCommands.OPEN) {
            val opening = BrinkPlayerMenuCommands.opening(args) ?: return invalid()
            if (opening.first != source.id || opening.second != source.epoch) return invalid()
            val ticket = playerMenuAuthority.open(source)
            return com.google.common.util.concurrent.Futures.immediateFuture(androidx.media3.session.SessionResult(
                androidx.media3.session.SessionResult.RESULT_SUCCESS, android.os.Bundle().apply {
                    putString("ticket", ticket.token); putString("id", source.id); putLong("epoch", source.epoch); putBoolean("hasNext", source.nextId != null)
                }))
        }
        if (command.customAction != BrinkPlayerMenuCommands.EXECUTE) return invalid()
        val execution = BrinkPlayerMenuCommands.execution(args) ?: return invalid()
        if (playerMenuAuthority.consume(execution.first, execution.second, source) == null) return invalid()
        val player = engine ?: return invalid()
        val pending = (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val now = SystemClock.elapsedRealtime()
        val mutation = BrinkPlayerMenuMutation(source.epoch, execution.second, source.id, player.currentPosition.coerceAtLeast(0),
            player.duration.coerceAtLeast(0), if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0, pending)
        val resume = play || player.playWhenReady; val sleepSerial = sleepStopSerial
        val receipt = autoQueueReceipts.capture(source.epoch)
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        advancing = true
        wasPlaying = false; lastTick = now // Do not count the internal IO pause as listening.
        player.pause() // Gate checkpoints first; this internal pause does not revoke user intent.
        val job = serviceScope.launch {
            var ownedTransition = source.transition
            var applied = false
            try {
                val task = currentCoroutineContext()
                val saved = BrinkPersistenceExecutor.submit {
                    BrinkPlayerMenuStore.commit(this@BrinkPlaybackService, mutation, receipt, { playerMenuCurrent(source) }) { task.ensureActive() }
                }.awaitResult()
                if (receipt != null) autoQueueReceipts.acknowledge(receipt)
                check(playerMenuCurrent(source) && player.currentMediaItem?.mediaId == source.id) { "Playback changed" }
                autoQueueApplying = true
                try {
                    // Explicitly completing an episode consumes an end-of-episode timer once.
                    if (execution.second == BrinkPlayerMenuAction.MarkPlayed) sleepTimer?.onTransition(saved.currentId, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                    lastId = ""; wasPlaying = false; lastTick = SystemClock.elapsedRealtime()
                    BrinkPlayerMenuEngine.apply(player, source.id, pending, saved.positionMs)
                    // Next episode and Mark as played move on without a natural transition; the episode after
                    // the new one stayed in queue order, so shuffle played one in order.
                    shuffleNext(player)
                    ownedTransition = transitionSerial
                    explicitlyCleared = saved.currentId == null
                } finally { autoQueueApplying = false }
                applied = true; advancing = false
                if (saved.currentId != null && player.currentMediaItem?.mediaId == saved.currentId && resume && source.intent == playIntentSerial &&
                    sleepSerial == sleepStopSerial && !closing && !BrinkStorage.restoring) {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.play()
                }
                checkpoint()
                // Mark as played on the last episode continues the way a natural end does (continuous playback);
                // it used to stop while letting the same episode finish on its own moved on.
                if (execution.second == BrinkPlayerMenuAction.MarkPlayed && saved.currentId == null && resume &&
                    source.intent == playIntentSerial && !closing && !BrinkStorage.restoring)
                    continueAfterQueue(player, source.id, CompletableFuture.completedFuture(true), sleepSerial, cleared = true)
                result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: Exception) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)) }
            finally {
                if (transitionSerial == ownedTransition) advancing = false
                if (!applied && !closing) {
                    // A newer seek/play/transition owns the engine. Never replay the old snapshot.
                    if (resume && sleepSerial == sleepStopSerial && BrinkPlayerMenuResumePolicy.allowed(source, playerMenuSource())) player.play()
                    checkpoint(force = true)
                }
                scheduleAutoQueueDrain()
            }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }

    @Volatile private var queueSortSerial = 0L
    /** Resolve only small sort keys on IO; apply one pending range on the engine looper. */
    private fun sortQueue(args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        val parsed = BrinkQueueSortCommands.parse(args)
        val player = engine
        if (parsed == null || player == null || closing || !persistenceReady || advancing || BrinkStorage.restoring || parsed.second != BrinkStorage.restoreEpoch()) {
            result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)); return result
        }
        val (mode, epoch) = parsed
        val sortSerial = ++queueSortSerial
        val owner = timelineSerial; val intent = playIntentSerial; val request = libraryCallback?.generation
        val current = player.currentMediaItem?.mediaId
        val activeIds = current?.let { (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } }
        val historyVersion = BrinkQueueHistoryStore.invalidationSerial()
        // A feed refresh during the sort no longer fails it ("Up Next changed while sorting"); the queue itself is checked.
        fun sourceCurrent() = !closing && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
            sortSerial == queueSortSerial && owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation &&
            historyVersion == BrinkQueueHistoryStore.invalidationSerial()
        fun mainCurrent() = sourceCurrent() && !advancing && player.currentMediaItem?.mediaId == current
        val job = serviceScope.launch {
            try {
                val captured = BrinkPersistenceExecutor.submit {
                    check(sourceCurrent()) { "Queue changed" }
                    BrinkQueueSortStore.capture(this@BrinkPlaybackService, mode, activeIds, epoch)
                }.awaitResult()
                val pending = captured.pending
                val sorted = withContext(Dispatchers.IO) {
                    val task = currentCoroutineContext()
                    BrinkQueueSortStore.sorted(this@BrinkPlaybackService, captured) { task.ensureActive(); check(sourceCurrent()) { "Queue changed" } }
                }
                check(mainCurrent()) { "Queue changed" }
                if (sorted == pending) {
                    result.set(queueSortResult(changed = false, saved = true, undoSaved = true)); return@launch
                }
                val task = currentCoroutineContext()
                val accepted = BrinkPersistenceExecutor.submit {
                    BrinkQueueSortStore.commit(this@BrinkPlaybackService, captured, sorted, ::sourceCurrent) { task.ensureActive() }
                }.awaitResult()
                check(mainCurrent()) { "Queue changed" }
                val saved = if (current == null) true else {
                    autoQueueApplying = true
                    try { BrinkQueueSortPolicy.apply(player, pending, sorted) } finally { autoQueueApplying = false }
                    try { checkpoint()?.awaitResult() == true }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false } // Live order succeeded; checkpoint schedules its own retry.
                }
                result.set(queueSortResult(changed = true, saved = saved, undoSaved = accepted))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: Exception) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE,
                android.os.Bundle().apply { putString("message", applicationContext.getString(R.string.brink_ui2_queue_changed_sorting)) })) }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }
    private fun queueSortResult(changed: Boolean, saved: Boolean, undoSaved: Boolean) = androidx.media3.session.SessionResult(
        androidx.media3.session.SessionResult.RESULT_SUCCESS, android.os.Bundle().apply {
            putBoolean("changed", changed); putBoolean("saved", saved); putBoolean("undoSaved", undoSaved)
        })

    private val autoQueueReceipts = BrinkAppliedAutoQueueReceipts()
    private var autoQueueApplying = false
    private var autoQueueJob: Job? = null
    private var autoQueueRequested = false
    private data class AutoQueueSources(val events: SharedPreferences, val rules: SharedPreferences, val archive: SharedPreferences)
    @Volatile private var autoQueueSources: AutoQueueSources? = null
    private var lastEmptyQueueRevision = -1L
    private var lastEmptyQueueGeneration: String? = null
    private val autoQueueListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> scheduleAutoQueueDrain() }
    private val autoQueueDrain = Runnable {
        if (closing || !persistenceReady || advancing || autoQueueJob?.isActive == true) return@Runnable
        val sources = autoQueueSources ?: return@Runnable
        if (sources.events.getLong("revision", 0) == lastEmptyQueueRevision &&
            sources.events.getString("generation", null) == lastEmptyQueueGeneration &&
            autoQueueReceipts.capture(BrinkStorage.restoreEpoch()) == null) { autoQueueRequested = false; return@Runnable }
        autoQueueRequested = false
        autoQueueJob = serviceScope.launch {
            try { drainAutomaticQueue(sources) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { android.util.Log.w("BrinkAutoQueue", "Automatic queue drain deferred; durable commands retained", failure) }
            finally { autoQueueJob = null; if (autoQueueRequested && !closing) scheduleAutoQueueDrain() }
        }
    }
    private fun scheduleAutoQueueDrain() {
        if (closing) return
        autoQueueRequested = true
        handler.removeCallbacks(autoQueueDrain); handler.post(autoQueueDrain)
    }
    private fun installAutoQueueSources() {
        BrinkPersistenceExecutor.submit {
            AutoQueueSources(BrinkAutoQueueStore.events(this), BrinkStorage.preferences(this, BrinkAutoQueueStore.RULES_FAMILY),
                BrinkStorage.preferences(this, BrinkArchiveStore.FAMILY)).also { sources ->
                autoQueueSources = sources
                sources.events.registerOnSharedPreferenceChangeListener(autoQueueListener)
                sources.rules.registerOnSharedPreferenceChangeListener(autoQueueListener)
                sources.archive.registerOnSharedPreferenceChangeListener(autoQueueListener)
                if (closing) unregisterAutoQueueSources(sources)
            }
        }.whenComplete { sources, failure -> handler.post {
            if (failure != null) logFailure(failure)
            else if (closing) unregisterAutoQueueSources(sources)
            else { autoQueueSources = sources; scheduleAutoQueueDrain() }
        } }
    }
    private fun unregisterAutoQueueSources(sources: AutoQueueSources?) {
        sources?.events?.unregisterOnSharedPreferenceChangeListener(autoQueueListener)
        sources?.rules?.unregisterOnSharedPreferenceChangeListener(autoQueueListener)
        sources?.archive?.unregisterOnSharedPreferenceChangeListener(autoQueueListener)
    }
    private data class AutoQueueLoad(val state: BrinkAutoQueueStore.State, val batch: BrinkAutoQueueBatch,
        val eligibility: BrinkAutoQueueEligibility, val items: Map<String, androidx.media3.common.MediaItem>,
        val rulesDocument: String?, val eventRevision: Long, val eventGeneration: String?,
        val archiveRevision: Long, val progressRevision: Long, val playbackRevision: Long, val libraryRevision: Long)
    private suspend fun drainAutomaticQueue(sources: AutoQueueSources) {
        var nextAnchor: String? = null
        repeat(BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS / BrinkAutoQueuePolicy.MAX_BATCH + 1) {
            val player = engine ?: return
            if (closing || !persistenceReady || advancing || BrinkStorage.restoring || player.playbackState == Player.STATE_ENDED) return
            val epoch = BrinkStorage.restoreEpoch(); val owner = timelineSerial; val intent = playIntentSerial
            val request = libraryCallback?.generation; val current = player.currentMediaItem?.mediaId
            val pending = if (current == null) emptyList() else (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            val receipt = autoQueueReceipts.capture(epoch)
            val loaded = BrinkPersistenceExecutor.submit {
                BrinkStorage.transaction(this) {
                    if (BrinkNamedQueues.mixActive(this)) return@transaction null
                    val state = BrinkAutoQueueStore.state(this)
                    val batch = BrinkAutoQueueStore.readBatch(this)
                    val applied = receipt?.takeIf { it.generation == state.generation }?.tokens.orEmpty().toHashSet()
                    val fresh = batch.copy(commands = batch.commands.filterNot { it.token in applied })
                    val followed = preferences.getStringSet("followed", emptySet()).orEmpty()
                    val completed = if (fresh.commands.isEmpty()) emptySet() else progressPreferences.getStringSet("completed", emptySet()).orEmpty()
                    val items = fresh.commands.mapNotNull { command -> BrinkCatalogStore.preview(this, command.episodeId)?.let { episode ->
                        episode.id to playbackItems.create(episode)
                    } }.toMap()
                    val archives = BrinkArchiveStore(this)
                    val archived = fresh.commands.map { it.episodeId }.filterTo(HashSet()) { archives.isArchived(it) }
                    val queuedShowCounts = if (state.showLimits.isEmpty()) emptyMap() else buildMap<String, Int> {
                        for (id in pending) {
                            val showId = BrinkCatalogStore.preview(this@BrinkPlaybackService, id)?.showId ?: continue
                            put(showId, (get(showId) ?: 0) + 1)
                        }
                    }
                    AutoQueueLoad(state, fresh, BrinkAutoQueueEligibility(followed, completed, archived, items.keys, current,
                        pending.toSet(), state.modes, nextAnchor, state.showLimits, queuedShowCounts), items, sources.rules.getString("rules", null),
                        sources.events.getLong("revision", 0), sources.events.getString("generation", null),
                        sources.archive.getLong("revision", 0), BrinkStorage.playbackRevision().progress, BrinkStorage.playbackRevision().playback,
                        BrinkStorage.playbackRevision().library)
                }
            }.awaitResult() ?: return
            fun currentOwner() = !closing && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation
            if (!currentOwner() || advancing || player.currentMediaItem?.mediaId != current ||
                loaded.eventRevision != sources.events.getLong("revision", 0) || loaded.eventGeneration != sources.events.getString("generation", null) ||
                loaded.rulesDocument != sources.rules.getString("rules", null) || loaded.eligibility.followed != preferences.getStringSet("followed", emptySet()).orEmpty() ||
                loaded.progressRevision != BrinkStorage.playbackRevision().progress || loaded.archiveRevision != sources.archive.getLong("revision", 0) ||
                loaded.libraryRevision != BrinkStorage.playbackRevision().library) {
                if (!closing && !BrinkStorage.restoring && !advancing) scheduleAutoQueueDrain()
                return
            }
            autoQueueReceipts.align(loaded.state.generation, epoch)
            if (current == null) {
                val cold = persistence.drainAutoQueueCold(epoch, loaded.playbackRevision, ::currentOwner).awaitResult() ?: return
                if (cold.handledTokens.isEmpty()) {
                    lastEmptyQueueRevision = loaded.eventRevision; lastEmptyQueueGeneration = loaded.eventGeneration
                }
                return
            }
            if (loaded.batch.commands.isEmpty()) {
                val pendingReceipt = autoQueueReceipts.capture(epoch)
                if (pendingReceipt == null) {
                    lastEmptyQueueRevision = loaded.eventRevision; lastEmptyQueueGeneration = loaded.eventGeneration
                    return
                }
                if (checkpoint()?.awaitResult() != true) return
                return@repeat
            }
            val merged = BrinkAutoQueuePolicy.merge(loaded.batch, pending, loaded.state.settings, loaded.eligibility)
            val next = merged.addedIds.filter { id -> loaded.batch.commands.any { it.episodeId == id && it.mode == BrinkAutoQueueMode.Next } }
            val last = merged.addedIds.filter { id -> id !in next }
            val kept = if (merged.removedIds.isEmpty()) pending else pending.filterNot { it in merged.removedIds }
            val anchorAt = nextAnchor?.let(kept::indexOf)?.takeIf { index -> index >= 0 }?.plus(1) ?: 0
            autoQueueApplying = true
            try {
                if (merged.removedIds.isNotEmpty()) {
                    val displaced = merged.removedIds.toHashSet()
                    for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1)
                        if (player.getMediaItemAt(index).mediaId in displaced) player.removeMediaItem(index)
                }
                if (next.isNotEmpty()) player.addMediaItems(player.currentMediaItemIndex + 1 + anchorAt, next.map { id -> loaded.items.getValue(id) })
                if (last.isNotEmpty()) player.addMediaItems(last.map { id -> loaded.items.getValue(id) })
                autoQueueReceipts.applied(loaded.batch.generation, epoch, merged.handledTokens)
                BrinkAutoQueueOwnership.added(this@BrinkPlaybackService, merged.addedIds)
            } finally { autoQueueApplying = false }
            nextAnchor = merged.nextAnchorId
            if (checkpoint()?.awaitResult() != true) return
        }
    }

    private val checkpointRetry = Runnable {
        // Empty/detached queues belong to their ordered store mutations, not this engine retry.
        if (!closing && engine?.currentMediaItem != null) checkpoint(force = true)
    }
    private fun pendingQueue(player: Player, currentId: String?): List<String> {
        val index = player.currentMediaItemIndex
        if (queueTimeline != timelineSerial || queueIndex != index) {
            checkpointQueue = (index + 1 until player.mediaItemCount)
                .map { player.getMediaItemAt(it).mediaId }.distinct().filter { it != currentId }
            queueTimeline = timelineSerial
            queueIndex = index
        }
        return checkpointQueue
    }

    private fun advancePlayback(player: Player, id: String?, token: Long) {
        val now = SystemClock.elapsedRealtime()
        val previous = lastId
        val previousDuration = lastDuration
        val elapsed = if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0
        val epoch = BrinkStorage.restoreEpoch()
        val playIntent = playIntentSerial
        val seekIntent = seekIntentSerial
        val sleepSerial = sleepStopSerial
        val resume = player.playWhenReady
        advancing = true
        if (resume) player.pause()
        lastId = ""; wasPlaying = false; lastTick = now

        serviceScope.launch {
            var submitted = false
            try {
                // Resolve one committed resume on the WAL reader. The writer can stay busy
                // publishing the catalog while the engine starts the next item.
                val position = try {
                    id?.let { withContext(Dispatchers.IO) { persistence.committedPosition(it) } }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { logFailure(failure); null }
                if (closing || token != transitionSerial || player.currentMediaItem?.mediaId != id ||
                    epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) return@launch

                val initialPosition = if (position != null && seekIntent == seekIntentSerial) {
                    BrinkShowPlaybackPolicy.initialPosition(position, currentShowSettings().skipIntroSeconds).also { target ->
                        statsRecorder?.markAutoSkip(target)
                        if (target != player.currentPosition) seekCurrent(player, target)
                    }
                } else player.currentPosition.coerceAtLeast(0)
                val snapshot = PlaybackSnapshot(id, pendingQueue(player, id), initialPosition)
                val receipt = autoQueueReceipts.capture(epoch)
                val save = persistence.advance(epoch, previous, previousDuration, elapsed, snapshot, receipt)
                submitted = true
                submittedCheckpointEpoch = epoch
                submittedCheckpointTimeline = snapshot
                save.whenComplete { applied, failure -> handler.post {
                    if (failure != null) logFailure(failure)
                    if (applied == true && epoch == BrinkStorage.restoreEpoch()) BrinkGoogleSync.playbackChanged(applicationContext)
                    if (applied == true && receipt != null) autoQueueReceipts.acknowledge(receipt)
                    if (closing || epoch != BrinkStorage.restoreEpoch()) return@post
                    if (applied != true && player.currentMediaItem != null) {
                        handler.removeCallbacks(checkpointRetry)
                        handler.postDelayed(checkpointRetry, 2_000)
                    }
                    scheduleAutoQueueDrain()
                } }
                // Finished episodes stayed in the player's timeline before the current one, so Android Auto's queue
                // listed them, and picking one replayed an episode marked played. Up Next is the pending part only.
                if (player.currentMediaItem?.mediaId == id && player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
                advancing = false
                if (resume && playIntent == playIntentSerial && sleepSerial == sleepStopSerial) player.play()
                checkpoint()
                player.playerError?.let { recoverPublisherAudio(player, it) }
            } finally {
                if (!submitted && previous.isNotEmpty()) observe(persistence.complete(epoch, previous, previousDuration, elapsed))
                if (token == transitionSerial) advancing = false
            }
        }
    }

    private var liveConnection: Job? = null
    private var releaseLive: Job? = null

    private fun attachRemote(player: Player) {
        val automotive = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)
        val kind = when {
            automotive -> "Car"
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) -> "TV"
            else -> "Phone"
        }
        BrinkDevices.attach(player, "$kind · ${android.os.Build.MODEL}",
            describe = { BrinkLinkedLibrary.remoteDescription(this, it) },
            resolve = { key ->
                val id = player.currentMediaItem?.mediaId?.takeIf { BrinkLinkedLibrary.remoteDescription(this, it)?.first == key }
                    ?: BrinkLinkedLibrary.remoteEpisode(this, key)
                id?.takeIf { !closing && !advancing && !BrinkStorage.restoring && resolveEpisode(it, allowVideo = !automotive) != null }
            },
            start = { id, position ->
                val args = BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayFrom, id, BrinkStorage.restoreEpoch(), position)
                episodeCommand(args, allowVideo = !automotive).awaitPlayerMenu().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS &&
                    player.playWhenReady && player.currentMediaItem?.mediaId == id
            })
    }

    internal suspend fun flushLivePosition(): String? {
        val player = engine ?: return null
        val id = player.currentMediaItem?.mediaId ?: return null
        if (closing || advancing || !persistenceReady || BrinkStorage.restoring) return null
        if (player.isPlaying && checkpoint()?.awaitResult() != true) return null
        return id.takeIf { !closing && player.currentMediaItem?.mediaId == id }
    }

    private fun checkpoint(force: Boolean = false): CompletableFuture<Boolean>? {
        val player = engine ?: return null
        if (closing || advancing || autoQueueApplying) return null
        val now = SystemClock.elapsedRealtime()
        if (BrinkStorage.restoring || !persistenceReady) {
            lastId = ""; wasPlaying = false; lastTick = now; explicitlyCleared = false
            return null
        }
        val epoch = BrinkStorage.restoreEpoch()
        val receipt = autoQueueReceipts.capture(epoch)
        val id = player.currentMediaItem?.mediaId.orEmpty()
        if (id.isEmpty() && lastId.isEmpty() && !explicitlyCleared && receipt == null) return null
        val position = player.currentPosition.coerceAtLeast(0)
        val queue = pendingQueue(player, id)
        if (!wasPlaying && !player.isPlaying && id == lastId && position == lastPosition && queue == lastQueue && !explicitlyCleared && receipt == null && !force) return null
        val update = if (lastId.isNotEmpty() && (wasPlaying || player.isPlaying || lastPosition != position)) {
            PlaybackProgressUpdate(lastId, if (id == lastId) position else lastPosition,
                if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0)
        } else null
        val current = id.takeIf { it.isNotEmpty() }
        val submitted = submittedCheckpointTimeline
        val snapshot = if (force || explicitlyCleared || receipt != null || submittedCheckpointEpoch != epoch ||
            submitted == null || submitted.currentId != current || submitted.queue != queue) PlaybackSnapshot(current, queue, position) else null
        val playhead = current?.takeIf { snapshot == null && (position != lastPosition || id != lastId) }
            ?.let { PlaybackPositionUpdate(it, position) }
        val publish = force || id != lastId || !player.isPlaying
        val handoff = (!player.playWhenReady && (wasPlaying || (id == lastId && lastPosition != position))) ||
            (id == lastId && lastQueue != queue)
        val future = persistence.checkpoint(epoch, update, snapshot, receipt, playhead, publish)
        if (snapshot != null) {
            submittedCheckpointEpoch = epoch
            submittedCheckpointTimeline = snapshot
        }
        future.whenComplete { applied, failure -> handler.post {
            if (handoff && applied == true && failure == null && epoch == BrinkStorage.restoreEpoch())
                BrinkGoogleSync.playbackChanged(applicationContext)
            if (!closing && epoch == BrinkStorage.restoreEpoch()) {
                if (applied == true && failure == null) {
                    if (snapshot != null) handler.removeCallbacks(checkpointRetry)
                }
                else if (engine?.currentMediaItem != null) {
                    handler.removeCallbacks(checkpointRetry); handler.postDelayed(checkpointRetry, 2_000)
                }
            }
            if (failure != null) logFailure(failure)
            if (applied == true && receipt != null) { autoQueueReceipts.acknowledge(receipt); scheduleAutoQueueDrain() }
        } }
        explicitlyCleared = false
        lastId = id; lastQueue = queue; lastPosition = position
        lastDuration = player.duration.coerceAtLeast(0); lastTick = now; lastPeriodicCheckpointAt = now; wasPlaying = player.isPlaying
        return future
    }

    private suspend fun restoreSession(player: Player) {
        val owner = timelineSerial
        val request = libraryCallback?.generation
        val intent = playIntentSerial
        val restored = persistence.restorePlan(drainAutoQueue = true) {
            !closing && owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation
        }.awaitResult()
        val currentArchived = restored?.items?.firstOrNull()?.mediaId?.let { id ->
            BrinkPersistenceExecutor.submit { BrinkArchiveStore(this).isArchived(id) }.awaitResult()
        } == true
        if (restored != null && owner == timelineSerial && request == libraryCallback?.generation && player.currentMediaItem == null &&
            restored.restoreEpoch == BrinkStorage.restoreEpoch() &&
            restored.revision.playback == BrinkStorage.playbackRevision().playback &&
            restored.revision.progress == BrinkStorage.playbackRevision().progress && !BrinkStorage.restoring && !closing) {
            val items = restored.items.mapIndexed { index, item -> if (index != 0) item else item.buildUpon()
                .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(android.os.Bundle(item.mediaMetadata.extras).apply {
                    putBoolean("brink.archived", currentArchived)
                }).build()).build() }
            player.setMediaItems(items, 0, restored.positionMs)
        }
    }
    /**
     * Media3's CastPlayer is a SimpleBasePlayer, and it ignores a seek while the current item is still an
     * unprepared placeholder, which is not seekable yet. That was every seek on the episode restored at launch:
     * the scrubber, skip buttons, the resume rewind after a long pause and a replay from the start. ExoPlayer
     * keeps such a seek and starts there on prepare, so local playback sends it to the engine directly.
     */
    private fun seekCurrent(player: Player, positionMs: Long) {
        val local = localEngine
        val placeholder = local != null && player !== local && local.currentMediaItem != null &&
            !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
            player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL &&
            local.currentTimeline.getWindow(local.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).isPlaceholder
        if (placeholder) local!!.seekTo(positionMs) else player.seekTo(positionMs)
    }
    /** Only replace the pending tail. The active item and its live position stay in Media3. */
    internal suspend fun applyLinkedQueue(pending: BrinkLinkedLibrary.PendingQueue, checkCurrent: () -> Unit): Boolean {
        val player = engine ?: return false
        val epoch = BrinkStorage.restoreEpoch()
        val intent = playIntentSerial
        val timeline = timelineSerial
        fun ready() = !closing && !advancing && !autoQueueApplying && persistenceReady &&
            !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && intent == playIntentSerial &&
            timeline == timelineSerial && engine === player
        if (!ready()) return false
        val app = applicationContext
        val store = BrinkPlaybackStore(app)
        val before = BrinkPersistenceExecutor.submit { store.snapshot() }.awaitResult()
        val target = withContext(Dispatchers.IO) {
            BrinkLinkedLibrary.queueTarget(pending.expected, pending.episodes, before,
                before.queue.filter { BrinkLinkedLibrary.localOnlyEpisode(app, it) })
        }
        if (!ready() || player.currentMediaItem?.mediaId != before.currentId) return false
        if (before.currentId == null) return BrinkPersistenceExecutor.submit {
            BrinkStorage.transaction(app) {
                checkCurrent()
                if (closing || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() ||
                    store.existingSnapshot() != before) return@transaction false
                if (before.queue != target) store.detachedQueue(target)
                true
            }
        }.awaitResult()
        if (before.queue == target) return pendingQueue(player, before.currentId) == before.queue
        val items = withContext(Dispatchers.IO) {
            BrinkCatalogStore.previews(app, target).mapNotNull { it?.let { playbackItems.create(it, allowVideo = false) } }
        }
        checkCurrent()
        if (!ready() || items.map { it.mediaId } != target || player.currentMediaItem?.mediaId != before.currentId ||
            pendingQueue(player, before.currentId) != before.queue) return false
        player.replaceMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount, items)
        return checkpoint(force = true)?.awaitResult() == true &&
            BrinkPersistenceExecutor.submit { store.existingSnapshot()?.queue == target }.awaitResult()
    }

    private fun refreshPausedPosition(player: Player) {
        if (closing || advancing || !persistenceReady || player.playWhenReady || BrinkStorage.restoring) return
        val id = player.currentMediaItem?.mediaId ?: return
        val epoch = BrinkStorage.restoreEpoch()
        val intent = playIntentSerial
        val seek = seekIntentSerial
        val timeline = timelineSerial
        val before = player.currentPosition
        serviceScope.launch {
            val position = try {
                BrinkPersistenceExecutor.submit { BrinkPlaybackStore(this@BrinkPlaybackService).positionFor(id) }.awaitResult()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return@launch
            if (closing || advancing || player.playWhenReady || epoch != BrinkStorage.restoreEpoch() ||
                BrinkStorage.restoring || timeline != timelineSerial || intent != playIntentSerial ||
                seek != seekIntentSerial || player.currentMediaItem?.mediaId != id || player.currentPosition != before ||
                position == before) return@launch
            // Suppress the automatic checkpoint echo and the old device's pause rewind.
            lastPosition = position
            lastTick = SystemClock.elapsedRealtime()
            wasPlaying = false
            pausedId = null
            pauseRecord = null
            pauseRecordLoaded = true
            seekCurrent(player, position)
        }
    }

    private fun effectivePlaybackSettings(): BrinkPlaybackSettings = BrinkPlaybackSettingsPolicy.effective(currentShowSettings(), currentPlaybackSettings())
    private fun applyEffects() {
        val player = engine ?: return
        val effective = effectivePlaybackSettings()
        BrinkExtractors.prioritizeSeekAccuracy = effective.prioritizeSeekAccuracy
        showLockScreenArtwork = effective.lockScreenArtwork
        legacyBluetoothDetails = effective.legacyBluetooth
        // Pocket Casts "play video as audio": no video renderer work at all for video podcasts.
        val parameters = player.trackSelectionParameters
        if (C.TRACK_TYPE_VIDEO in parameters.disabledTrackTypes != effective.videoAsAudio)
            player.trackSelectionParameters = parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, effective.videoAsAudio).build()
        if (appliedFocusMode != effective.playOverNotifications) {
            appliedFocusMode = effective.playOverNotifications
            player.setAudioAttributes(BrinkAudioFocusPolicy.attributes(effective.playOverNotifications),
                BrinkAudioFocusPolicy.media3HandlesFocus(effective.playOverNotifications))
            alwaysFocus?.setEnabled(effective.playOverNotifications == BrinkPlayOverNotifications.Always)
        }
        // Silence trimming and boost run in the phone's renderers; while casting the receiver plays the original audio.
        val local = localEngine
        if (local != null && appliedTrimMode != effective.trimMode && local.skipSilenceEnabled) local.skipSilenceEnabled = false
        renderers.setTrimMode(effective.trimMode)
        if (local != null) local.skipSilenceEnabled = effective.skipSilence
        appliedTrimMode = effective.trimMode
        player.setPlaybackSpeed(effective.speed)
        renderers.setBoostEnabled(effective.volumeBoost)
        refreshMediaButtons()
    }
    /** Notification, lock screen and car buttons follow the listener's order; rebuilt only when inputs change. */
    private fun refreshMediaButtons() {
        val active = session ?: return
        val player = engine ?: return
        if (closing) return
        val settings = effectivePlaybackSettings()
        val hasNext = player.currentMediaItem != null && player.currentMediaItemIndex + 1 < player.mediaItemCount
        val liked = player.currentMediaItem?.mediaId?.let { it in currentLiked() } == true
        val speed = player.playbackParameters.speed
        val specs = BrinkMediaButtonPolicy.layout(settings, hasNext)
        val key = "$specs|$liked|$speed|${settings.skipBackSeconds}|${settings.skipForwardSeconds}"
        if (key == mediaButtonsKey) return
        mediaButtonsKey = key
        active.setMediaButtonPreferences(specs.map { mediaButton(it, liked, speed, settings) })
    }
    private fun mediaButton(spec: BrinkMediaButtonSpec, liked: Boolean, speed: Float, settings: BrinkPlaybackSettings): androidx.media3.session.CommandButton {
        val slot = when (spec.slot) {
            BrinkMediaSlot.Back -> androidx.media3.session.CommandButton.SLOT_BACK
            BrinkMediaSlot.Forward -> androidx.media3.session.CommandButton.SLOT_FORWARD
            BrinkMediaSlot.Overflow -> androidx.media3.session.CommandButton.SLOT_OVERFLOW
        }
        val action = spec.action
        if (action == null) {
            val builder = when {
                spec.skip && spec.slot == BrinkMediaSlot.Back -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_SKIP_BACK)
                    .setPlayerCommand(Player.COMMAND_SEEK_BACK).setDisplayName(applicationContext.getString(R.string.brink_strip_skip_back, settings.skipBackSeconds))
                spec.skip -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_SKIP_FORWARD)
                    .setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setDisplayName(applicationContext.getString(R.string.brink_strip_skip_forward, settings.skipForwardSeconds))
                else -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_PREVIOUS)
                    .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS).setDisplayName(applicationContext.getString(R.string.brink_ui2_previous))
            }
            return builder.setSlots(slot).build()
        }
        val builder = when (action) {
            BrinkMediaAction.Speed -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_PLAYBACK_SPEED)
                .setDisplayName(applicationContext.getString(R.string.brink_ui2_speed_value, brinkPlaybackSpeedLabel(speed)))
            BrinkMediaAction.MarkPlayed -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_CHECK_CIRCLE_UNFILLED)
                .setDisplayName(applicationContext.getString(R.string.brink_ui_mark_as_played_fcbed1))
            BrinkMediaAction.NextEpisode -> androidx.media3.session.CommandButton.Builder(
                if (spec.slot == BrinkMediaSlot.Forward) androidx.media3.session.CommandButton.ICON_NEXT else androidx.media3.session.CommandButton.ICON_QUEUE_NEXT)
                .setDisplayName(applicationContext.getString(R.string.brink_ui_next_episode_a38c4e))
            BrinkMediaAction.Archive -> androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(R.drawable.ic_brink_media_archive).setDisplayName(applicationContext.getString(R.string.brink_ui2_archive_and_play_next))
            BrinkMediaAction.Like -> androidx.media3.session.CommandButton.Builder(
                if (liked) androidx.media3.session.CommandButton.ICON_HEART_FILLED else androidx.media3.session.CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(applicationContext.getString(if (liked) R.string.brink_ui_unlike_e4fc40 else R.string.brink_ui_like_c7e02c))
        }
        return builder.setSessionCommand(BrinkMediaActionCommands.command(action)).setSlots(slot).build()
    }
    private fun sessionResult(code: Int, message: String? = null) = com.google.common.util.concurrent.Futures.immediateFuture(
        androidx.media3.session.SessionResult(code, android.os.Bundle().apply { if (message != null) putString("message", message) }))
    private fun invalidSession(message: String? = null) = sessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE, message)
    /** Internal callers get the same single-use ticket the in-app menu uses, so stale targets are rejected. */
    private fun runMenuAction(action: BrinkPlayerMenuAction, play: Boolean = false): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val source = playerMenuSource() ?: return invalidSession()
        if (action == BrinkPlayerMenuAction.NextEpisode && source.nextId == null) return invalidSession(applicationContext.getString(R.string.brink_empty_queue))
        val ticket = playerMenuAuthority.open(source)
        return playerMenuCommand(BrinkPlayerMenuCommands.execute, BrinkPlayerMenuCommands.execution(ticket.token, action), play)
    }
    private fun mediaAction(action: BrinkMediaAction): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val player = engine ?: return invalidSession()
        val id = player.currentMediaItem?.mediaId
        if (closing || !persistenceReady || advancing || BrinkStorage.restoring || id == null) return invalidSession()
        val epoch = BrinkStorage.restoreEpoch()
        val app = this
        return when (action) {
            BrinkMediaAction.MarkPlayed -> runMenuAction(BrinkPlayerMenuAction.MarkPlayed)
            BrinkMediaAction.NextEpisode -> runMenuAction(BrinkPlayerMenuAction.NextEpisode)
            BrinkMediaAction.Archive -> runMenuAction(BrinkPlayerMenuAction.NextEpisode).also { future ->
                future.addListener({
                    val moved = runCatching { future.get().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                    if (moved && !closing && engine?.currentMediaItem?.mediaId != id) observe(BrinkPersistenceExecutor.mutate(app, epoch) {
                        BrinkDownloads(app).remove(id)
                        BrinkArchiveStore(app).archiveForMaintenance(listOf(id), System.currentTimeMillis())
                    }.thenApply { BrinkRetentionMaintenance.requestRun(app) })
                }, { handler.post(it) })
            }
            BrinkMediaAction.Speed -> {
                val next = BrinkMediaButtonPolicy.nextSpeed(player.playbackParameters.speed)
                val showId = player.currentMediaItem?.mediaMetadata?.extras?.getString("brink.showId")
                val custom = currentShowSettings().customPlayback && showId != null
                player.setPlaybackSpeed(next)
                observe(BrinkPersistenceExecutor.mutate(app, epoch) {
                    if (custom) { val store = BrinkShowPreferencesStore(app); store.save(requireNotNull(showId), store.get(showId).copy(speed = next)) }
                    else playbackSettings.save(playbackSettings.snapshot().copy(speed = next))
                    BrinkExternalEdits.bump(app)
                })
                sessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
            }
            BrinkMediaAction.Like -> {
                observe(BrinkPersistenceExecutor.mutate(app, epoch) {
                    val liked = preferences.getStringSet("liked", emptySet()).orEmpty().toMutableSet()
                    if (!liked.add(id)) liked.remove(id)
                    check(preferences.commitChanges { putStringSet("liked", liked) })
                    BrinkExternalEdits.bump(app)
                })
                sessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
            }
        }
    }
    private suspend fun resolveEpisode(id: String, allowVideo: Boolean = true): Pair<androidx.media3.common.MediaItem, Long>? = BrinkPersistenceExecutor.submit {
        BrinkStorage.transaction(this) {
            val progress = BrinkProgress(this).snapshot()
            BrinkAutoBrowseRepository(this).resolveAvailable(listOf(id), progress, allowVideo).firstOrNull()?.let { it to (progress.resumes[id]?.positionMs ?: 0L) }
        }
    }.awaitResult()
    /** Own-UID episode commands and the validated car queue subset. */
    private fun episodeCommand(args: android.os.Bundle, allowVideo: Boolean = true): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val request = BrinkEpisodeCommands.parse(args) ?: return invalidSession()
        if (engine == null || closing || advancing || BrinkStorage.restoring ||
            request.epoch != BrinkStorage.restoreEpoch()) return invalidSession()
        val openingIntent = playIntentSerial
        val openingRequest = libraryCallback?.generation
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        val app = this
        val job = serviceScope.launch {
            try {
                if (!persistenceReady) {
                    brinkCheck(playbackInitialized.await(), R.string.brink_ui2_playback_not_initialized)
                    brinkCheck(openingIntent == playIntentSerial && openingRequest == libraryCallback?.generation, R.string.brink_ui2_playback_changed)
                }
                val player = checkNotNull(engine)
                brinkCheck(!closing && !advancing && !BrinkStorage.restoring && request.epoch == BrinkStorage.restoreEpoch(), R.string.brink_ui2_playback_changed)
                if (request.command == BrinkEpisodeCommand.EndPlayback) {
                    result.setFuture(endPlayback(player))
                    return@launch
                }
                val id = requireNotNull(request.episodeId)
                val owner = timelineSerial; val intent = playIntentSerial; val seek = seekIntentSerial
                val callbackGeneration = libraryCallback?.generation
                val task = currentCoroutineContext()
                fun current() = !closing && !BrinkStorage.restoring && request.epoch == BrinkStorage.restoreEpoch() &&
                    owner == timelineSerial && intent == playIntentSerial && callbackGeneration == libraryCallback?.generation &&
                    (request.positionMs == null || seek == seekIntentSerial) && !advancing
                when (request.command) {
                    BrinkEpisodeCommand.Archive -> {
                        if (player.currentMediaItem?.mediaId == id) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE,
                            android.os.Bundle().apply { putString("message", applicationContext.getString(R.string.brink_ui2_playing_episode_kept)) })); return@launch }
                        for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1)
                            if (player.getMediaItemAt(index).mediaId == id) player.removeMediaItem(index)
                        brinkCheck(BrinkPersistenceExecutor.mutate(app, request.epoch) {
                            task.ensureActive()
                            val saved = BrinkPlaybackStore(app).snapshot()
                            check(saved.currentId != id)
                            if (saved.currentId == null && id in saved.queue) BrinkPlaybackStore(app).detachedQueue(saved.queue - id)
                            BrinkDownloads(app).remove(id)
                            BrinkArchiveStore(app).archiveForMaintenance(listOf(id), System.currentTimeMillis())
                        }.awaitResult() != null, R.string.brink_ui2_playback_changed)
                        BrinkRetentionMaintenance.requestRun(app)
                    }
                    BrinkEpisodeCommand.RemoveQueued -> {
                        if (player.currentMediaItem == null) {
                            brinkCheck(BrinkPersistenceExecutor.mutate(app, request.epoch) {
                                task.ensureActive()
                                brinkCheck(current(), R.string.brink_ui2_playback_changed)
                                val store = BrinkPlaybackStore(app)
                                val saved = store.snapshot()
                                brinkCheck(saved.currentId == null && id in saved.queue, R.string.brink_ui2_playback_changed)
                                store.detachedQueue(saved.queue - id)
                            }.awaitResult() != null, R.string.brink_ui2_playback_changed)
                        } else {
                            val index = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                                .firstOrNull { player.getMediaItemAt(it).mediaId == id }
                                ?: brinkFail(R.string.brink_ui2_up_next_changed_retry)
                            player.removeMediaItem(index)
                        }
                    }
                    BrinkEpisodeCommand.PlayNext, BrinkEpisodeCommand.PlayLast -> {
                        val next = request.command == BrinkEpisodeCommand.PlayNext
                        val (item, _) = resolveEpisode(id, allowVideo) ?: brinkFail(R.string.brink_ui_episode_unavailable_76c9fe)
                        brinkCheck(current(), R.string.brink_ui2_playback_changed)
                        BrinkPersistenceExecutor.mutate(app, request.epoch) { BrinkArchiveStore(app).unarchive(listOf(id)) }.awaitResult()
                        brinkCheck(current(), R.string.brink_ui2_playback_changed)
                        if (player.currentMediaItem == null) {
                            brinkCheck(BrinkPersistenceExecutor.mutate(app, request.epoch) {
                                task.ensureActive()
                                brinkCheck(current(), R.string.brink_ui2_playback_changed)
                                val saved = BrinkPlaybackStore(app).snapshot()
                                brinkCheck(saved.currentId == null, R.string.brink_ui2_playback_changed)
                                val rest = saved.queue - id
                                BrinkPlaybackStore(app).detachedQueue(if (next) listOf(id) + rest else rest + id)
                            }.awaitResult() != null, R.string.brink_ui2_playback_changed)
                        }
                        else if (player.currentMediaItem?.mediaId != id) {
                            for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1)
                                if (player.getMediaItemAt(index).mediaId == id) player.removeMediaItem(index)
                            player.addMediaItem(if (next) player.currentMediaItemIndex + 1 else player.mediaItemCount, item)
                        }
                    }
                    BrinkEpisodeCommand.PlayQueued, BrinkEpisodeCommand.Play, BrinkEpisodeCommand.PlayFrom -> {
                        if (request.command == BrinkEpisodeCommand.PlayQueued) {
                            val queued = if (player.currentMediaItem != null)
                                (player.currentMediaItemIndex + 1 until player.mediaItemCount).any { player.getMediaItemAt(it).mediaId == id }
                            else BrinkPersistenceExecutor.submit {
                                BrinkPlaybackStore(app).existingSnapshot()?.queue?.contains(id) == true
                            }.awaitResult()
                            brinkCheck(queued && current(), R.string.brink_ui2_playback_changed)
                        }
                        val (resolved, resume) = resolveEpisode(id) ?: brinkFail(R.string.brink_ui_episode_unavailable_76c9fe)
                        brinkCheck(current(), R.string.brink_ui2_playback_changed)
                        val wrapper = session?.player ?: brinkFail(R.string.brink_ui2_playback_unavailable)
                        val explicitStart = request.positionMs != null
                        val currentItem = player.currentMediaItem?.takeIf { it.mediaId == id }
                        if (explicitStart || resolved.mediaMetadata.extras?.getBoolean("brink.archived") == true ||
                            currentItem?.mediaMetadata?.extras?.getBoolean("brink.archived") == true) {
                            brinkCheck(BrinkPersistenceExecutor.mutate(app, request.epoch) {
                                task.ensureActive()
                                brinkCheck(current(), R.string.brink_ui2_playback_changed)
                                val progress = BrinkProgress(app)
                                if (explicitStart && id in progress.completedIds()) progress.replay(id)
                                BrinkArchiveStore(app).unarchive(listOf(id))
                                task.ensureActive()
                                brinkCheck(current(), R.string.brink_ui2_playback_changed)
                            }.awaitResult() != null, R.string.brink_ui2_playback_changed)
                            brinkCheck(current(), R.string.brink_ui2_playback_changed)
                        }
                        val item = unarchivedItem(resolved)
                        val show = showSettings[item.mediaMetadata.extras?.getString("brink.showId")] ?: BrinkShowPreferences()
                        val knownDuration = item.mediaMetadata.extras?.getLong("brink.durationMs", 0) ?: 0L
                        val start = request.positionMs?.let { if (knownDuration > 0) it.coerceAtMost(knownDuration) else it }
                            ?: BrinkShowPlaybackPolicy.initialPosition(resume, show.skipIntroSeconds)
                        when {
                            currentItem != null -> {
                                val unarchived = unarchivedItem(currentItem)
                                if (unarchived !== currentItem) player.replaceMediaItem(player.currentMediaItemIndex, unarchived)
                                if (explicitStart) wrapper.seekTo(start)
                            }
                            player.currentMediaItem != null -> {
                                // A half-played episode stays at the top of Up Next (see BrinkPlaybackActionPolicy).
                                val interrupted = player.currentMediaItem?.takeIf {
                                    BrinkPlaybackActionPolicy.keepsInterrupted(player.currentPosition, player.duration, completed = false)
                                }
                                val pending = (player.currentMediaItemIndex + 1 until player.mediaItemCount).map(player::getMediaItemAt)
                                    .filterNot { it.mediaId == id || it.mediaId == interrupted?.mediaId }
                                lastId = ""; wasPlaying = false
                                player.setMediaItems(listOf(item) + listOfNotNull(interrupted) + pending, 0, start)
                                // Playing a different episode: under shuffle, what follows it is random too.
                                if (interrupted == null) shuffleNext(player)
                            }
                            else -> {
                                val queue = BrinkPersistenceExecutor.submit {
                                    BrinkStorage.transaction(app) {
                                        val progress = BrinkProgress(app).snapshot()
                                        val repository = BrinkAutoBrowseRepository(app)
                                        BrinkDetachedPlaybackPlan.pending(BrinkPlaybackStore(app).snapshot().queue, id,
                                            resolve = { queued -> repository.resolveAvailable(listOf(queued), progress).firstOrNull() },
                                            checkActive = { task.ensureActive() })
                                    }
                                }.awaitResult()
                                brinkCheck(current() && player.currentMediaItem == null, R.string.brink_ui2_playback_changed)
                                player.setMediaItems(listOf(item) + queue, 0, start)
                            }
                        }
                        if (player.playbackState == Player.STATE_IDLE) player.prepare()
                        if (explicitStart) startSessionPlayback(player, explicitStart = true) else wrapper.play()
                    }
                    BrinkEpisodeCommand.Bookmark -> {
                        brinkCheck(player.currentMediaItem?.mediaId == id, R.string.brink_ui2_playback_changed)
                        headphone(BrinkHeadphoneAction.AddBookmark)
                    }
                    BrinkEpisodeCommand.Seek -> {
                        // Controllers drop seeks on an unprepared episode; the wrapper hands them to the engine.
                        brinkCheck(player.currentMediaItem?.mediaId == id, R.string.brink_ui2_playback_changed)
                        val wrapper = session?.player ?: brinkFail(R.string.brink_ui2_playback_unavailable)
                        val knownDuration = player.currentMediaItem?.mediaMetadata?.extras?.getLong("brink.durationMs", 0) ?: 0L
                        val target = requireNotNull(request.positionMs)
                        wrapper.seekTo(if (knownDuration > 0) target.coerceAtMost(knownDuration) else target)
                    }
                    BrinkEpisodeCommand.EndPlayback -> Unit
                }
                checkpoint()
                if (!result.isDone) result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (failure: Exception) {
                if (!result.isDone) result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE,
                    android.os.Bundle().apply { putString("message", failure.userMessage(applicationContext) ?: applicationContext.getString(R.string.brink_ui2_up_next_changed_retry)) }))
            }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }
    /** Stop and dismiss the current episode while keeping Up Next as a detached queue (Pocket Casts End playback). */
    private fun endPlayback(player: Player): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        if (player.currentMediaItem == null) return sessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
        val epoch = BrinkStorage.restoreEpoch()
        session?.player?.pause()
        checkpoint(force = true)
        val pending = (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.distinct()
        timelineSerial++; lastId = ""; wasPlaying = false; explicitlyCleared = false
        player.clearMediaItems()
        val written = BrinkPersistenceExecutor.mutate(this, epoch) {
            BrinkPlaybackStore(this).save(PlaybackSnapshot(null, pending, 0))
        }
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        written.whenComplete { saved, failure -> handler.post {
            if (failure != null) logFailure(failure)
            result.set(androidx.media3.session.SessionResult(if (saved != null && failure == null) androidx.media3.session.SessionResult.RESULT_SUCCESS
                else androidx.media3.session.SessionError.ERROR_INVALID_STATE))
        } }
        return result
    }
    private fun wearSyncCommand(args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val player = engine ?: return invalidSession()
        if (args.keySet() == setOf("takeover")) {
            val id = args.getString("takeover") ?: return invalidSession()
            if (closing || !persistenceReady || advancing || BrinkStorage.restoring ||
                player.currentMediaItem?.mediaId != id || player.playbackState == Player.STATE_ENDED) return invalidSession()
            if (player.currentPosition !in 0..360_000_000L) return invalidSession()
            val controls = session?.player ?: return invalidSession()
            controls.pause()
            if (player.playWhenReady || player.currentMediaItem?.mediaId != id) return invalidSession()
            val response = runCatching {
                club.cred.brink.wear.protocol.BrinkWearCodec.encodeHandoff(
                    club.cred.brink.wear.protocol.BrinkWearHandoff(id, player.currentPosition))
            }.getOrNull() ?: return invalidSession()
            return com.google.common.util.concurrent.Futures.immediateFuture(androidx.media3.session.SessionResult(
                androidx.media3.session.SessionResult.RESULT_SUCCESS, android.os.Bundle().apply { putByteArray("response", response) }))
        }
        val node = args.getString("node")?.takeIf { it.isNotBlank() && it.length <= 200 } ?: return invalidSession()
        if (args.keySet() != setOf("node", "request") || closing || !persistenceReady || advancing || BrinkStorage.restoring) return invalidSession()
        val request = runCatching { args.getByteArray("request")?.let(club.cred.brink.wear.protocol.BrinkWearPeerCodec::request) }.getOrNull()
            as? club.cred.brink.wear.protocol.BrinkPeerRequest.Sync ?: return invalidSession()
        val epoch = BrinkStorage.restoreEpoch(); val intent = playIntentSerial; val timeline = timelineSerial; val seek = seekIntentSerial
        val currentId = player.currentMediaItem?.mediaId
        val active = player.playWhenReady || player.isPlaying
        checkpoint() // The ordered writer commits the paused/current checkpoint before merging the watch.
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        serviceScope.launch {
            try {
                val response = BrinkPersistenceExecutor.mutate(this@BrinkPlaybackService, epoch) {
                    BrinkWearSyncStore.exchange(this@BrinkPlaybackService, node, request,
                        if (active && currentId != null) setOf(currentId) else emptySet()) {
                        check(!closing && epoch == BrinkStorage.restoreEpoch() && intent == playIntentSerial && timeline == timelineSerial && seek == seekIntentSerial)
                    }
                }.awaitResult() ?: error("Library changed")
                val accepted = response.entries.filter { entry ->
                    entry.status == club.cred.brink.wear.protocol.BrinkPeerStatus.Ok &&
                        request.changes.any { it.dirty && it.id == entry.id }
                }
                if (accepted.isNotEmpty()) BrinkGoogleSync.playbackChanged(applicationContext)
                if (!closing && !player.playWhenReady && currentId == player.currentMediaItem?.mediaId && intent == playIntentSerial &&
                    timeline == timelineSerial && seek == seekIntentSerial && epoch == BrinkStorage.restoreEpoch()) {
                    if (accepted.any { it.id == currentId }) refreshPausedPosition(player)
                }
                result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS, android.os.Bundle().apply {
                    putByteArray("response", club.cred.brink.wear.protocol.BrinkWearPeerCodec.response(response))
                }))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: Exception) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)) }
        }
        return result
    }
    private fun headphone(action: BrinkHeadphoneAction) {
        if (action.seeks) seekIntentSerial++
        headphoneControls?.handle(action)
    }
    /** iPhone headphone actions beyond skip and bookmark. Chapters load on demand, so a press costs nothing until used. */
    private fun headphoneSpecial(action: BrinkHeadphoneAction) {
        val player = engine ?: return
        if (closing || BrinkStorage.restoring) return
        val id = player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: return
        val app = this
        when (action) {
            BrinkHeadphoneAction.PlayPause -> session?.player?.let { if (it.isPlaying) it.pause() else it.play() }
            BrinkHeadphoneAction.PlayNext -> runMenuAction(BrinkPlayerMenuAction.NextEpisode)
            BrinkHeadphoneAction.Download -> {
                val epoch = BrinkStorage.restoreEpoch()
                observe(BrinkPersistenceExecutor.mutate(app, epoch) {
                    val episode = BrinkCatalogStore.episode(app, id) ?: return@mutate false
                    if (!BrinkPublisherVideo.canDownload(episode) || !episode.audio.startsWith("https://")) return@mutate false
                    if (BrinkDownloads(app).lookup(id) != null) return@mutate false
                    BrinkArchiveStore(app).unarchive(listOf(id)); BrinkDownloads(app).request(episode); true
                })
            }
            BrinkHeadphoneAction.PreviousChapter, BrinkHeadphoneAction.NextChapter -> serviceScope.launch {
                val duration = player.duration
                val chapters = runCatching { withContext(Dispatchers.IO) {
                    BrinkCatalogStore.episode(app, id)?.let { BrinkRepository(app).chapters(it) }
                } }.getOrNull().orEmpty()
                if (closing || engine !== player || player.currentMediaItem?.mediaId != id) return@launch
                val position = player.currentPosition.coerceAtLeast(0)
                val target = BrinkHeadphoneChapterPolicy.target(BrinkChapterTimeline(chapters, duration), position,
                    next = action == BrinkHeadphoneAction.NextChapter)
                // No chapters: behave as the skip buttons do rather than doing nothing.
                if (target == null) headphone(if (action == BrinkHeadphoneAction.NextChapter) BrinkHeadphoneAction.SkipForward else BrinkHeadphoneAction.SkipBack)
                else { seekIntentSerial++; seekCurrent(player, target) }
            }
            else -> Unit
        }
    }
    private fun unarchivedItem(item: androidx.media3.common.MediaItem): androidx.media3.common.MediaItem {
        if (item.mediaMetadata.extras?.getBoolean("brink.archived") != true) return item
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
            .setExtras(android.os.Bundle(item.mediaMetadata.extras).apply { putBoolean("brink.archived", false) }).build()).build()
    }
    private fun deferArchivedPlay(player: Player): Boolean {
        val item = player.currentMediaItem ?: return false
        if (item.mediaMetadata.extras?.getBoolean("brink.archived") != true) return false
        val epoch = BrinkStorage.restoreEpoch(); val token = playIntentSerial
        val request = libraryCallback?.generation
        BrinkPersistenceExecutor.mutate(this, epoch) {
            if (closing || token != playIntentSerial || request != libraryCallback?.generation) false
            else { BrinkArchiveStore(this).unarchive(listOf(item.mediaId)); true }
        }.whenComplete { saved, failure -> handler.post {
            if (failure != null) { logFailure(failure); return@post }
            if (saved == true && !closing && token == playIntentSerial && request == libraryCallback?.generation &&
                epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring && player.currentMediaItem?.mediaId == item.mediaId) {
                val current = player.currentMediaItem ?: return@post
                player.replaceMediaItem(player.currentMediaItemIndex, unarchivedItem(current))
                session?.player?.play()
            }
        } }
        return true
    }
    private var meteredNotice = false

    private suspend fun watchMeteredPlayback(player: Player) {
        val watcher = club.cred.brink.thirdparty.PocketCastsMeteredSwitch()
        fun eligible(): Boolean {
            val active = session
            return !closing && !BrinkStorage.restoring && player.isPlaying && effectivePlaybackSettings().warnBeforeStreaming &&
                player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL &&
                player.currentMediaItem?.localConfiguration?.uri?.let(BrinkAudioCachePolicy::remote) == true &&
                resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK != android.content.res.Configuration.UI_MODE_TYPE_CAR &&
                active?.connectedControllers?.none { active.isAutomotiveController(it) || active.isAutoCompanionController(it) } != false
        }
        BrinkConnectivity.metered.collect { metered ->
            if (metered == null) return@collect
            val item = player.currentMediaItem
            val transition = transitionSerial
            val onlineStream = metered && eligible() && item != null && withContext(Dispatchers.IO) {
                val source = item.localConfiguration ?: return@withContext false
                runCatching {
                    !BrinkAudioCache.fullyCached(source.uri, source.customCacheKey) &&
                        downloadSources.value.completedCopy(item.mediaId) == null
                }.getOrDefault(false)
            }
            if (watcher.changed(metered, item?.mediaId, onlineStream && transition == transitionSerial &&
                    BrinkConnectivity.metered.value == true && eligible()) && item != null) {
                player.pause()
                if (cacheRequestedId != null) {
                    BrinkWholeEpisodeCache.cancel(this)
                    cacheRequestedId = null
                }
                meteredNotice = BrinkPlaybackPrompt.post(this, item.mediaId, item.mediaMetadata.title, metered = true)
                if (!meteredNotice)
                    android.widget.Toast.makeText(this, R.string.brink_metered_paused, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Opt-in: prefetch the rest of a streamed episode into the bounded stream cache on unmetered/allowed networks. */
    private fun requestWholeEpisodeCache() {
        val player = engine ?: return
        val item = player.currentMediaItem ?: return
        if (closing || !player.isPlaying || !currentPlaybackSettings().cacheWholeEpisode || item.mediaId == cacheRequestedId) return
        val source = item.localConfiguration ?: return
        val uri = source.uri
        if (!BrinkAudioCachePolicy.remote(uri) || BrinkPublisherVideo.isHls(uri.toString(), source.mimeType.orEmpty())) return
        cacheRequestedId = item.mediaId
        BrinkWholeEpisodeCache.request(this, item.mediaId, uri.toString())
    }

    private fun updatePublisherAudioMode() {
        publisherAudioModeJob?.cancel()
        val player = engine ?: return
        if (closing || advancing || BrinkStorage.restoring ||
            player.deviceInfo.playbackType != androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL) return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        if (!BrinkAudioCachePolicy.remote(uri)) return
        val audioOnly = effectivePlaybackSettings().videoAsAudio
        val wasAlternate = item.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true
        if (wasAlternate != audioOnly) return
        val epoch = BrinkStorage.restoreEpoch()
        val timeline = timelineSerial
        val transition = transitionSerial
        val intent = playIntentSerial
        publisherAudioModeJob = serviceScope.launch {
            val replacement = try { resolveEpisode(item.mediaId, allowVideo = !audioOnly)?.first }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null } ?: return@launch
            val isAlternate = replacement.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true
            if (isAlternate == wasAlternate || replacement.localConfiguration?.uri == uri ||
                closing || advancing || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() ||
                timeline != timelineSerial || transition != transitionSerial || intent != playIntentSerial ||
                player.currentMediaItem?.mediaId != item.mediaId || player.currentMediaItem?.localConfiguration?.uri != uri ||
                audioOnly != effectivePlaybackSettings().videoAsAudio ||
                player.deviceInfo.playbackType != androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL) return@launch

            // Keep the queue and continue from the latest position, even if the user sought during the read.
            val index = player.currentMediaItemIndex
            val position = player.currentPosition.coerceAtLeast(0)
            val prepared = player.playbackState != Player.STATE_IDLE || player.playerError != null || player.playWhenReady
            player.replaceMediaItem(index, replacement)
            player.seekTo(index, position)
            if (prepared) player.prepare()
        }
    }

    private fun recoverPublisherAudio(player: Player, error: androidx.media3.common.PlaybackException) {
        if (closing || advancing || BrinkStorage.restoring || publisherFallbackJob?.isActive == true ||
            player.deviceInfo.playbackType != androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL) return
        val item = player.currentMediaItem ?: return
        if (item.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) != true) return
        val source = item.localConfiguration ?: return
        val url = source.uri.toString()
        if (!BrinkPublisherVideo.isHls(url, source.mimeType.orEmpty())) return
        val epoch = BrinkStorage.restoreEpoch()
        val transition = transitionSerial
        publisherFallbackJob = serviceScope.launch {
            val episode = try { BrinkPersistenceExecutor.submit {
                BrinkCatalogStore.preview(this@BrinkPlaybackService, item.mediaId)
            }.awaitResult() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return@launch
            if (!BrinkPublisherVideo.canFallBack(episode, url) || closing || advancing || BrinkStorage.restoring ||
                epoch != BrinkStorage.restoreEpoch() || transition != transitionSerial || player.playerError !== error ||
                player.deviceInfo.playbackType != androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL ||
                player.currentMediaItem?.localConfiguration?.uri != source.uri) return@launch
            val index = player.currentMediaItemIndex
            val position = player.currentPosition.coerceAtLeast(0)
            val metadata = item.mediaMetadata.buildUpon().setExtras(android.os.Bundle(item.mediaMetadata.extras).apply {
                remove(BrinkPublisherVideo.ITEM_ALTERNATE)
            }).build()
            val audio = episodeMediaItem(this@BrinkPlaybackService, episode, preferPublisherVideo = false)
                .buildUpon().setMediaMetadata(metadata).build()
            player.replaceMediaItem(index, audio)
            player.seekTo(index, position)
            player.prepare()
        }
    }
    private fun scheduleWholeEpisodeCache() {
        handler.removeCallbacks(wholeEpisodeCacheStart)
        val player = engine
        val eligible = !closing && player?.isPlaying == true && currentPlaybackSettings().cacheWholeEpisode
        if (cacheRequestedId != null && (!eligible || player?.currentMediaItem?.mediaId != cacheRequestedId)) {
            BrinkWholeEpisodeCache.cancel(this)
            cacheRequestedId = null
        }
        if (eligible && cacheRequestedId == null)
            handler.postDelayed(wholeEpisodeCacheStart, 3_000)
    }
    /** Pocket Casts continuous playback: when Up Next is exhausted, continue within the last played list. */
    /** [cleared]: Mark as played removed the last episode from the player; else it reached its end and stays ENDED. */
    private fun continueAfterQueue(player: Player, finishedId: String, completion: CompletableFuture<Boolean>, sleepSerial: Long,
        cleared: Boolean = false) {
        if (sleepSerial != sleepStopSerial || (!cleared && !player.playWhenReady) || !currentPlaybackSettings().autoPlayOnEmpty) return
        val epoch = BrinkStorage.restoreEpoch(); val owner = timelineSerial; val intent = playIntentSerial
        val request = libraryCallback?.generation
        fun current() = !closing && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && owner == timelineSerial &&
            intent == playIntentSerial && request == libraryCallback?.generation && sleepSerial == sleepStopSerial &&
            if (cleared) player.currentMediaItem == null
            else player.playbackState == Player.STATE_ENDED && player.currentMediaItem?.mediaId == finishedId
        autoPlayJob?.cancel()
        autoPlayJob = serviceScope.launch {
            try {
                if (completion.awaitResult() != true || !current()) return@launch
                val task = currentCoroutineContext()
                val app = this@BrinkPlaybackService
                val chosen = BrinkPersistenceExecutor.submit {
                    BrinkStorage.transaction(app) {
                        if (BrinkNamedQueues.mixActive(app)) return@transaction null
                        val source = BrinkAutoPlaySourceStore.read(app)
                        val episode = BrinkAutoPlaySelector(app).next(source, finishedId) { task.ensureActive() } ?: return@transaction null
                        val progress = BrinkProgress(app).snapshot()
                        val item = BrinkAutoBrowseRepository(app).resolveAvailable(listOf(episode.id), progress).firstOrNull() ?: return@transaction null
                        item to (progress.resumes[episode.id]?.positionMs ?: 0L)
                    }
                }.awaitResult() ?: return@launch
                if (!current()) return@launch
                val (item, saved) = chosen
                val show = showSettings[item.mediaMetadata.extras?.getString("brink.showId")] ?: BrinkShowPreferences()
                lastId = ""; wasPlaying = false; lastTick = SystemClock.elapsedRealtime()
                player.setMediaItems(listOf(item), 0, BrinkShowPlaybackPolicy.initialPosition(saved, show.skipIntroSeconds))
                player.prepare(); player.play()
                checkpoint(force = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { android.util.Log.w("BrinkPlayback", "Continuous playback stopped at the end of Up Next", failure) }
        }
    }

    private fun startSessionPlayback(player: Player, explicitStart: Boolean = false) {
        if (!player.isPlaying) playRequestedAt = SystemClock.elapsedRealtime()
        playIntentSerial++
        if (BrinkStorage.restoring || (!explicitStart && deferArchivedPlay(player))) return
        sleepTimer?.onPlay()
        // Retrying a failed source is not replay or resume rewind. Media3 retains the current item and seek.
        if (BrinkPlaybackActionPolicy.shouldApplyResumePolicy(explicitStart, failed = player.playerError != null)) {
            // The last episode ended, and an episode is now waiting after it (added by hand, or by Automatic Up Next
            // overnight). Play continues with it, as a natural end does; it used to restart the finished episode and
            // clear its played mark while the new one waited behind it.
            if (player.playbackState == Player.STATE_ENDED && player.currentMediaItemIndex + 1 < player.mediaItemCount) {
                val moved = runMenuAction(BrinkPlayerMenuAction.MarkPlayed, play = true)
                if (!moved.isDone || runCatching { moved.get().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS }.getOrDefault(false)) return
            }
            player.currentMediaItem?.mediaId?.let { id ->
                // An episode marked played inside its window keeps its place when paused and resumed there.
                if (player.playbackState == Player.STATE_ENDED || (id != windowCompletedId && persistence.isCompleted(id))) {
                    observe(persistence.replay(BrinkStorage.restoreEpoch(), id))
                    seekCurrent(player, 0)
                    if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) player.prepare()
                }
            }
            var resumeAt = player.currentPosition
            if (pausedId == player.currentMediaItem?.mediaId && pauseSeekSerial == seekIntentSerial && pauseAt > 0) {
                resumeAt = BrinkShowPlaybackPolicy.resumePosition(player.currentPosition,
                    SystemClock.elapsedRealtime() - pauseAt, currentShowSettings().resumeRewind)
            }
            // A show's Rewind on Resume On/Off overrides the app-wide switch; the rewind amounts stay app-wide.
            val resumeSettings = effectivePlaybackSettings()
            if (pauseRecord != null && resumeSettings.intelligentResumption && player.playbackState != Player.STATE_ENDED) {
                resumeAt = minOf(resumeAt, BrinkIntelligentResumption.resumePosition(pauseRecord,
                    player.currentMediaItem?.mediaId, player.currentPosition, System.currentTimeMillis(),
                    soughtSincePause = pausedId == player.currentMediaItem?.mediaId && pauseSeekSerial != seekIntentSerial,
                    settings = resumeSettings))
            }
            if (resumeAt != player.currentPosition) seekCurrent(player, resumeAt)
        }
        if (pauseRecord != null) {
            pauseRecord = null
            BrinkPersistenceExecutor.mutate(this, BrinkStorage.restoreEpoch()) { BrinkPauseRecordStore.clear(this) }
        }
        pauseAt = 0; pausedId = null
        if (player.playbackState == Player.STATE_IDLE && player.currentMediaItem != null) player.prepare()
        player.play()
    }

    override fun onCreate() {
        super.onCreate()
        BrinkLinkedLibrary.service = java.lang.ref.WeakReference(this)
        if (BrinkClosedBeta.expired()) {
            stopSelf()
            return
        }
        serviceScope.launch {
            var seen = false
            BrinkPlusAccess.unlocked.collect {
                if (seen) handler.post { loadPublisherAds(force = true) }
                seen = true
            }
        }
        if (BrinkClosedBeta.enabled) serviceScope.launch {
            BrinkClosedBeta.awaitExpiry()
            engine?.pause()
            checkpoint(force = true)
            // Disconnect existing widget, headset, Wear and car media controllers, not just new ones.
            session?.player?.let(BrinkDevices::detach)
            session?.release()
            session = null
            stopSelf()
        }
        val constrained = BrinkDeviceProfile.from(this).constrained
        val local = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(BrinkMediaSourceResolver.factory(this, downloadSources,
                onCopy = { id, copy -> handler.post { resolvedDownload(id, copy) } }) { id, isLocal ->
                sourceKinds.record(id, isLocal); handler.post(::applyWakeMode)
            })
            .setLoadControl(brinkPlaybackLoadControl(constrained))
            .build().apply {
            if (constrained) trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setMaxVideoSize(854, 480).setMaxVideoBitrate(1_500_000).build()
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_NETWORK)
        }
        localEngine = local
        serviceScope.launch(Dispatchers.IO) {
            BrinkAudioCache.warm(applicationContext)
            runCatching { downloadSources.value }
        }
        val player = BrinkCast.player(this, local)
        engine = player
        if (android.os.Build.VERSION.SDK_INT >= 37) serviceScope.launch {
            val prefs = BrinkOutputHistory.preferences(applicationContext)
            if (!closing) {
                val suggestions = BrinkOutputSuggestions(applicationContext, player, serviceScope, prefs)
                releaseOutputSuggestions = suggestions::release
                suggestions.start()
            }
        }
        serviceScope.launch { watchMeteredPlayback(player) }
        alwaysFocus = BrinkAlwaysPlayFocus(this, local, handler)
        statsRecorder = BrinkListeningStatsRecorder(this, player, handler)
        BrinkPersistenceExecutor.submit { BrinkPauseRecordStore.read(this) }.whenComplete { record, _ ->
            handler.post { if (!closing && !pauseRecordLoaded) { pauseRecord = record; pauseRecordLoaded = true } }
        }
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun play() = startSessionPlayback(player)
            override fun pause() {
                playRequestedAt = 0
                playIntentSerial++
                alwaysFocus?.onUserPause()
                if (player.playWhenReady) {
                    pauseAt = SystemClock.elapsedRealtime(); pausedId = player.currentMediaItem?.mediaId; pauseSeekSerial = seekIntentSerial
                    pausedId?.let { id ->
                        val record = BrinkPauseRecord(id, player.currentPosition.coerceAtLeast(0), System.currentTimeMillis())
                        pauseRecord = record; pauseRecordLoaded = true
                        BrinkPersistenceExecutor.mutate(this@BrinkPlaybackService, BrinkStorage.restoreEpoch()) { BrinkPauseRecordStore.write(this@BrinkPlaybackService, record) }
                    }
                }
                super.pause()
            }
            override fun getSeekBackIncrement(): Long {
                val show = currentShowSettings()
                return (if (show.hasCustomSkipIntervals) show.skipBackSeconds else currentPlaybackSettings().skipBackSeconds) * 1000L
            }
            override fun getSeekForwardIncrement(): Long {
                val show = currentShowSettings()
                return (if (show.hasCustomSkipIntervals) show.skipForwardSeconds else currentPlaybackSettings().skipForwardSeconds) * 1000L
            }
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
            // Lock screen, notification and car artwork follow the listener's choice; the app UI is unaffected.
            override fun getMediaMetadata(): androidx.media3.common.MediaMetadata = super.getMediaMetadata().let { metadata ->
                val shown = if (showLockScreenArtwork) metadata else metadata.buildUpon().setArtworkUri(null).setArtworkData(null, null).build()
                // iPhone Legacy Bluetooth: older car stereos get title, show and artwork only, no extra text.
                if (!legacyBluetoothDetails) shown else shown.buildUpon().setSubtitle(null).setDescription(null)
                    .setExtras(null).build()
            }
            // Headset keys run the headphone mapping in the session callback (onMediaButtonEvent). Transport
            // controls (lock screen, notification, other apps) skip as labelled.
            override fun seekToNext() { seekForward() }
            override fun seekToNextMediaItem() { seekToNext() }
            override fun seekToPrevious() { seekBack() }
            override fun seekToPreviousMediaItem() { seekToPrevious() }
            override fun seekTo(positionMs: Long) { seekIntentSerial++; seekCurrent(player, positionMs) }
            /**
             * A pick from a queue list (Android Auto's queue, another app's) plays that episode as Play does: the
             * others stay in Up Next, a half-played one waits at its top, and it resumes. A plain jump made the
             * episodes before it "past" items, gone from Up Next, and started it from 0:00.
             */
            fun playWaiting(mediaItemIndex: Int, positionMs: Long): Boolean {
                if (player.currentMediaItem == null || mediaItemIndex <= player.currentMediaItemIndex || mediaItemIndex >= player.mediaItemCount) return false
                val id = player.getMediaItemAt(mediaItemIndex).mediaId.takeIf { it.isNotBlank() } ?: return false
                val epoch = BrinkStorage.restoreEpoch()
                episodeCommand(if (positionMs > 0) BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayFrom, id, epoch, positionMs.coerceAtMost(360_000_000L))
                    else BrinkEpisodeCommands.args(BrinkEpisodeCommand.Play, id, epoch))
                return true
            }
            override fun seekToDefaultPosition(mediaItemIndex: Int) {
                if (!playWaiting(mediaItemIndex, C.TIME_UNSET)) { seekIntentSerial++; super.seekToDefaultPosition(mediaItemIndex) }
            }
            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                if (!playWaiting(mediaItemIndex, positionMs)) { seekIntentSerial++; super.seekTo(mediaItemIndex, positionMs) }
            }
            override fun clearMediaItems() {
                // Even clearing an already empty player revokes ownership of a pending startup plan.
                timelineSerial++; explicitlyCleared = true
                super.clearMediaItems()
                checkpoint()
            }
        }
        headphoneControls = BrinkHeadphoneControls(this, player, { currentPlaybackSettings() },
            { effectivePlaybackSettings().let { it.skipBackSeconds to it.skipForwardSeconds } }, serviceScope, ::headphoneSpecial)
        libraryCallback = BrinkAutoLibraryCallback(this, serviceScope, { allowVideo ->
            val empty = engine?.currentMediaItem == null
            val owner = timelineSerial; val intent = playIntentSerial; val request = libraryCallback?.generation
            persistence.restorePlan(includeDetachedQueue = true, drainAutoQueue = empty, allowVideo = allowVideo) {
                !closing && owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation
            }
        },
            { playIntentSerial }, { closing }, ::restoreQueueHistory, ::sortQueue, ::playerMenuCommand, ::mediaAction,
            { episodeCommand(it) }, ::wearSyncCommand, ::publisherAdCommand, carQueue = { episodeCommand(it, allowVideo = false) },
            mediaKey = { code ->
                // The playing show's own headphone buttons win over the app-wide ones.
                val settings = effectivePlaybackSettings()
                headphone(if (code == android.view.KeyEvent.KEYCODE_MEDIA_NEXT) settings.headphoneNext else settings.headphonePrevious)
                true
            })
        libraryCallback?.lockScreenScrub = { currentPlaybackSettings().lockScreenScrub }
        session = MediaLibrarySession.Builder(this, sessionPlayer, requireNotNull(libraryCallback))
            .setCommandButtonsForMediaItems(BrinkCarBrowseAction.entries.map { it.button(this) })
            .apply {
                if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)) {
                    setSessionActivity(android.app.PendingIntent.getActivity(this@BrinkPlaybackService, 0x4252,
                        BrinkLauncherShortcuts.intent(this@BrinkPlaybackService, BrinkShortcutTarget.Player),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE))
                }
            }.build()
        if (android.os.Build.VERSION.SDK_INT >= 37) setListener(object : androidx.media3.session.MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                val item = player.currentMediaItem ?: return
                if (closing || BrinkStorage.restoring || !player.playWhenReady || isPlaybackOngoing) return
                sessionPlayer.pause()
                BrinkPlaybackPrompt.post(this@BrinkPlaybackService, item.mediaId, item.mediaMetadata.title)
            }
        })
        sleepTimer = BrinkSleepTimerController(this, player, serviceScope, pauseForSleep = {
            sleepStopSerial++
            sessionPlayer.pause()
        }).also { it.reload() }
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                recoverPublisherAudio(player, error)
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { timelineSerial++; publishDownloadProtection(); scheduleAutoQueueDrain() }
            override fun onEvents(player: Player, events: Player.Events) {
                val playbackChanged = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)
                val playheadChanged = playbackChanged || events.contains(Player.EVENT_POSITION_DISCONTINUITY)
                if (playheadChanged) {
                    BrinkPlayerWidgets.publish(this@BrinkPlaybackService, widgetState(player))
                    BrinkWearRemoteUpdates.changed()
                }
                if (playbackChanged) {
                    if (meteredNotice && (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || player.isPlaying)) {
                        meteredNotice = false
                        BrinkPlaybackPrompt.clearMetered(this@BrinkPlaybackService)
                    }
                    refreshMediaButtons()
                    // Only queue/item changes affect car browse lists (upnext/recent/continue); play/pause/buffering do not.
                    if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                        handler.removeCallbacks(notifyBrowsers); handler.postDelayed(notifyBrowsers, 750)
                    }
                    scheduleAutoQueueDrain()
                }
                if (!persistenceReady && !BrinkStorage.restoring && player.currentMediaItem != null) persistenceReady = true
                // Cue, metadata and track updates can arrive repeatedly while playing. The
                // ticker saves between real playback events such as pauses, seeks and transitions.
                if (playheadChanged) checkpoint()
                if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    releaseLive?.cancel()
                    if (player.playWhenReady && liveConnection?.isActive != true) {
                        liveConnection = serviceScope.launch { BrinkGoogleSync.listen(applicationContext) }
                    } else if (!player.playWhenReady) releaseLive = serviceScope.launch {
                        // Let the pause confirmation reach the coordinator before releasing a background player.
                        delay(5_000)
                        liveConnection?.cancel()
                    }
                }
                if (player.isPlaying && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)) BrinkGoogleSync.publishPlayback()
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) scheduleWholeEpisodeCache()
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying && !closing) {
                    handler.removeCallbacks(ticker); handler.postDelayed(ticker, 2_000)
                }
                // Seeks, speed changes and resume move the next skipped chapter and ad boundary.
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                    if (player.isPlaying && !closing && chapterSkips.isNotEmpty()) {
                        handler.removeCallbacks(chapterSkipTick); handler.post(chapterSkipTick)
                    }
                    armPublisherAds()
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                alwaysFocus?.onPlayWhenReadyChanged(playWhenReady)
            }
            // Once audio is actually playing, an ending is a real one: never pull it back 30 s.
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncListeningTools()
                if (isPlaying && player.currentPosition > 0) resumeClampId = null
                if (isPlaying && !closing && !BrinkStorage.restoring) {
                    val id = player.currentMediaItem?.mediaId
                    if (id != null && id != lastUnfinishedSwitchId) {
                        lastUnfinishedSwitchId = id
                        val app = applicationContext
                        BrinkPersistenceExecutor.submit { BrinkRetentionMaintenance.archiveUnfinishedOnSameShowSwitch(app, id) }
                    }
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                syncListeningTools()
                autoPlayJob?.cancel(); autoPlayJob = null
                applyWakeMode()
                loadChapterSkips()
                loadPublisherAds()
                publishDownloadProtection()
                sleepTimer?.onTransition(mediaItem?.mediaId, reason)
                val token = ++transitionSerial
                // Checked once the real file length is known (iPhone 12-12): see clampResumeAtEnd.
                resumeClampId = mediaItem?.mediaId
                outroAppliedId = null; pauseAt = 0; pausedId = null; windowCompletedId = null
                applyEffects()
                if (BrinkStorage.restoring || !persistenceReady || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    advancing = false
                    return
                }
                // Shuffle pre-selects what follows the new episode, so Up Next shows the real next item.
                shuffleNext(player)
                advancePlayback(player, mediaItem?.mediaId, token)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                val sleepSerial = sleepStopSerial
                if ((playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) && clampResumeAtEnd(player)) return
                if (playbackState == Player.STATE_ENDED) sleepTimer?.onEnded()
                if (!closing && !BrinkStorage.restoring && persistenceReady && playbackState == Player.STATE_ENDED) {
                    player.currentMediaItem?.mediaId?.let { id ->
                        val completion = persistence.complete(BrinkStorage.restoreEpoch(), id, player.currentPosition.coerceAtLeast(0))
                        observe(completion)
                        continueAfterQueue(player, id, completion, sleepSerial)
                    }
                }
            }
        })
        local.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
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
            try {
                restoreSession(player)
                persistenceReady = true
                playbackInitialized.complete(true)
                if (!closing) attachRemote(sessionPlayer)
                scheduleAutoQueueDrain()
            } catch (cancelled: CancellationException) { playbackInitialized.cancel(cancelled); throw cancelled }
            catch (failure: Exception) { playbackInitialized.complete(false); logFailure(failure) }
        }
        serviceScope.launch {
            var previous = BrinkStorage.uiRevision.value
            BrinkStorage.uiRevision.collect { revision ->
                if (revision.handoff != previous.handoff) refreshPausedPosition(player)
                if (revision.catalog != previous.catalog || revision.settings != previous.settings ||
                    revision.playback != previous.playback || revision.progress != previous.progress && !player.playWhenReady ||
                    revision.archive != previous.archive || revision.downloads != previous.downloads) {
                    handler.removeCallbacks(notifyBrowsers)
                    handler.postDelayed(notifyBrowsers, 750)
                }
                previous = revision
            }
        }
        BrinkShowPreferencesEvents.addRestoreListener(showRestoreListener)
        BrinkPersistenceExecutor.submit {
            BrinkStorage.warmPreferences(applicationContext, BrinkApplication.PLAYBACK_PREFERENCE_FAMILIES)
        }.whenComplete { _, _ ->
            handler.post {
                if (closing) return@post
                preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
                progressPreferences.registerOnSharedPreferenceChangeListener(progressListener)
                chapterSkipPreferences.registerOnSharedPreferenceChangeListener(chapterSkipListener)
                preferencesAttached = true
                reloadShowPreferences()
                installAutoQueueSources()
                applyEffects()
                handler.post(ticker)
            }
        }
    }
    private fun observe(future: CompletableFuture<*>) {
        future.whenComplete { _, failure -> if (failure != null) logFailure(failure) }
    }
    private fun logFailure(failure: Throwable) {
        android.util.Log.e("BrinkPlayback", "Playback persistence failed; previous committed state retained", failure)
    }
    /** Pocket Casts "Hide notification on pause": remove the paused notification instead of keeping it. */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val player = engine
        if (player != null && !player.playWhenReady && player.playbackState != Player.STATE_BUFFERING &&
            currentPlaybackSettings().hideNotificationOnPause) {
            androidx.core.app.NotificationManagerCompat.from(this).cancel(androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
            return
        }
        super.onUpdateNotification(session, startInForegroundRequired)
    }
    // Authentication is asynchronous in onConnectAsync; returning a session here must stay fast.
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session.takeUnless { BrinkClosedBeta.expired() }
    private fun widgetState(player: Player): BrinkWidgetLiveState {
        val item = player.currentMediaItem
        return BrinkWidgetLiveState(
            episodeId = item?.mediaId, title = item?.mediaMetadata?.title?.toString().orEmpty(),
            showTitle = item?.mediaMetadata?.artist?.toString().orEmpty(),
            positionMs = player.currentPosition.coerceAtLeast(0), durationMs = player.duration.coerceAtLeast(0),
            playbackState = player.playbackState, playWhenReady = player.playWhenReady,
            error = player.playerError != null, restoreEpoch = BrinkStorage.restoreEpoch(),
            isPlaying = player.isPlaying, playbackSpeed = player.playbackParameters.speed,
            upcoming = if (item == null) emptyList() else List((player.mediaItemCount - player.currentMediaItemIndex - 1).coerceIn(0, 3)) {
                player.getMediaItemAt(player.currentMediaItemIndex + 1 + it).mediaId
            })
    }
    override fun onDestroy() {
        flipPause.watch(false)
        captures.prepare(null)
        session?.player?.let(BrinkDevices::detach)
        if (BrinkLinkedLibrary.service.get() === this) BrinkLinkedLibrary.service.clear()
        if (engine == null && BrinkClosedBeta.expired()) {
            serviceScope.cancel()
            super.onDestroy()
            return
        }
        checkpoint()
        closing = true
        if (cacheRequestedId != null) BrinkWholeEpisodeCache.cancel(this)
        BrinkPlayerWidgets.serviceStopped(this, engine?.let(::widgetState))
        sleepTimer?.close(); sleepTimer = null
        releaseOutputSuggestions?.invoke(); releaseOutputSuggestions = null
        headphoneControls?.release(); headphoneControls = null
        alwaysFocus?.release(); alwaysFocus = null
        statsRecorder?.release(); statsRecorder = null
        if (preferencesAttached) chapterSkipPreferences.unregisterOnSharedPreferenceChangeListener(chapterSkipListener)
        chapterSkipJob?.cancel(); chapterSkipJob = null
        publisherAdJob?.cancel(); publisherAdJob = null
        autoPlayJob?.cancel(); autoPlayJob = null
        BrinkShowPreferencesEvents.removeRestoreListener(showRestoreListener)
        serviceScope.cancel()
        handler.removeCallbacksAndMessages(null)
        if (preferencesAttached) {
            preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            progressPreferences.unregisterOnSharedPreferenceChangeListener(progressListener)
        }
        showStore?.preferences?.unregisterOnSharedPreferenceChangeListener(showPreferenceListener)
        unregisterAutoQueueSources(autoQueueSources); autoQueueSources = null
        session?.run { player.release(); release() } ?: engine?.release()
        runCatching { localEngine?.release() } // CastPlayer releases its local player too; a second release is a no-op.
        session = null; engine = null; localEngine = null; libraryCallback = null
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
