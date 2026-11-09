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

/** Player access stays on main. Catalog decoding and ordered durable checkpoints never run there. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BrinkPlaybackService : MediaLibraryService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaLibrarySession? = null
    private var libraryCallback: BrinkAutoLibraryCallback? = null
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
    @Volatile private var timelineSerial = 0L
    @Volatile private var transitionSerial = 0L
    @Volatile private var playIntentSerial = 0L
    private var playRequestedAt = 0L
    @Volatile private var seekIntentSerial = 0L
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
            "followed" -> scheduleAutoQueueDrain()
        }
    }
    private val progressListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "revision" && !closing) { observe(persistence.refreshProgress()); scheduleAutoQueueDrain() }
    }
    /** Resolve history on IO, then atomically edit only the pending timeline on the service looper. */
    private fun restoreQueueHistory(args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
        val result = com.google.common.util.concurrent.SettableFuture.create<androidx.media3.session.SessionResult>()
        val id = args.getString("entry").orEmpty()
        val generation = args.getString("generation").orEmpty()
        val epoch = args.getLong("epoch", -1)
        if (id.length !in 1..100 || generation.length !in 1..100 || closing || !persistenceReady || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) {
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
        val before = if (current == null) null else (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        serviceScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) { BrinkQueueHistoryStore.load(this@BrinkPlaybackService, id, generation) }
                    ?: error("Queue history is no longer available")
                val items = ArrayList<androidx.media3.common.MediaItem>()
                val resolver = BrinkAutoBrowseRepository(this@BrinkPlaybackService)
                val progress = withContext(Dispatchers.IO) { BrinkProgress(this@BrinkPlaybackService).snapshot() }
                var missing = 0
                var resolvedBytes = 0L
                for (chunk in snapshot.pendingIds.filter { it != current }.chunked(100)) {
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
                val accepted = BrinkPersistenceExecutor.submit {
                    if (!BrinkQueueHistoryStore.isCurrent(this@BrinkPlaybackService, generation, epoch)) false to false else {
                        val previous = before ?: BrinkPlaybackStore(this@BrinkPlaybackService).snapshot().queue
                        val capture = BrinkQueueHistoryStore.capture(this@BrinkPlaybackService, "Before restoring queue", previous, epoch)
                        BrinkQueueHistoryStore.isCurrent(this@BrinkPlaybackService, generation, epoch) to
                            (capture != BrinkQueueHistoryCapture.Failed && capture != BrinkQueueHistoryCapture.TooLarge)
                    }
                }.awaitResult()
                check(accepted.first && stillCurrent()) { "Queue changed" }
                if (current == null) {
                    val written = BrinkPersistenceExecutor.mutate(this@BrinkPlaybackService, epoch) {
                        check(BrinkQueueHistoryStore.isCurrent(this@BrinkPlaybackService, generation, epoch))
                        check(BrinkQueueHistoryStore.invalidationSerial() == historySerial && BrinkStorage.playbackRevision().playback == coldRevision)
                        check(playIntentSerial == intent && libraryCallback?.generation == request)
                        check(BrinkPlaybackStore(this@BrinkPlaybackService).snapshot().currentId == null)
                        BrinkPlaybackStore(this@BrinkPlaybackService).detachedQueue(items.map { it.mediaId })
                    }.awaitResult()
                    check(written != null && !closing && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring) { "Queue changed" }
                } else {
                    val start = player.currentMediaItemIndex + 1
                    if (start < player.mediaItemCount) player.removeMediaItems(start, player.mediaItemCount)
                    if (items.isNotEmpty()) player.addMediaItems(items)
                    checkpoint()
                }
                result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS,
                    android.os.Bundle().apply { putInt("missing", missing); putBoolean("undoSaved", accepted.second) }))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (_: IllegalArgumentException) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_BAD_VALUE,
                android.os.Bundle().apply { putString("message", "This saved queue is too large to restore at once. Your current queue was kept.") })) }
            catch (_: Exception) { result.set(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE)) }
        }
        return result
    }

    private val playerMenuAuthority = BrinkPlayerMenuAuthority()
    private fun playerMenuSource(): BrinkPlayerMenuSource? {
        val player = engine ?: return null
        val id = player.currentMediaItem?.mediaId ?: return null
        if (closing || advancing || !persistenceReady || BrinkStorage.restoring) return null
        val next = (player.currentMediaItemIndex + 1).takeIf { it < player.mediaItemCount }?.let { player.getMediaItemAt(it).mediaId }
        return BrinkPlayerMenuSource(BrinkStorage.restoreEpoch(), id, next, timelineSerial, playIntentSerial,
            seekIntentSerial, transitionSerial, libraryCallback?.generation, BrinkStorage.playbackRevision().library)
    }
    private fun playerMenuCurrent(source: BrinkPlayerMenuSource): Boolean = !closing && !BrinkStorage.restoring &&
        source.epoch == BrinkStorage.restoreEpoch() && source.timeline == timelineSerial && source.intent == playIntentSerial &&
        source.seek == seekIntentSerial && source.transition == transitionSerial && source.request == libraryCallback?.generation &&
        source.library == BrinkStorage.playbackRevision().library

    private fun playerMenuCommand(command: androidx.media3.session.SessionCommand, args: android.os.Bundle):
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
        val resume = player.playWhenReady; val sleepSerial = sleepStopSerial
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
        val libraryVersion = BrinkStorage.playbackRevision().library
        val historyVersion = BrinkQueueHistoryStore.invalidationSerial()
        fun sourceCurrent() = !closing && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
            sortSerial == queueSortSerial && owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation &&
            libraryVersion == BrinkStorage.playbackRevision().library && historyVersion == BrinkQueueHistoryStore.invalidationSerial()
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
                android.os.Bundle().apply { putString("message", "Up Next changed while sorting. Try again.") })) }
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
                    val state = BrinkAutoQueueStore.state(this)
                    val batch = BrinkAutoQueueStore.readBatch(this)
                    val applied = receipt?.takeIf { it.generation == state.generation }?.tokens.orEmpty().toHashSet()
                    val fresh = batch.copy(commands = batch.commands.filterNot { it.token in applied })
                    val followed = preferences.getStringSet("followed", emptySet()).orEmpty()
                    val completed = if (fresh.commands.isEmpty()) emptySet() else progressPreferences.getStringSet("completed", emptySet()).orEmpty()
                    val items = fresh.commands.mapNotNull { command -> BrinkCatalogStore.preview(this, command.episodeId)?.let { episode ->
                        episode.id to episodeMediaItem(this, episode)
                    } }.toMap()
                    val archives = BrinkArchiveStore(this)
                    val archived = fresh.commands.map { it.episodeId }.filterTo(HashSet()) { archives.isArchived(it) }
                    AutoQueueLoad(state, fresh, BrinkAutoQueueEligibility(followed, completed, archived, items.keys, current,
                        pending.toSet(), state.modes, nextAnchor), items, sources.rules.getString("rules", null),
                        sources.events.getLong("revision", 0), sources.events.getString("generation", null),
                        sources.archive.getLong("revision", 0), BrinkStorage.playbackRevision().progress, BrinkStorage.playbackRevision().playback,
                        BrinkStorage.playbackRevision().library)
                }
            }.awaitResult()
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
            val anchorAt = nextAnchor?.let(pending::indexOf)?.takeIf { index -> index >= 0 }?.plus(1) ?: 0
            autoQueueApplying = true
            try {
                if (next.isNotEmpty()) player.addMediaItems(player.currentMediaItemIndex + 1 + anchorAt, next.map { id -> loaded.items.getValue(id) })
                if (last.isNotEmpty()) player.addMediaItems(last.map { id -> loaded.items.getValue(id) })
                autoQueueReceipts.applied(loaded.batch.generation, epoch, merged.handledTokens)
            } finally { autoQueueApplying = false }
            nextAnchor = merged.nextAnchorId
            if (checkpoint()?.awaitResult() != true) return
        }
    }

    private val checkpointRetry = Runnable {
        // Empty/detached queues belong to their ordered store mutations, not this engine retry.
        if (!closing && engine?.currentMediaItem != null) checkpoint(force = true)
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
        val queue = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
            .map { player.getMediaItemAt(it).mediaId }.distinct().filter { it != id }
        if (!wasPlaying && !player.isPlaying && id == lastId && position == lastPosition && queue == lastQueue && !explicitlyCleared && receipt == null && !force) return null
        val update = if (lastId.isNotEmpty() && (wasPlaying || player.isPlaying || lastPosition != position)) {
            PlaybackProgressUpdate(lastId, if (id == lastId) position else lastPosition,
                if (wasPlaying) (now - lastTick).coerceIn(0, 15_000) else 0)
        } else null
        val future = persistence.checkpoint(epoch, update, PlaybackSnapshot(id.takeIf { it.isNotEmpty() }, queue, position), receipt)
        future.whenComplete { applied, failure -> handler.post {
            if (!closing && epoch == BrinkStorage.restoreEpoch()) {
                if (applied == true && failure == null) handler.removeCallbacks(checkpointRetry)
                else if (engine?.currentMediaItem != null) {
                    handler.removeCallbacks(checkpointRetry); handler.postDelayed(checkpointRetry, 2_000)
                }
            }
            if (failure != null) logFailure(failure)
            if (applied == true && receipt != null) { autoQueueReceipts.acknowledge(receipt); scheduleAutoQueueDrain() }
        } }
        explicitlyCleared = false
        lastId = id; lastQueue = queue; lastPosition = position
        lastDuration = player.duration.coerceAtLeast(0); lastTick = now; wasPlaying = player.isPlaying
        return future
    }

    private suspend fun restoreSession(player: ExoPlayer) {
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
    private fun deferArchivedPlay(player: ExoPlayer): Boolean {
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
                player.replaceMediaItem(player.currentMediaItemIndex, current.buildUpon().setMediaMetadata(current.mediaMetadata.buildUpon()
                    .setExtras(android.os.Bundle(current.mediaMetadata.extras).apply { putBoolean("brink.archived", false) }).build()).build())
                session?.player?.play()
            }
        } }
        return true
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
                if (BrinkStorage.restoring || deferArchivedPlay(player)) return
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
                if (player.playbackState == Player.STATE_IDLE && player.currentMediaItem != null) player.prepare()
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
            private fun carRequest(): Boolean {
                val active = session ?: return false
                val caller = active.controllerForCurrentRequest ?: return false
                return active.isAutomotiveController(caller) || active.isAutoCompanionController(caller)
            }
            override fun seekToNext() { if (carRequest()) seekForward() else headphone(playbackSettings.snapshot().headphoneNext) }
            override fun seekToNextMediaItem() { seekToNext() }
            override fun seekToPrevious() { if (carRequest()) seekBack() else headphone(playbackSettings.snapshot().headphonePrevious) }
            override fun seekToPreviousMediaItem() { seekToPrevious() }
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
        libraryCallback = BrinkAutoLibraryCallback(this, serviceScope, {
            val empty = engine?.currentMediaItem == null
            val owner = timelineSerial; val intent = playIntentSerial; val request = libraryCallback?.generation
            persistence.restorePlan(includeDetachedQueue = true, drainAutoQueue = empty) {
                !closing && owner == timelineSerial && intent == playIntentSerial && request == libraryCallback?.generation
            }
        },
            { playIntentSerial }, { closing }, ::restoreQueueHistory, ::sortQueue, ::playerMenuCommand)
        session = MediaLibrarySession.Builder(this, sessionPlayer, requireNotNull(libraryCallback))
            .setSessionActivity(android.app.PendingIntent.getActivity(this, 0x4252,
                BrinkLauncherShortcuts.intent(this, BrinkShortcutTarget.Player),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)).build()
        sleepTimer = BrinkSleepTimerController(this, player, serviceScope, pauseForSleep = {
            sleepStopSerial++
            sessionPlayer.pause()
        }).also { it.reload() }
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { timelineSerial++; publishDownloadProtection(); scheduleAutoQueueDrain() }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                    publishWidgets()
                    session?.let { libraryCallback?.notifyChanged(it) }
                    scheduleAutoQueueDrain()
                }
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
                val receipt = autoQueueReceipts.capture(library)
                persistence.advance(library, previous, previousDuration, elapsed, id, queue, receipt).whenComplete { position, failure ->
                    handler.post {
                        if (closing || token != transitionSerial) return@post
                        advancing = false
                        if (failure == null && position != null && receipt != null) autoQueueReceipts.acknowledge(receipt)
                        scheduleAutoQueueDrain()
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
            try { restoreSession(player); persistenceReady = true; scheduleAutoQueueDrain() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { logFailure(failure) }
        }
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        progressPreferences.registerOnSharedPreferenceChangeListener(progressListener)
        BrinkShowPreferencesEvents.addRestoreListener(showRestoreListener)
        reloadShowPreferences()
        installAutoQueueSources()
        applyEffects(); handler.post(ticker)
    }
    private fun observe(future: CompletableFuture<*>) {
        future.whenComplete { _, failure -> if (failure != null) logFailure(failure) }
    }
    private fun logFailure(failure: Throwable) {
        android.util.Log.e("BrinkPlayback", "Playback persistence failed; previous committed state retained", failure)
    }
    // Authentication is asynchronous in onConnectAsync; returning a session here must stay fast.
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
    private fun publishWidgets() {
        val player = engine ?: return
        val item = player.currentMediaItem
        BrinkPlayerWidgets.publish(this, BrinkWidgetLiveState(
            episodeId = item?.mediaId, title = item?.mediaMetadata?.title?.toString().orEmpty(),
            showTitle = item?.mediaMetadata?.artist?.toString().orEmpty(),
            positionMs = player.currentPosition.coerceAtLeast(0), durationMs = player.duration.coerceAtLeast(0),
            playbackState = player.playbackState, playWhenReady = player.playWhenReady,
            error = player.playerError != null, restoreEpoch = BrinkStorage.restoreEpoch(),
            isPlaying = player.isPlaying, playbackSpeed = player.playbackParameters.speed))
    }
    override fun onDestroy() {
        checkpoint()
        closing = true
        BrinkPlayerWidgets.serviceStopped(this)
        sleepTimer?.close(); sleepTimer = null
        headphoneControls?.release(); headphoneControls = null
        BrinkShowPreferencesEvents.removeRestoreListener(showRestoreListener)
        serviceScope.cancel()
        handler.removeCallbacksAndMessages(null)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        progressPreferences.unregisterOnSharedPreferenceChangeListener(progressListener)
        showStore?.preferences?.unregisterOnSharedPreferenceChangeListener(showPreferenceListener)
        unregisterAutoQueueSources(autoQueueSources); autoQueueSources = null
        session?.run { player.release(); release() }
        session = null; engine = null; libraryCallback = null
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
