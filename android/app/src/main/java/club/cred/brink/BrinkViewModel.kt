package club.cred.brink

import androidx.core.net.toUri

import android.app.Application
import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** [followed]: podcasts the backup follows (-1 when unknown); [shows] counts every stored show, including ones only browsed. */
data class RestorePreview(val shows: Int, val episodes: Int, val bookmarks: Int, val playlists: Int,
    val createdAt: Long, val recovery: Boolean = false, val fromIphone: Boolean = false, val followed: Int = -1)

data class BrinkSubscriptionImportProgress(val total: Int = 0, val processed: Int = 0, val added: Int = 0,
    val alreadyFollowed: Int = 0, val failed: Int = 0, val running: Boolean = false,
    val duplicates: Int = 0, val invalid: Int = 0)

/** Durable app state; publisher and directory responses enrich the same catalog as saved items. */
data class BrinkState(
    val shows: List<Show> = emptyList(), val current: Episode? = null,
    val catalogVersion: Long = 0,
    val liked: Set<String> = emptySet(), val followed: Set<String> = emptySet(),
    val showPreferences: Map<String, BrinkShowPreferences> = emptyMap(),
    val showDisplayVersion: Long = 0,
    val autoQueueVersion: Long = 0,
    val downloadAutomation: BrinkDownloadAutomationSettings = BrinkDownloadAutomationSettings(),
    val skipBackSeconds: Int = 30, val skipForwardSeconds: Int = 30,
    val playlists: List<Playlist> = emptyList(), val playlistEpisodeId: String? = null,
    val folders: List<BrinkFolder> = emptyList(), val smartPlaylists: List<BrinkSmartPlaylist> = emptyList(),
    val archived: Set<String> = emptySet(),
    val retentionSettings: BrinkRetentionSettings = BrinkRetentionSettings(),
    val showRetention: Map<String, BrinkRetentionOverrides> = emptyMap(),
    val bulkWorking: Boolean = false,
    val bookmarks: List<Bookmark> = emptyList(), val queue: List<String> = emptyList(),
    val bookmarkFolders: List<BrinkBookmarkFolder> = emptyList(), val bookmarkFoldersVersion: Long = 0,
    val playing: Boolean = false, val buffering: Boolean = false, val connected: Boolean = false,
    val playbackError: String? = null,
    val durationMs: Long = 0, val speed: Float = 1f,
    val haptics: Boolean = true, val dynamicColor: Boolean = false,
    val playbackSettings: BrinkPlaybackSettings = BrinkPlaybackSettings(),
    val sleepTimer: BrinkSleepTimerState = BrinkSleepTimerState(),
    val sleepSettings: BrinkSleepSettings = BrinkSleepSettings(),
    val sleepUntil: Long? = null, val error: String? = null, val notice: BrinkNotice? = null,
    val pendingRestore: RestorePreview? = null, val restoring: Boolean = false,
    val iphoneBackupPreparing: Boolean = false,
    val hasRecovery: Boolean = false, val loadFailed: Boolean = false,
    val loaded: Boolean = false, val refreshing: Boolean = false, val lastRefreshAt: Long = 0,
    /** When a refresh last reached at least one publisher; the Inbox warns once this is 6 hours old. */
    val releasesRefreshedAt: Long = 0, val loadingShows: Set<String> = emptySet(),
    val showLoadErrors: Map<String, Int> = emptyMap(),
    val searching: Boolean = false, val searchResults: List<String> = emptyList(),
    val searchShows: List<Show> = emptyList(), val searchQuery: String = "", @androidx.annotation.StringRes val searchError: Int? = null,
    val searchEpisodes: List<BrinkRemoteEpisode> = emptyList(),
    /** The query the directory results were found for when the typed one was misspelled or padded. */
    val searchCorrection: String? = null,
    val discovering: Boolean = false, val discoveries: List<String> = emptyList(),
    val discoveryShows: List<Show> = emptyList(), @androidx.annotation.StringRes val discoveryError: Int? = null,
    val downloads: Map<String, OfflineDownload> = emptyMap(), val meteredDownloads: Boolean = true,
    val history: List<ListeningEntry> = emptyList(), val resumes: Map<String, ListeningEntry> = emptyMap(), val completed: Set<String> = emptySet(), val totalListeningMs: Long = 0,
    val skipSilence: Boolean = false, val volumeBoost: Boolean = false,
    val transcript: List<TranscriptCue> = emptyList(), val transcriptLoading: Boolean = false,
    val transcriptEpisodeId: String? = null, @androidx.annotation.StringRes val transcriptError: Int? = null,
    val chapters: List<Chapter> = emptyList(), val chaptersEpisodeId: String? = null, val chaptersLoading: Boolean = false, @androidx.annotation.StringRes val chaptersError: Int? = null,
    /** Deselected chapter starts for [chaptersEpisodeId]; playback skips them. */
    val skippedChapters: Set<Long> = emptySet(),
    val librarySettings: BrinkLibrarySettings = BrinkLibrarySettings(),
    /** Pending "stream on mobile data?" confirmation for an explicit play. */
    val streamWarning: BrinkStreamWarning? = null,
    /** A YouTube episode open in the embedded player, which plays it instead of the audio player. */
    val youtubePlayback: BrinkYouTubePlayback? = null,
    /** Start time from an opened brink:// link, offered as "Play from" on that episode's page (never autoplayed). */
    val linkStart: BrinkLinkedPlayback? = null,
    /** A directory episode whose page is open while its publisher feed loads; one small search row. */
    val pendingEpisode: BrinkPendingEpisode? = null,
    /** A share card, QR code or clip is being prepared. */
    val sharing: Boolean = false,
    /** Recent search terms, newest first; device-local and excluded from backups. */
    val searchHistory: List<String> = emptyList(),
    /** Width/height of the current video track; 0 for audio-only episodes. */
    val videoWidth: Int = 0, val videoHeight: Int = 0,
    /** True for an active local source with playable audio and video tracks, even when video is disabled. */
    val canSwitchVideoToAudio: Boolean = false,
    /** The full player is showing a video surface; Picture-in-picture is offered on leaving the app. */
    val videoVisible: Boolean = false,
    /** Bumped by Refresh artwork so visible covers reload. */
    val artworkGeneration: Int = 0,
    val playbackRequested: Boolean = false,
    val subscriptionImport: BrinkSubscriptionImportProgress = BrinkSubscriptionImportProgress(),
) {
    /** Hashed Up Next membership for per-row checks; built at most once per state, outside equals. */
    val queueSet: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { queue.toHashSet() }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
/** Set by a restore until every followed feed has been fetched once: restored backups carry only listened-to episodes. */
private const val REFILL_FEEDS_KEY = "refillFeedsAfterRestore"
private const val RELEASES_REFRESHED_KEY = "releasesRefreshedAt"

class BrinkViewModel(application: Application) : AndroidViewModel(application) {
    private val archiveStore by lazy { BrinkArchiveStore(application) }
    private var lastArchiveRevision = -1L
    private val collectionsStore by lazy { BrinkCollectionsStore(application) }
    private var collectionEditGeneration = 0L
    private var likedEditGeneration = 0L
    private var followedEditGeneration = 0L
    private var playlistEditGeneration = 0L
    private var showPreferencesEditGeneration = 0L
    private var bulkJob: Job? = null
    private val preferences by lazy { BrinkStorage.preferences(application, "brink-native") }
    private val repository = BrinkRepository(application)
    private val showPreferencesStore by lazy { BrinkShowPreferencesStore(application) }
    private val downloadStore by lazy { BrinkDownloads(application) }
    private val duplicateFollowStore by lazy { BrinkDuplicateFollowStore(application, downloadStore) }
    private var duplicateFollowJob: Job? = null
    private val downloadPolling = Mutex()
    private val mutableDownloadProgress = MutableStateFlow<Map<String, OfflineDownload>>(emptyMap())
    internal val downloadProgress = mutableDownloadProgress.asStateFlow()
    private data class DownloadInventoryRevision(val library: Long, val platform: Long)
    private data class InitialDownloads(val revision: DownloadInventoryRevision, val recordedAt: Long,
        val inventory: Map<String, OfflineDownload>, val active: Map<String, OfflineDownload>)
    private var initialDownloadRevision: Pair<DownloadInventoryRevision, Long>? = null
    private val playbackSettingsStore by lazy { BrinkPlaybackSettingsStore(application) }
    private val progressStore by lazy { BrinkProgress(application) }
    private val playbackStore by lazy { BrinkPlaybackStore(application) }
    private var pendingBackup: BrinkPreparedBackup? = null
    private var pendingBackupOwner: (() -> Unit)? = null
    private var pendingIphoneBackup: BrinkIphoneLibraryBackup? = null
    private var pendingIphoneImportReceipt: (() -> Unit)? = null
    private var iphonePreviewJob: Job? = null
    private var backupPreviewGeneration = 0L
    private val libraryJobs = mutableSetOf<Job>()
    private val catalogMutex = Mutex()
    private val pendingShowHeaders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val mutableState = MutableStateFlow(BrinkState())
    val state = mutableState.asStateFlow()
    internal val affinity by lazy { BrinkAffinityCache(this) }
    internal val reruns by lazy { BrinkReruns(this, viewModelScope) }
    private val mutableUndo = MutableStateFlow<BrinkUndo?>(null)
    /** A reversible action's message with Undo (other than archiving, which has its own receipt). */
    internal val undo = mutableUndo.asStateFlow()
    internal fun finishUndo(item: BrinkUndo, undo: Boolean) {
        if (mutableUndo.compareAndSet(item, null) && undo && item.epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) item.revert()
    }
    private val mutableInboxArchive = MutableStateFlow<BrinkInboxArchiveReceipt?>(null)
    internal val inboxArchive = mutableInboxArchive.asStateFlow()
    private val mutablePosition = MutableStateFlow(0L)
    /** Playback clock kept outside [state]: position ticks must only invalidate the leaves that draw it. */
    val playbackPosition = mutablePosition.asStateFlow()
    private var controller: MediaController? = null
    internal val holdSpeed = BrinkHoldSpeed(viewModelScope, { id ->
        controller?.takeIf { it.currentMediaItem?.mediaId == id &&
            it.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH) }?.playbackParameters?.speed
    }, { controller?.setPlaybackSpeed(it) })

    internal fun beginArtworkHold(id: String): Boolean {
        val player = controller ?: return false
        return player.isPlaying && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL &&
            holdSpeed.begin(id)
    }

    private var searchJob: Job? = null
    private val searchGate = BrinkSearchRequestGate()
    private var activeSearchKey: String? = null
    private var discoveryJob: Job? = null
    private val discoveryGate = BrinkSearchRequestGate()
    private var transcriptJob: Job? = null
    private val transcriptGate = BrinkSearchRequestGate()
    private val chapterGate = BrinkSearchRequestGate()
    private var chapterJob: Job? = null
    private var lastProgressRevision = -1L
    @Volatile private var lastCatalogRevision = -1L
    private val catalogReload = Mutex()
    private var lastBookmarksRevision = -1L
    private val bookmarksStore by lazy { BrinkBookmarksStore(application) }
    private val bookmarkFolderStore by lazy { BrinkBookmarkFolderStore(application) }
    private val playlistLayoutStore by lazy { BrinkPlaylistLayoutStore(application) }
    private val mutablePlaylistLayout = MutableStateFlow(BrinkPlaylistLayout())
    internal val playlistLayout = mutablePlaylistLayout.asStateFlow()
    private var playlistLayoutGeneration = 0L
    private var savedPlaybackForRestore: PlaybackSnapshot? = null
    private var savedPlaybackRevision: PlaybackStorageRevision? = null
    private var savedPlaybackEpoch = -1L
    private var savedPlaybackTimeline = -1L
    private var timelineRevision = 0L
    private var observedQueueRevision = -1L
    private var observedQueueIndex = -1
    private var observedTimelineSize = 0
    private var observedQueue: List<String> = emptyList()
    private val playbackPreviews = BrinkPlaybackPreviewCache()
    private data class PlaybackPreviewTicket(val id: String, val source: BrinkPlaybackPreviewCache.Source)
    private var playbackPreviewTicket: PlaybackPreviewTicket? = null
    private var playbackPreviewJob: Job? = null
    private var displayedPreviewEpoch = -1L
    private fun playbackPreviewSource() = BrinkPlaybackPreviewCache.Source(BrinkStorage.restoreEpoch(), BrinkStorage.playbackRevision().library)
    private var progressIntentGeneration = 0L
    private val pendingProgressWrites = mutableSetOf<Long>()
    private var playIntentGeneration = 0L
    private var pendingPlayJob: Job? = null
    private var detachedQueueIntentSerial = 0L
    private var autoQueueReadJob: Job? = null
    private val autoQueueListenerLock = Any()
    private var autoQueueEventsClosed = false
    private var autoQueueEvents: android.content.SharedPreferences? = null
    private val autoQueueListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "revision" || key == "generation" || key == null) viewModelScope.launch { refreshDetachedQueue() }
    }
    private var playerRestored = false
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private fun connectPlayback() {
        if (controllerFuture != null) return
        val app = getApplication<Application>()
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkPlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                @androidx.media3.common.util.UnstableApi
                override fun onError(controller: MediaController, sessionError: androidx.media3.session.SessionError) {
                    if (mutableState.value.loaded && !mutableState.value.restoring && !mutableState.value.loadFailed)
                        message(R.string.brink_msg_this_playback_request_couldn_t_be_comple_22c445)
                }
                override fun onCustomCommand(controller: MediaController, command: androidx.media3.session.SessionCommand,
                    args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
                    if (command.customAction != BrinkPublisherAdCommands.SKIPPED) return super.onCustomCommand(controller, command, args)
                    val id = args.getString("episode"); val receipt = args.getString("undo")
                    if (id != null && receipt != null) offerPublisherAdUndo(id, receipt, args.getBoolean("detected"))
                    return com.google.common.util.concurrent.Futures.immediateFuture(
                        androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }
            }).buildAsync()
        controllerFuture = future
        future.addListener({
            runCatching { future.get() }.onSuccess {
                controller = it; it.addListener(listener); syncPlayer()
            }.onFailure { if (!future.isCancelled) message(R.string.brink_msg_playback_could_not_connect_reopen_brink_265066) }
        }, ContextCompat.getMainExecutor(app))
    }
    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        }

        override fun onEvents(player: Player, events: Player.Events) {
            holdSpeed.onPlayerChanged(player.isPlaying && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL)
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && player.playWhenReady) clipPreview?.stop()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) timelineRevision++
            syncPlayer()
        }
        override fun onPlayerError(error: PlaybackException) {
            mutableState.update { it.copy(playbackError = playbackErrorText(error.errorCode)) }
        }
        override fun onPlayerErrorChanged(error: PlaybackException?) {
            mutableState.update { it.copy(playbackError = error?.let { failure -> playbackErrorText(failure.errorCode) }) }
        }
    }
    init {
        viewModelScope.launch {
            val gate = BrinkTranscriptPreparationGate()
            val settings = withContext(Dispatchers.IO) { BrinkTranscriptSettingsStore.flow(application) }
            val preparation = combine(BrinkPlusAccess.unlocked, settings,
                BrinkConnectivity.online, BrinkConnectivity.metered, BrinkTranscriptPreparation.Companion::resolve)
                .distinctUntilChanged()
            val playback = mutableState.map { state ->
                state.current?.takeIf { state.playing && state.loaded && !state.restoring && !state.loadFailed }
            }.distinctUntilChanged()
            combine(playback, preparation) { episode, access -> episode to access }.collect { (episode, access) ->
                if (gate.begin(episode?.id, access) && episode != null) prepareTranscriptDuringPlayback(episode)
            }
        }
        viewModelScope.launch {
            try {
                coroutineScope {
                    // DownloadManager queries run independently of the catalog read. Publish
                    // both before enabling playback, including metered-streaming decisions.
                    val initialDownloads = async(Dispatchers.IO) {
                        downloadStore.recoverInterruptedTransfers()
                        // Capture the revisions before reading so changes during the read trigger another poll.
                        val revision = DownloadInventoryRevision(BrinkStorage.uiRevision.value.downloads, BrinkDownloadEvents.revision.value)
                        val inventory = downloadStore.snapshot()
                        InitialDownloads(revision, android.os.SystemClock.elapsedRealtime(), inventory,
                            inventory.filterValues { it.downloadId >= 0 && it.status in BrinkDownloads.ACTIVE_PHASES })
                    }
                    val settingsTicket = librarySettingsEdits
                    val (catalog, settings) = withContext(Dispatchers.IO) {
                        preferences; progressStore; playbackStore
                        BrinkPersistenceExecutor.submit {
                            synchronized(autoQueueListenerLock) {
                                if (!autoQueueEventsClosed) BrinkAutoQueueStore.events(application).also {
                                    autoQueueEvents = it; it.registerOnSharedPreferenceChangeListener(autoQueueListener)
                                }
                            }
                        }
                        // Theme, layout and sort arrive with the library. Waiting for the persistence
                        // queue (busy restoring playback at launch) drew the first screens with the
                        // default theme and layout, then flipped and re-laid out the whole tree.
                        // A local store: this block can run before the constructor reaches the lazy store below.
                        readCatalogHeaders() to runCatching { BrinkLibrarySettingsStore(application).snapshot() }.getOrNull()
                    }
                    val (shows, catalogVersion) = catalog
                    lastCatalogRevision = catalogVersion
                    mutableState.update { current -> current.copy(shows = shows, catalogVersion = catalogVersion,
                        librarySettings = settings?.takeIf { settingsTicket == librarySettingsEdits } ?: current.librarySettings) }
                    readPreferences(); readProgress()
                    // Media service setup can read preferences on main. Open the controller
                    // once the catalog read has released the storage lock.
                    connectPlayback()
                    val recovery = withContext(Dispatchers.IO) { BrinkStorage.hasRecoveryPoint(getApplication()) }
                    val downloads = initialDownloads.await()
                    initialDownloadRevision = downloads.revision to downloads.recordedAt
                    mutableDownloadProgress.value = downloads.active
                    mutableState.update { it.copy(loaded = true, hasRecovery = recovery, downloads = downloads.inventory) }
                    mergeDuplicateFollows()
                    drainPendingDownloads(downloads.inventory)
                    restoreAndroidBackup()
                    releaseOrphanedArchiveCopies()
                    if (settings != null && settingsTicket == librarySettingsEdits) BrinkNightMode.apply(getApplication(), settings.theme)
                    else readLibrarySettings()
                    readSearchHistory()
                    mutableState.update { it.copy(lastRefreshAt = preferences.getLong("lastRefreshAt", 0),
                        releasesRefreshedAt = preferences.getLong(RELEASES_REFRESHED_KEY, preferences.getLong("lastRefreshAt", 0))) }
                    // A backup restored without a connection still has its shows' episode lists to fetch.
                    if (preferences.getBoolean(REFILL_FEEDS_KEY, false)) refreshLibrary(announce = false)
                    refreshDetachedQueue()
                    // The service owns guarded startup restoration; never race it with a second UI plan.
                    syncPlayer()
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                val recovery = withContext(Dispatchers.IO) { runCatching { BrinkStorage.hasRecoveryPoint(getApplication()) }.getOrDefault(false) }
                mutableState.update { it.copy(loaded = true, loadFailed = true, hasRecovery = recovery,
                    notice = BrinkNotice.text(R.string.brink_ui2_library_load_failed)) }
                connectPlayback()
            }
        }
    }

    /** Scope UI reads and the two visible clocks to the activity's STARTED lifecycle. */
    internal suspend fun observeVisible() {
        state.map { it.loaded && !it.restoring && !it.loadFailed }.distinctUntilChanged().collectLatest { ready ->
            if (!ready) return@collectLatest
            coroutineScope {
                launch {
                    // A refresh of a large library commits a show every few hundred milliseconds. Reloading every
                    // header, and with them the Inbox and Library, after each commit cost more than the refresh did.
                    // The first change still loads at once; a burst then loads at most about once a second and
                    // always ends on the latest revision.
                    BrinkStorage.uiRevision.map { it.catalog }.distinctUntilChanged().conflate().collect {
                        readBackgroundCatalogUpdates()
                        delay(CATALOG_RELOAD_SPACING_MS)
                    }
                }
                launch {
                    var previous: BrinkLibraryUiRevision? = null
                    BrinkStorage.uiRevision.collect { next ->
                        if (previous?.playback != next.playback && controller?.currentMediaItem == null) refreshDetachedQueue()
                        if (previous?.progress != next.progress) refreshVisibleSafely { readProgress() }
                        if (previous?.bookmarks != next.bookmarks) refreshVisibleSafely { readBookmarks() }
                        if (previous?.archive != next.archive) refreshVisibleSafely { readArchiveState() }
                        if (previous?.settings != next.settings) refreshVisibleSafely { readRuntimeSettings(); readExternalEdits() }
                        previous = next
                    }
                }
                launch {
                    // The paused episode is the likeliest next play. Resolving its tracking redirects now
                    // spares the listener 3-8 sequential hops (often 8-13 s) when they press play.
                    state.map { s -> s.current?.takeIf { !s.playing && s.downloads[it.id]?.status != DownloadManager.STATUS_SUCCESSFUL }?.audio }
                        .distinctUntilChanged().collect { audio -> if (audio != null) BrinkRedirectMemo.prewarm(getApplication(), audio) }
                }
                launch {
                    state.map { it.playing }.distinctUntilChanged().collectLatest { playing ->
                        updatePlaybackPosition()
                        if (playing) while (isActive) {
                            delay(500)
                            updatePlaybackPosition()
                        }
                    }
                }
                launch {
                    // Reuse the inventory just published by startup. Later foreground entries always poll.
                    val initial = initialDownloadRevision
                    initialDownloadRevision = null
                    var read = initial?.takeIf { android.os.SystemClock.elapsedRealtime() - it.second < 2_000 }?.first
                    val libraryDownloads = BrinkStorage.uiRevision.map { it.downloads }.distinctUntilChanged()
                    combine(libraryDownloads, BrinkDownloadEvents.revision, ::DownloadInventoryRevision).conflate().collect { revision ->
                        if (read != revision) refreshVisibleSafely { pollDownloads() }
                        read = revision
                    }
                }
                launch {
                    state.map { it.downloads }.distinctUntilChanged()
                        .map { downloads -> downloads.filterValues { it.downloadId >= 0 && it.status in BrinkDownloads.ACTIVE_PHASES } }
                        .distinctUntilChanged().flowOn(Dispatchers.Default).collectLatest { active ->
                            if (active.isNotEmpty()) while (isActive) {
                                delay(2_000)
                                refreshVisibleSafely { pollDownloads(active) }
                            }
                        }
                }
            }
        }
    }

    private suspend fun refreshVisibleSafely(read: suspend () -> Unit) {
        try { read() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the current UI snapshot until the next change or foreground entry. */ }
    }
    private suspend fun readPreferences(force: Boolean = false) {
        if (!mutableState.value.loaded) mutablePlaylistLayout.value = withContext(Dispatchers.IO) { playlistLayoutStore.read() }
        val epoch = BrinkStorage.restoreEpoch()
        val timeline = timelineRevision
        val (read, saved, revision) = withContext(Dispatchers.IO) {
            BrinkStorage.transaction(getApplication()) {
                val values = preferences.all
                val bookmarkJson = JSONArray(values["bookmarks"]?.let { it as String } ?: "[]")
                val bookmarks = List(bookmarkJson.length()) { i -> Bookmark.fromJson(bookmarkJson.getJSONObject(i)) }
                val playlistJson = JSONArray(values["playlists"]?.let { it as String } ?: "[]")
                val playlists = List(playlistJson.length()) { i -> playlistJson.getJSONObject(i).let { obj ->
                    val entries = obj.getJSONArray("episodes")
                    Playlist(obj.getString("id"), obj.getString("name"), List(entries.length()) { entries.getString(it) })
                } }
                @Suppress("UNCHECKED_CAST")
                val liked = (values["liked"] as Set<String>?).orEmpty().toSet()
                @Suppress("UNCHECKED_CAST")
                val followed = (values["followed"] as Set<String>?).orEmpty().toSet()
                val playback = playbackStore.snapshot()
                val collections = collectionsStore.snapshot()
                Triple(BrinkState(archived = archiveStore.snapshot(), retentionSettings = archiveStore.settings(), showRetention = archiveStore.showSettings(), playbackSettings = playbackSettingsStore.snapshot(), sleepTimer = BrinkSleepStore.snapshot(getApplication()), sleepSettings = BrinkSleepStore.settings(getApplication()), folders = collections.folders, smartPlaylists = collections.smartPlaylists, liked = liked, followed = followed, showPreferences = showPreferencesStore.snapshot(), downloadAutomation = BrinkDownloadAutomation.settings(getApplication()), bookmarks = bookmarks, playlists = playlists,
                    bookmarkFolders = bookmarkFolderStore.folders(), queue = playback.queue, haptics = values["haptics"]?.let { it as Boolean } ?: true,
                    dynamicColor = values["dynamicColor"]?.let { it as Boolean } ?: false,
                    skipSilence = values["skipSilence"]?.let { it as Boolean } ?: false,
                    volumeBoost = values["volumeBoost"]?.let { it as Boolean } ?: false,
                    meteredDownloads = downloadStore.metered()), playback, BrinkStorage.playbackRevision())
            }
        }
        if (epoch != BrinkStorage.restoreEpoch() || (!force && mutableState.value.restoring)) return
        savedPlaybackForRestore = saved
        savedPlaybackRevision = revision
        savedPlaybackEpoch = epoch
        savedPlaybackTimeline = timeline
        mutableState.update { it.copy(liked = read.liked, followed = read.followed, bookmarks = read.bookmarks,
            bookmarkFolders = read.bookmarkFolders, bookmarkFoldersVersion = it.bookmarkFoldersVersion + 1,
            playlists = read.playlists, folders = read.folders, smartPlaylists = read.smartPlaylists, showPreferences = read.showPreferences, showDisplayVersion = it.showDisplayVersion + 1, autoQueueVersion = it.autoQueueVersion + 1, downloadAutomation = read.downloadAutomation, queue = if (revision == BrinkStorage.playbackRevision()) read.queue else it.queue, haptics = read.haptics, dynamicColor = read.dynamicColor,
            archived = read.archived, retentionSettings = read.retentionSettings, showRetention = read.showRetention,
            playbackSettings = read.playbackSettings, sleepTimer = read.sleepTimer, sleepSettings = read.sleepSettings,
            skipSilence = read.skipSilence, volumeBoost = read.volumeBoost, meteredDownloads = read.meteredDownloads) }
        collapseDuplicateDefaultSmartPlaylists()
    }
    /** Observe the service's detached snapshot; the UI never drains or writes its mailbox. */
    private fun refreshDetachedQueue() {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        autoQueueReadJob?.cancel()
        val epoch = BrinkStorage.restoreEpoch()
        val timeline = timelineRevision
        val intent = detachedQueueIntentSerial
        autoQueueReadJob = viewModelScope.launch {
            try {
                val (saved, revision) = BrinkPersistenceExecutor.submit {
                    playbackStore.snapshot() to BrinkStorage.playbackRevision()
                }.awaitDurably()
                if (epoch != BrinkStorage.restoreEpoch() || timeline != timelineRevision || intent != detachedQueueIntentSerial ||
                    revision.playback != BrinkStorage.playbackRevision().playback || mutableState.value.restoring) return@launch
                if (controller?.currentMediaItem != null) { syncPlayer(); return@launch }
                savedPlaybackForRestore = saved; savedPlaybackRevision = revision; savedPlaybackEpoch = epoch; savedPlaybackTimeline = timeline
                mutableState.update { it.copy(queue = saved.queue) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the last displayed queue; durable storage is unchanged. */ }
        }
    }
    private suspend fun readProgress(force: Boolean = false) {
        if (!force && pendingProgressWrites.isNotEmpty()) return
        if (!force && BrinkStorage.playbackRevision().progress == lastProgressRevision) return
        val intent = progressIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        val previousRevision = lastProgressRevision
        val result = withContext(Dispatchers.IO) {
            BrinkStorage.transaction(getApplication()) {
                val revision = BrinkStorage.playbackRevision().progress
                if (!force && revision == previousRevision) null else revision to progressStore.snapshot()
            }
        } ?: return
        if (epoch != BrinkStorage.restoreEpoch() || intent != progressIntentGeneration ||
            (!force && (mutableState.value.restoring || result.first <= lastProgressRevision))) return
        lastProgressRevision = result.first
        val snapshot = result.second
        mutableState.update { it.copy(history = snapshot.history, resumes = snapshot.resumes, completed = snapshot.completed, totalListeningMs = snapshot.totalMs) }
    }
    /** Cancellation of an observer must not cancel an already accepted durable write. */
    private suspend fun <T> CompletableFuture<T>.awaitDurably(): T = suspendCancellableCoroutine { continuation ->
        whenComplete { value, failure ->
            if (failure == null) continuation.resume(value)
            else continuation.resumeWithException(failure.cause ?: failure)
        }
    }
    private fun enqueueMutation(action: () -> Unit): CompletableFuture<Unit?> {
        val epoch = BrinkStorage.restoreEpoch()
        val result = BrinkPersistenceExecutor.mutate(getApplication(), epoch, action)
        viewModelScope.launch {
            try { result.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) message(R.string.brink_msg_your_change_could_not_be_saved_please_tr_8c667e) }
        }
        return result
    }
    private fun enqueueProgress(action: () -> Unit): CompletableFuture<Unit?> {
        val ticket = ++progressIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        pendingProgressWrites += ticket
        val result = BrinkPersistenceExecutor.mutate(getApplication(), epoch, action)
        viewModelScope.launch {
            try { result.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) message(R.string.brink_msg_listening_progress_could_not_be_saved_pl_2e7d95) }
            finally {
                pendingProgressWrites -= ticket
                if (isActive && pendingProgressWrites.isEmpty() && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    try { readProgress() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message(R.string.brink_msg_your_saved_listening_progress_could_not_35666f) }
                }
            }
        }
        return result
    }
    /** Background feed/download jobs publish a catalog revision; never reload on playback ticks. */
    private suspend fun readBackgroundCatalogUpdates() {
        if (BrinkStorage.playbackRevision().library == lastCatalogRevision) return
        // A refresh, the revision collector and follow/import all ask for the same revision. Run one
        // reload at a time and re-check after waiting, so each revision decodes the headers once.
        catalogReload.withLock { readBackgroundCatalogUpdatesLocked() }
    }
    private suspend fun readBackgroundCatalogUpdatesLocked() {
        val before = BrinkStorage.playbackRevision().library
        val epoch = BrinkStorage.restoreEpoch()
        if (before == lastCatalogRevision || mutableState.value.restoring || mutableState.value.loadFailed) return
        try {
            // Structural comparison of every header stays off the main thread; the update below then
            // only re-checks identities, so an unchanged library keeps its list instance too.
            val (shows, version) = withContext(Dispatchers.IO) {
                val (fresh, revision) = readCatalogHeaders()
                BrinkShowLoadingPolicy.reuseUnchanged(mutableState.value.shows, fresh) to revision
            }
            if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring || version != BrinkStorage.playbackRevision().library) return
            lastCatalogRevision = version
            mutableState.update { it.copy(shows = BrinkShowLoadingPolicy.reuseUnchanged(it.shows,
                BrinkShowLoadingPolicy.preserveNewSelections(shows, it.shows.filter { show -> show.id in pendingShowHeaders })),
                catalogVersion = version) }
            BrinkLauncherShortcuts.refresh(getApplication())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { lastCatalogRevision = before /* Retain the last readable UI until the next committed revision. */ }
    }

    private suspend fun readArchiveState(force: Boolean = false) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        if (!force && archiveStore.revision() == lastArchiveRevision) return
        val epoch = BrinkStorage.restoreEpoch()
        val read = withContext(Dispatchers.IO) {
            BrinkStorage.transaction(getApplication()) {
                val revision = archiveStore.revision()
                Pair(revision, Triple(archiveStore.snapshot(), archiveStore.settings(), archiveStore.showSettings()))
            }
        }
        if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return
        lastArchiveRevision = read.first
        mutableState.update { it.copy(archived = read.second.first, retentionSettings = read.second.second, showRetention = read.second.third) }
    }
    fun updateRetentionSettings(transform: (BrinkRetentionSettings) -> BrinkRetentionSettings) = archiveCommand {
        archiveStore.saveSettings(transform(archiveStore.settings()).validated())
        BrinkRetentionMaintenance.requestRun(getApplication())
    }
    fun updateShowRetention(showId: String, transform: (BrinkRetentionOverrides) -> BrinkRetentionOverrides) = archiveCommand {
        archiveStore.saveShowSettings(showId, transform(archiveStore.showSettings()[showId] ?: BrinkRetentionOverrides()).validated())
        BrinkRetentionMaintenance.requestRun(getApplication())
    }
    private fun archiveCommand(action: () -> Unit) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation(action)
        viewModelScope.launch {
            try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch()) readArchiveState(force = true) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    fun setArchived(ids: List<String>, archived: Boolean) = launchBulk(ids, { n ->
        if (ids.size == 1 && n == 1) BrinkNotice.text(if (archived) R.string.brink_msg_episode_archived_e0ad04 else R.string.brink_msg_episode_unarchived_62130a)
        else brinkEpisodeCount(n, if (archived) R.plurals.brink_msg_episodes_archived_5adcaf else R.plurals.brink_msg_episodes_unarchived_887c5d)
    }) { selected, epoch -> archiveEpisodes(selected, archived, epoch) }

    internal fun archiveFromInbox(ids: List<String>, protectStarted: Boolean = false) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        val now = System.currentTimeMillis()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            val changed = mutableListOf<String>()
            val anchors = HashMap<String, String?>()
            try {
                for (batch in ids.asSequence().distinct().chunked(32)) {
                    currentCoroutineContext().ensureActive()
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    val current = mutableState.value
                    val currentId = current.current?.id
                    val candidates = batch.filter { id ->
                        id != currentId && (!protectStarted || (id !in current.completed && id !in current.archived &&
                            BrinkInboxPolicy.canArchiveWithGroup(id, currentId, current.resumes)))
                    }
                    // An archived episode leaves Up Next, as it does from the episode menu. Refusing queued episodes made
                    // Archive in the Inbox and Continue Listening fail with "No episodes could be archived".
                    val leaving = candidates.filterTo(HashSet()) { it in current.queueSet }
                    // Undo puts them back where they were.
                    val pending = pendingQueue()
                    leaving.forEach { id ->
                        val at = pending.indexOf(id)
                        if (at >= 0) anchors[id] = pending.asSequence().drop(at + 1).firstOrNull { it !in leaving }
                    }
                    removeFromUpNext(leaving, "Before archiving episodes")
                    val applied = BrinkPersistenceExecutor.mutate(getApplication(), epoch) {
                        // The player's protection list catches up a moment after Up Next changes. Nothing is deleted
                        // here (Undo keeps the copy), so episodes this action took out of Up Next may pass.
                        val protected = BrinkDownloadPlaybackProtection.snapshot() - leaving
                        val eligible = candidates.filter { it !in protected && archiveStore.entry(it)?.archived != true &&
                            BrinkCatalogStore.containsEpisode(getApplication(), it) }
                        // Keep existing offline copies so Undo can restore the episode as it was.
                        archiveStore.archive(eligible, now)
                        eligible
                    }.awaitDurably() ?: return@launch
                    changed += applied
                    yield()
                }
                if (changed.isEmpty() && ids.isNotEmpty()) message(R.string.brink_msg_no_episodes_could_be_archived_5d2869)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_the_inbox_archive_action_could_not_finis_037153) }
            finally {
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    try {
                        if (changed.isNotEmpty()) {
                            readArchiveState(force = true)
                            // A second archive while the first one's Undo was showing replaced its receipt, so the first
                            // batch never let go of its offline copies. Its Undo is gone now; finish it.
                            mutableInboxArchive.getAndUpdate { BrinkInboxArchiveReceipt(changed, now, epoch, anchors.filterKeys(changed::contains)) }
                                ?.let { previous -> if (previous.epoch == BrinkStorage.restoreEpoch()) releaseArchivedCopies(previous) }
                            // If the app is killed while Undo shows, the copies are released at the next launch.
                            val kept = changed.filter { mutableState.value.downloads[it] != null }
                            if (kept.isNotEmpty()) enqueueMutation { BrinkArchiveRelease.add(preferences, now, kept) }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message(R.string.brink_msg_inbox_changes_were_saved_the_list_will_r_7a1f47) }
                    finally { mutableState.update { it.copy(bulkWorking = false) } }
                }
            }
        }
    }

    internal fun finishInboxArchive(receipt: BrinkInboxArchiveReceipt, undo: Boolean) {
        if (!mutableInboxArchive.compareAndSet(receipt, null) || receipt.epoch != BrinkStorage.restoreEpoch()) return
        if (!undo) { releaseArchivedCopies(receipt); return }
        enqueueMutation { BrinkArchiveRelease.remove(preferences, receipt.archivedAt) }
        work {
            val restored = ArrayList<String>()
            for (batch in receipt.ids.chunked(32)) {
                BrinkPersistenceExecutor.mutate(getApplication(), receipt.epoch) {
                    val mine = batch.filter { id ->
                        archiveStore.entry(id)?.let { it.archived && it.interaction == receipt.archivedAt } == true
                    }
                    archiveStore.unarchive(mine)
                    mine
                }.awaitDurably()?.let(restored::addAll) ?: return@work
            }
            readArchiveState(force = true)
            // Archiving took queued episodes out of Up Next; Undo used to leave them out.
            if (receipt.epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                returnToUpNext(restored.filter(receipt.queueAnchors::containsKey), receipt.queueAnchors)
        }
    }
    /** The waiting episodes, from the player's timeline when it has a current item, else the saved detached queue. */
    private fun pendingQueue(): List<String> {
        val player = controller ?: return mutableState.value.queue
        return if (player.currentMediaItem == null) mutableState.value.queue else
            (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    }
    /** Puts [ids] back into Up Next, each before its anchor if that is still waiting, else at the end. */
    private suspend fun returnToUpNext(ids: List<String>, anchors: Map<String, String?>) {
        val player = controller ?: return
        if (ids.isEmpty()) return
        val episodes = withContext(Dispatchers.IO) { ids.mapNotNull(::episodePreview) }
        for (episode in episodes) {
            if (episode.id == player.currentMediaItem?.mediaId || episode.id in pendingQueue()) continue
            val anchor = anchors[episode.id]
            if (player.currentMediaItem == null) {
                val add = BrinkDetachedQueueEdit.Add(listOf(episode.id), next = false)
                val move = BrinkDetachedQueueEdit.Move(episode.id, anchor)
                mutableState.update { it.copy(queue = move.apply(add.apply(it.queue))) }
                saveDetachedQueue(add); if (anchor != null) saveDetachedQueue(move)
            } else {
                val first = player.currentMediaItemIndex + 1
                val at = anchor?.let { a -> (first until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == a } }
                player.addMediaItem(at ?: player.mediaItemCount, mediaItem(episode))
            }
        }
        if (player.currentMediaItem != null) syncPlayer()
    }

    /**
     * Once Undo is no longer offered, episodes archived from the Inbox or Continue Listening let go of their offline
     * copies, as every other archive path does. They used to keep them indefinitely, hidden and still taking space.
     * Copies in use by playback are kept (BrinkDownloads.remove refuses them).
     */
    private fun releaseArchivedCopies(receipt: BrinkInboxArchiveReceipt) {
        val downloaded = receipt.ids.filter { mutableState.value.downloads[it] != null }
        if (downloaded.isEmpty()) { enqueueMutation { BrinkArchiveRelease.remove(preferences, receipt.archivedAt) }; return }
        work {
            var removed = 0
            BrinkPersistenceExecutor.mutate(getApplication(), receipt.epoch) {
                for (id in downloaded) {
                    val entry = archiveStore.entry(id)
                    if (entry?.archived == true && entry.interaction == receipt.archivedAt && downloadStore.remove(id)) removed++
                }
                BrinkArchiveRelease.remove(preferences, receipt.archivedAt)
                if (removed > 0) BrinkRetentionMaintenance.requestRun(getApplication())
            }.awaitDurably() ?: return@work
            if (removed > 0) pollDownloads()
        }
    }
    /** Archives whose Undo was still showing when the app was killed: their Undo is gone, so release the copies. */
    private suspend fun releaseOrphanedArchiveCopies() {
        val epoch = BrinkStorage.restoreEpoch()
        val stale = withContext(Dispatchers.IO) { BrinkArchiveRelease.read(preferences) }
            .filter { (at, _) -> System.currentTimeMillis() - at > BrinkArchiveRelease.UNDO_WINDOW_MS }
        stale.forEach { (at, ids) -> releaseArchivedCopies(BrinkInboxArchiveReceipt(ids, at, epoch)) }
    }

    internal suspend fun loadInboxSeen(): Set<String>? = withContext(Dispatchers.IO) {
        preferences.getStringSet("inboxSeen", null)?.toSet()
    }

    internal fun recordInboxVisit(window: List<Episode>, visibleEpisodes: () -> List<Episode>) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        enqueueMutation {
            val visible = visibleEpisodes()
            if (visible.isEmpty()) return@enqueueMutation
            val prior = preferences.getStringSet("inboxSeen", emptySet()).orEmpty()
            val recentIds = window.mapTo(HashSet()) { it.id }
            val seen = (visible.asSequence().map { it.id } + prior.asSequence().filter { it in recentIds })
                .distinct().take(4_096).toSet()
            if (seen != prior) check(preferences.commitChanges { putStringSet("inboxSeen", seen) })
        }
    }

    private suspend fun archiveEpisodes(selected: List<String>, archived: Boolean, epoch: Long, publish: Boolean = true): Pair<Int, Int> {
        val currentId = controller?.currentMediaItem?.mediaId
        val accepted = withContext(Dispatchers.IO) {
            selected.filter { (!archived || it != currentId) && BrinkCatalogStore.containsEpisode(getApplication(), it) }
        }
        val detached = controller == null
        // One queue-history entry for the whole archive, not one per episode.
        val leftQueue = if (archived && !detached) accepted.toSet() - setOfNotNull(currentId) else emptySet()
        removeFromUpNext(leftQueue, "Before archiving episodes")
        var processed = 0
        var appliedIds = emptySet<String>()
        val applied = enqueueMutation {
            val saved = playbackStore.snapshot()
            // The player's protection list catches up a moment after Up Next changes; episodes this action took out
            // of Up Next were skipped as still queued. A copy the store still refuses goes on the maintenance pass.
            val live = BrinkDownloadPlaybackProtection.snapshot() - leftQueue
            val safe = accepted.filter { !archived || (it != saved.currentId && it !in live && (!detached || saved.currentId == null || it !in saved.queue)) }
            appliedIds = safe.toSet()
            if (archived && detached && saved.currentId == null) playbackStore.detachedQueue(saved.queue - appliedIds)
            // Counts only episodes whose state changed: "5 episodes updated" for five already-unarchived ones misled.
            if (archived) {
                for (id in safe) downloadStore.remove(id)
                processed = archiveStore.archiveForMaintenance(safe, System.currentTimeMillis())
                BrinkRetentionMaintenance.requestRun(getApplication())
            } else processed = archiveStore.unarchive(safe)
        }.awaitDurably()
        if (applied != null && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
            if (detached && archived && appliedIds.isNotEmpty()) mutableState.update { it.copy(queue = it.queue - appliedIds) }
            if (publish) { readArchiveState(force = true); pollDownloads() }
        }
        return processed to (if (applied == null) selected.size else selected.size - appliedIds.size)
    }
    fun archiveShow(showId: String, archived: Boolean, playedOnly: Boolean = false) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking || showId == "local-files") return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                // ID-only pages are visited once; each group releases the ordered writer before continuing.
                val batches = withContext(Dispatchers.IO) { BrinkCatalogStore.episodeIds(getApplication(), showId).chunked(32).iterator() }
                var updated = 0; var skipped = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    val batch = withContext(Dispatchers.IO) { if (batches.hasNext()) batches.next() else null } ?: break
                    val targets = batch.filter { (it in mutableState.value.archived) != archived }
                    val ids = if (playedOnly) targets.filter { it in mutableState.value.completed } else targets
                    if (ids.isEmpty()) continue
                    val result = archiveEpisodes(ids, archived, epoch, publish = false)
                    updated += result.first; skipped += result.second
                    yield()
                }
                readArchiveState(force = true); pollDownloads()
                message(brinkEpisodeCount(updated, if (archived) R.plurals.brink_msg_episodes_archived_5adcaf else R.plurals.brink_msg_episodes_unarchived_887c5d,
                    none = if (archived) R.string.brink_msg_no_episodes_to_archive_55bff0 else R.string.brink_msg_no_archived_episodes_in_this_show_ff5ad1) +
                    BrinkNotice.plural(R.plurals.brink_msg_kept_for_playback_59a34e, skipped).takeIf { skipped > 0 })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_this_archive_action_could_not_finish_com_331841) }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    /** Archive's "Restore all" (iPhone): every archived episode back into the library, in bounded batches. */
    fun unarchiveAll() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking || state.archived.isEmpty()) return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                var updated = 0
                for (batch in state.archived.chunked(64)) {
                    currentCoroutineContext().ensureActive()
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    updated += archiveEpisodes(batch, false, epoch, publish = false).first
                    yield()
                }
                readArchiveState(force = true); pollDownloads()
                message(brinkEpisodeCount(updated, R.plurals.brink_msg_episodes_unarchived_887c5d, none = R.string.brink_p15_lib_no_archived))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_this_archive_action_could_not_finish_com_331841) }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    fun manageDownloads(action: BrinkDownloadManagementAction, keepLiked: Boolean = false) = manageDownloads(listOf(action), keepLiked)
    /** Runs each action to completion in turn (Pocket Casts manual cleanup); one bulk job, bounded batches. */
    fun manageDownloads(actions: List<BrinkDownloadManagementAction>, keepLiked: Boolean) {
        if (actions.isEmpty()) return
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                var processed = 0; var skipped = 0
                // Each batch releases the writer and yields; large libraries never create one enormous transaction.
                for (action in actions.distinct()) while (true) {
                    currentCoroutineContext().ensureActive()
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    val result = withContext(Dispatchers.IO) { downloadStore.manage(action, 32, epoch, keepLiked) }
                    processed += result.processed; skipped += result.skipped
                    if (result.remaining == 0) break
                    yield()
                }
                pollDownloads()
                message(brinkEpisodeCount(processed, R.plurals.brink_msg_downloads_updated_7c31d8) + BrinkNotice.text(R.string.brink_msg_protected_or_unavailable_downloads_kept_14ee8d).takeIf { skipped > 0 })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_download_management_could_not_finish_com_e1dedf) }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    /** Settings → Storage: recorded download bytes plus temporary caches and free space; computed off the main thread. */
    internal suspend fun storageUsage(): BrinkStorageUsage = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val downloads = mutableState.value.downloads.values.filter { it.status == DownloadManager.STATUS_SUCCESSFUL }
        val artwork = app.cacheDir.resolve("artwork").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val root = app.getExternalFilesDir(android.os.Environment.DIRECTORY_PODCASTS) ?: app.filesDir
        BrinkStorageUsage(downloads.size, downloads.sumOf { it.bytes.coerceAtLeast(0) }, BrinkAudioCache.usage(app), artwork,
            runCatching { android.os.StatFs(root.path).availableBytes }.getOrDefault(-1L))
    }
    /** The player's SurfaceView; the session renders video into it. Pass null on dispose. */
    private var attachedVideoView = java.lang.ref.WeakReference<android.view.SurfaceView>(null)
    fun videoBounds(): android.graphics.Rect? {
        val view = attachedVideoView.get() ?: return null
        return android.graphics.Rect().takeIf { view.getGlobalVisibleRect(it) && !it.isEmpty }
    }

    fun attachVideo(view: android.view.SurfaceView?, previous: android.view.SurfaceView? = null) {
        val player = controller ?: return
        if (view != null) player.setVideoSurfaceView(view)
        else {
            val attached = attachedVideoView.get() ?: return
            if (previous != null && previous !== attached) return
            player.clearVideoSurfaceView(attached)
        }
        attachedVideoView = java.lang.ref.WeakReference(view)
        mutableState.update { it.copy(videoVisible = view != null) }
    }
    /** Moves saved downloads to the chosen location in bounded batches; see [BrinkDownloads.relocate]. */
    fun moveDownloads() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                var processed = 0; var skipped = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    val task = currentCoroutineContext()
                    val result = withContext(Dispatchers.IO) { downloadStore.relocate(16, epoch) { task.ensureActive() } }
                    processed += result.processed; skipped += result.skipped
                    if (result.remaining == 0) break
                    yield()
                }
                pollDownloads()
                message(if (processed == 0 && skipped == 0) BrinkNotice.text(R.string.brink_msg_all_downloads_are_already_there_42fa27)
                    else BrinkNotice.plural(R.plurals.brink_msg_moved_downloads_0ca289, processed) + BrinkNotice.plural(R.plurals.brink_msg_stayed_in_their_original_location_273886, skipped).takeIf { skipped > 0 })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_moving_downloads_could_not_finish_downlo_1a502a) }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    internal fun downloadLocation(): Pair<String, Boolean> = downloadStore.location() to (BrinkDownloadLocation.removableDir(getApplication()) != null)
    fun setDownloadLocation(value: String) { enqueueMutation { downloadStore.setLocation(value) }
        message(if (value == BrinkDownloadLocation.REMOVABLE) R.string.brink_msg_new_downloads_will_save_to_the_sd_card_e5ccbf else R.string.brink_msg_new_downloads_will_save_to_phone_storage_bedaf8) }
    /** Resolve an inbound link by feed + guid/audio in the library, else from the publisher feed without following it. */
    private var episodeResolution: Job? = null
    private var episodeResolutionGeneration = 0L
    /** Opens the real episode if its feed gave it another ID than expected; dropped with [BrinkState.pendingEpisode]. */
    private var pendingEpisodeOpen: ((String) -> Unit)? = null
    internal fun cancelEpisodeResolution() = cancelEpisodeResolution(keepPending = false)
    private fun cancelEpisodeResolution(keepPending: Boolean) {
        ++episodeResolutionGeneration
        episodeResolution?.cancel()
        episodeResolution = null
        if (!keepPending) pendingEpisodeOpen = null
        mutableState.update {
            if (it.linkStart == null && (keepPending || it.pendingEpisode == null)) it
            else it.copy(linkStart = null, pendingEpisode = if (keepPending) it.pendingEpisode else null)
        }
    }
    /**
     * True while a tapped directory episode or link is still being looked up with nothing on screen for it yet; Back
     * then drops it and stays put. Once its page is open (a directory episode opens at once), the page owns Back and
     * the feed keeps loading after it closes, so Back on the page underneath must not be swallowed to cancel it.
     */
    internal val openingEpisode: Boolean get() = episodeResolution?.isActive == true && !episodeResolutionShowsPage
    @Volatile private var episodeResolutionShowsPage = false
    /**
     * Opens a directory episode: from the library when followed, otherwise by loading its publisher feed. Loading
     * a large feed took 5–9 s with nothing on screen, so a show outside the library opens the episode page at once
     * with what Search already knows, and the page fills in when the feed is stored.
     */
    internal fun openRemoteEpisode(row: BrinkRemoteEpisode, open: (String) -> Unit) = resolveLink(row.request, preview = row, open = open)
    /** Resolve the actual publisher episode without navigating, then use the normal playback request. */
    internal fun playRemoteEpisode(row: BrinkRemoteEpisode, play: (Episode) -> Unit) =
        resolveLink(row.request, onResolvedEpisode = play, open = {})
    /** Tries a failed directory episode again from its open page. */
    internal fun retryPendingEpisode() {
        val pending = mutableState.value.pendingEpisode?.takeIf { it.failed } ?: return
        val open = pendingEpisodeOpen ?: return
        // The page stays as it is, back to loading; opening it again would rebuild it and drop this retry.
        mutableState.update { it.copy(pendingEpisode = pending.copy(failed = false)) }
        resolveLink(pending.row.request, preview = pending.row, retrying = pending.id, open = open)
    }
    /** Its page closed: a late answer must not reopen it. The feed keeps loading into the catalog. */
    internal fun leavePendingEpisode(id: String) {
        if (mutableState.value.pendingEpisode?.id != id) return
        pendingEpisodeOpen = null
        mutableState.update { if (it.pendingEpisode?.id == id) it.copy(pendingEpisode = null) else it }
    }
    internal fun resolveLink(link: BrinkShareLinks.Request, openShow: (String) -> Unit = {}, preview: BrinkRemoteEpisode? = null,
        retrying: String? = null, onResolvedEpisode: ((Episode) -> Unit)? = null, open: (String) -> Unit) {
        cancelEpisodeResolution(keepPending = retrying != null)
        episodeResolutionShowsPage = retrying != null
        val ticket = episodeResolutionGeneration
        val epoch = BrinkStorage.restoreEpoch()
        episodeResolution = work {
            // Short trybrink.app links name a record on Brink's worker; the rest carry the feed themselves.
            val request = if (link.shortId.isEmpty()) link else BrinkWebShareLinks.resolve(link) ?: brinkFail(R.string.brink_ui2_link_episode_gone)
            if (request.isShow) {
                val show = BrinkFeedIdentity.find(mutableState.value.shows, request.feedUrl, mutableState.value.followed) ?: repository.addFeed(request.feedUrl).also { readBackgroundCatalogUpdates() }
                if (ticket == episodeResolutionGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) openShow(show.id)
                return@work
            }
            // iPhone links carry a compact episode ID: the GUID, or a hash of a long one.
            fun matches(episode: Episode) = (request.guid.isNotEmpty() && (episode.guid == request.guid ||
                BrinkWebShareLinks.episodeId(episode.guid, episode.audio) == request.guid)) ||
                (request.audio.isNotEmpty() && episode.audio == request.audio)
            val local = BrinkFeedIdentity.find(mutableState.value.shows, request.feedUrl, mutableState.value.followed)?.let { show ->
                readCatalog { app, check -> BrinkCatalogStore.browsePreviews(app, show.id, check).firstOrNull(::matches) }
            }
            fun current() = ticket == episodeResolutionGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring
            // The page opens under the ID the feed parser will give the episode; it reads the catalog again
            // when the feed is stored, so no second navigation is needed unless the feed disagrees.
            val pending = if (local == null && preview != null) repository.expectedEpisodeId(preview.feedUrl, preview.guid, preview.audio)
                ?.let { BrinkPendingEpisode(it, preview) } else null
            if (pending != null && current()) {
                pendingEpisodeOpen = open
                mutableState.update { it.copy(pendingEpisode = pending) }
                episodeResolutionShowsPage = true
                if (pending.id != retrying) open(pending.id)
            }
            val episode = try {
                local ?: run {
                    val show = repository.addFeed(request.feedUrl)
                    readBackgroundCatalogUpdates()
                    readCatalog { app, check ->
                        // One targeted read usually finds it; only a disagreeing ID walks the show's previews.
                        pending?.let { BrinkCatalogStore.preview(app, it.id) }?.takeIf(::matches)
                            ?: BrinkCatalogStore.browsePreviews(app, show.id, check).firstOrNull(::matches)
                    }
                } ?: brinkFail(R.string.brink_ui2_link_episode_gone)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                // Keep the open page, with what it already shows, and offer Retry there.
                if (pending != null && current()) mutableState.update {
                    if (it.pendingEpisode?.id == pending.id) it.copy(pendingEpisode = pending.copy(failed = true)) else it
                }
                throw failure
            }
            if (current()) {
                if (onResolvedEpisode != null) {
                    onResolvedEpisode(episode)
                    return@work
                }
                mutableState.update { it.copy(linkStart = BrinkLinkedPlayback.from(episode.id, request)) }
                if (pending == null) open(episode.id)
                // Only while that page is still open: closing it means the listener has moved on.
                else if (episode.id != pending.id && mutableState.value.pendingEpisode?.id == pending.id) open(episode.id)
            }
        }
    }
    private fun readSearchHistory() { viewModelScope.launch {
        val terms = BrinkPersistenceExecutor.submit { BrinkSearchHistory.read(getApplication()) }.awaitDurably()
        mutableState.update { it.copy(searchHistory = terms) }
    } }
    private fun writeSearchHistory(transform: (List<String>) -> List<String>) {
        val next = transform(mutableState.value.searchHistory)
        mutableState.update { it.copy(searchHistory = next) }
        enqueueMutation { BrinkSearchHistory.write(getApplication(), next) }
    }
    fun recordSearch(query: String) { BrinkSearchHistory.normalize(query)?.let { term -> writeSearchHistory { BrinkSearchHistory.add(it, term) } } }
    fun removeSearch(term: String) = writeSearchHistory { it - term }
    fun clearSearchHistory() = writeSearchHistory { emptyList() }
    fun shareEpisode(episode: Episode, startMs: Long?, endMs: Long? = null, quote: String? = null) = viewModelScope.launch {
        shareText(BrinkShareLinks.shortShareText(getApplication(), episode, startMs, endMs, quote), R.string.brink_ui_share_episode_5a0321)
    }
    internal fun shareBookmark(episode: Episode, bookmark: Bookmark) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || bookmark !in state.bookmarks) return
        viewModelScope.launch {
            shareText(BrinkBookmarkSharing.text(getApplication(), episode, bookmark) ?: return@launch, R.string.brink_ui2_share_bookmark)
        }
    }
    fun shareShow(show: Show) = viewModelScope.launch {
        val link = BrinkWebShareLinks.showUrl(show)?.let { BrinkWebShareLinks.shorten(it) } ?: show.link.takeIf { it.startsWith("https://", true) }
        shareText(listOfNotNull(listOf(show.title, show.publisher).filter(String::isNotBlank).joinToString(" — "), link).joinToString("\n"),
            R.string.brink_ui_share_29887a)
    }
    internal fun inviteTogether(url: String) = shareText(url, R.string.brink_together)

    private fun shareText(text: String, @androidx.annotation.StringRes title: Int) {
        val app = getApplication<Application>()
        runCatching { app.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, text)
        }, app.getString(title)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { message(R.string.brink_msg_no_app_can_share_this_f61c5a) }
    }
    internal fun sharePodcastList(showIds: List<String>, title: String) = sharingJob(R.string.brink_msg_the_podcast_list_could_not_be_created_0b0ea2) {
        require(showIds.size in 1..100 && showIds.distinct().size == showIds.size && title.isNotBlank() && title.length <= 80)
        val app = getApplication<Application>()
        val epoch = BrinkStorage.restoreEpoch()
        val generation = BrinkStorage.playbackRevision().library
        val file = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            fun checkLibrary() { task.ensureActive(); brinkCheck(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && generation == BrinkStorage.playbackRevision().library, R.string.brink_ui2_share_library_changed) }
            val output = File(BrinkShareCards.shareDirectory(app), "Brink-list-${System.currentTimeMillis()}.opml")
            try {
                output.bufferedWriter().use { writer ->
                    val rows = showIds.asSequence().map { id ->
                        checkLibrary(); require(id != "local-files")
                        val header = BrinkCatalogStore.header(app, id)
                        BrinkOpmlExport.Subscription(header.getString("title"), header.optString("feedUrl"), header.optString("link"))
                    }
                    val count = BrinkOpmlExport.write(writer, rows, title, ::checkLibrary)
                    brinkRequire(count > 0, R.string.brink_ui2_share_public_feeds)
                }
                checkLibrary(); output
            } catch (failure: Throwable) { output.delete(); throw failure }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, "text/x-opml", app.getString(R.string.brink_ui2_share_list_text, title)))
    }
    private fun sharingJob(@androidx.annotation.StringRes failed: Int, action: suspend () -> Unit) {
        if (mutableState.value.sharing) return
        mutableState.update { it.copy(sharing = true) }
        viewModelScope.launch {
            try { action() } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { messageFor(failure, failed) }
            finally { mutableState.update { it.copy(sharing = false) } }
        }
    }
    fun shareCard(episode: Episode, format: BrinkCardFormat, caption: String?, startMs: Long? = null, endMs: Long? = null,
        style: BrinkCardStyle = BrinkCardStyle.Cover) = shareCard(BrinkCardContent(episode), format, caption, style) {
        BrinkShareLinks.shortShareText(getApplication(), episode, startMs, endMs)
    }

    fun shareShowCard(show: Show, format: BrinkCardFormat, caption: String?, style: BrinkCardStyle) = shareCard(BrinkCardContent(show), format, caption, style) {
        listOfNotNull(listOf(show.title, show.publisher).filter(String::isNotBlank).joinToString(" — "),
            BrinkWebShareLinks.showUrl(show)?.let { BrinkWebShareLinks.shorten(it) }).joinToString("\n")
    }

    private fun shareCard(card: BrinkCardContent, format: BrinkCardFormat, caption: String?, style: BrinkCardStyle,
        shareText: suspend () -> String) = sharingJob(R.string.brink_msg_the_card_could_not_be_created_adcaa3) {
        val app = getApplication<Application>()
        val file = withContext(Dispatchers.IO) {
            val bitmap = BrinkShareCards.render(app, card, format, caption, style)
            val out = File(BrinkShareCards.shareDirectory(app), "brink-card-${System.currentTimeMillis()}.jpg")
            try {
                out.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)) }
                out
            } catch (failure: Exception) { out.delete(); throw failure }
            finally { bitmap.recycle() }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, "image/jpeg", shareText()))
    }
    fun shareQr(episode: Episode, startMs: Long?) = sharingJob(R.string.brink_msg_the_qr_code_could_not_be_created_1c0bf5) {
        val app = getApplication<Application>()
        val link = BrinkWebShareLinks.shorten(BrinkShareLinks.publisherLink(episode, startMs))
        val file = withContext(Dispatchers.IO) {
            val bitmap = BrinkQrCodes.bitmap(link)
            File(BrinkShareCards.shareDirectory(app), "brink-qr-${System.currentTimeMillis()}.png").also { out ->
                out.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
            }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, "image/png", BrinkShareLinks.shareText(getApplication(), episode, startMs, link = link)))
    }
    /** Audio clips come from the downloaded copy when present, otherwise the publisher stream. */
    fun exportClip(episode: Episode, startMs: Long, endMs: Long) = sharingJob(R.string.brink_msg_the_clip_could_not_be_created_63efe5) {
        val app = getApplication<Application>()
        message(R.string.brink_msg_making_your_clip_3e2cf2)
        val source = mutableState.value.downloads[episode.id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri?.let(Uri::parse)
            ?: episode.audio.toUri()
        val file = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            File(BrinkShareCards.shareDirectory(app), "brink-clip-${System.currentTimeMillis()}.m4a").also { out ->
                BrinkClipExporter.export(app, source, startMs, endMs, out) { task.ensureActive() }
            }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, "audio/mp4", BrinkShareLinks.shortShareText(getApplication(), episode, startMs, endMs)))
    }
    /** Video clip: episode card with a progress bar over the same AAC clip, for apps that only take video. */
    fun exportVideoClip(episode: Episode, startMs: Long, endMs: Long, format: BrinkCardFormat = BrinkCardFormat.Square) = sharingJob(R.string.brink_msg_the_video_clip_could_not_be_created_0e9d91) {
        val app = getApplication<Application>()
        message(R.string.brink_msg_making_your_video_clip_bd06bd)
        val source = mutableState.value.downloads[episode.id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri?.let(Uri::parse)
            ?: episode.audio.toUri()
        val file = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            val audio = File(app.cacheDir, "brink-clip-audio-${System.currentTimeMillis()}.m4a")
            try {
                BrinkClipExporter.export(app, source, startMs, endMs, audio) { task.ensureActive() }
                val geometry = BrinkClipVideo.Geometry.forFormat(format)
                val card = BrinkShareCards.render(app, BrinkCardContent(episode), format,
                    "${BrinkShareLinks.clock(startMs)} – ${BrinkShareLinks.clock(endMs)}", BrinkCardStyle.Cover, geometry.width, geometry.height)
                val planes = try { BrinkClipVideo.yuv(BrinkClipVideo.base(card, geometry), geometry.width, geometry.height) } finally { card.recycle() }
                File(BrinkShareCards.shareDirectory(app), "brink-clip-${System.currentTimeMillis()}.mp4").also { out ->
                    BrinkClipVideo.export(planes, audio, endMs - startMs, out, geometry) { task.ensureActive() }
                }
            } finally { audio.delete() }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, "video/mp4", BrinkShareLinks.shortShareText(getApplication(), episode, startMs, endMs)))
    }
    private var clipPreview: BrinkClipPreview? = null
    /** Plays the selected range once in its own player; the main player is paused and its episode, queue and resume point stay as they were. */
    internal fun previewClip(episode: Episode, startMs: Long, endMs: Long, onState: (BrinkClipPreviewState) -> Unit = {}) {
        if (startMs < 0 || endMs <= startMs) {
            onState(BrinkClipPreviewState.Failed)
            return
        }
        controller?.takeIf { it.playWhenReady }?.pause()
        (clipPreview ?: BrinkClipPreview(getApplication()).also { clipPreview = it }).play(episode, startMs, endMs, onState)
    }
    fun stopClipPreview() { clipPreview?.stop() }
    /**
     * A bookmark's clip as a mini-player (iPhone): pausable, at the episode's speed, and the main player picks up
     * again when the clip ends or the sheet closes, if it was playing when the clip started.
     */
    internal fun previewBookmarkClip(episode: Episode, startMs: Long, endMs: Long, onState: (BrinkClipPreviewState) -> Unit) {
        if (startMs < 0 || endMs <= startMs) { onState(BrinkClipPreviewState.Failed); return }
        // End any earlier clip first: it may hand the main player back, which this one then pauses again.
        clipPreview?.stop()
        val main = controller
        val resume = main?.playWhenReady == true
        val speed = main?.takeIf { it.currentMediaItem?.mediaId == episode.id }?.playbackParameters?.speed
            ?: mutableState.value.playbackSettings.speed
        main?.takeIf { it.playWhenReady }?.pause()
        (clipPreview ?: BrinkClipPreview(getApplication()).also { clipPreview = it }).play(episode, startMs, endMs, { state ->
            onState(state)
            if (resume && (state == BrinkClipPreviewState.Idle || state == BrinkClipPreviewState.Failed)) controller?.play()
        }, speed = speed, pausable = true)
    }
    internal val clipPreviewPositionMs: Long? get() = clipPreview?.positionMs
    internal val clipPreviewPlaying: Boolean get() = clipPreview?.isPlaying == true
    internal fun toggleClipPreview() { clipPreview?.toggle() }
    internal fun seekClipPreview(deltaMs: Long) { clipPreview?.seekBy(deltaMs) }
    /** Loaded on demand when the stats sheet opens; never polled or kept in BrinkState. */
    internal suspend fun listeningStats(): BrinkListeningStats = BrinkPersistenceExecutor.submit { BrinkListeningStatsStore.readSeeded(getApplication()) }.awaitDurably()
    fun resetListeningStats() { enqueueMutation { BrinkListeningStatsStore.reset(getApplication()) }; message(R.string.brink_msg_listening_stats_reset_ac5a80) }
    internal fun shareRecap(recap: BrinkListeningStatsPolicy.Recap, topTitles: List<String>) = sharingJob(R.string.brink_msg_your_recap_could_not_be_created_d1690e) {
        val app = getApplication<Application>()
        val file = withContext(Dispatchers.IO) {
            val bitmap = BrinkRecapCard.render(app, recap, topTitles)
            File(BrinkShareCards.shareDirectory(app), "brink-recap-${recap.year}.jpg").also { out ->
                out.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }; bitmap.recycle()
            }
        }
        val text = app.resources.getQuantityString(R.plurals.brink_ui2_recap_share_text, recap.daysListened,
            recap.year, brinkDuration(recap.listenedMs), recap.daysListened) +
            topTitles.takeIf { it.isNotEmpty() }?.let { "\n" + app.getString(R.string.brink_ui2_recap_share_top_shows, it.take(3).joinToString(", ")) }.orEmpty()
        app.startActivity(BrinkShareCards.shareFile(app, file, "image/jpeg", text))
    }
    /** Feedback email with the diagnostics file attached; it goes without the file if that can't be written. */
    fun sendFeedback() { viewModelScope.launch {
        val app = getApplication<Application>()
        val diagnostics = withContext(Dispatchers.IO) {
            runCatching { BrinkDiagnostics.write(app, mutableState.value) }.getOrNull()
        }
        if (!BrinkFeedbackMail.send(app, diagnostics)) message(R.string.brink_feedback_no_mail_app, BrinkFeedbackMail.ADDRESS)
    } }
    fun shareDiagnostics() = sharingJob(R.string.brink_msg_diagnostics_could_not_be_created_a6ba1d) {
        val app = getApplication<Application>()
        val file = withContext(Dispatchers.IO) { BrinkDiagnostics.write(app, mutableState.value) }
        app.startActivity(BrinkShareCards.shareFile(app, file, "text/plain", "Brink diagnostics"))
    }
    fun dismissStreamWarning() { mutableState.update { it.copy(streamWarning = null) } }
    internal fun confirmStreamWarning(warning: BrinkStreamWarning): Boolean {
        val state = mutableState.value
        if (state.streamWarning !== warning || !state.loaded || state.restoring || state.loadFailed || controller == null) return false
        dismissStreamWarning()
        val batch = warning.batchIds
        if (batch != null) playEpisodeBatch(batch, allowMetered = true, source = warning.source)
        else play(warning.episode, warning.positionMs, warning.source, allowMetered = true)
        return true
    }
    fun clearStreamingCache() { viewModelScope.launch {
        val cleared = withContext(Dispatchers.IO) { BrinkAudioCache.clear(getApplication()) }
        message(if (cleared) R.string.brink_msg_streaming_cache_cleared_5e6c77 else R.string.brink_msg_some_cached_audio_is_in_use_and_was_kept_079984)
    } }
    fun downloadNow(episode: Episode) { work {
        val epoch = BrinkStorage.restoreEpoch()
        val result = BrinkPersistenceExecutor.mutate(getApplication(), epoch) {
            archiveStore.unarchive(listOf(episode.id)); downloadStore.downloadNow(episode)
        }.awaitDurably()
        readArchiveState(); pollDownloads()
        message(if (result == true) R.string.brink_msg_download_added_using_mobile_data_if_need_2da577 else R.string.brink_msg_couldn_t_start_this_download_now_check_w_dd21ac)
    } }
    private suspend fun pollDownloads(active: Map<String, OfflineDownload>? = null) = downloadPolling.withLock {
        val epoch = BrinkStorage.restoreEpoch()
        val previous = mutableState.value.downloads
        val (live, updated) = withContext(Dispatchers.IO) {
            val result = if (active == null) downloadStore.snapshot() else downloadStore.activeUpdates(active)
            val live = result.filterValues { it.downloadId >= 0 && it.status in BrinkDownloads.ACTIVE_PHASES }
            val stable = result.mapValues { (id, item) ->
                previous[id]?.takeIf { old ->
                    id in live && old.copy(progress = item.progress, bytes = item.bytes, totalBytes = item.totalBytes) == item
                } ?: item
            }
            val updated = if (active == null) stable.takeUnless { it == previous }
                else if (stable.any { (id, row) -> row != previous[id] }) previous + stable else null
            live to updated
        }
        if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@withLock
        mutableDownloadProgress.value = live
        if (updated != null) mutableState.update { it.copy(downloads = updated) }
        if (active == null || updated != null) drainPendingDownloads(updated ?: previous)
        if (updated != null || active == null) queueFinishedDownloads()
    }
    /** Settings › Downloads › Add downloads to Up Next: finished automatic downloads of recent unplayed episodes join the end. */
    private fun queueFinishedDownloads() {
        val s = mutableState.value
        if (!s.downloadAutomation.addDownloadsToUpNext || !s.loaded || s.restoring || s.loadFailed || s.bulkWorking) return
        viewModelScope.launch {
            val app = getApplication<Application>()
            val now = System.currentTimeMillis()
            val episodes = withContext(Dispatchers.IO) {
                BrinkPersistenceExecutor.submit { BrinkDownloadAutomation.takeUpNextCandidates(app) }.get()
                    .mapNotNull { BrinkCatalogStore.preview(app, it) }
            }
            val current = mutableState.value
            episodes.filter { it.id !in current.completed && it.id !in current.queueSet && it.id != current.current?.id &&
                it.publishedAt > 0 && now - it.publishedAt in 0..BrinkDownloadAutomation.UP_NEXT_WINDOW_MS }
                .sortedBy { it.publishedAt }.forEach { enqueue(it, next = false, announce = false) }
        }
    }
    private fun drainPendingDownloads(downloads: Map<String, OfflineDownload>) {
        if (downloads.values.any { it.pendingSlot } && downloads.values.none { !it.pendingSlot && it.status in setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED) })
            BrinkDownloadAutomation.requestRun(getApplication())
    }
    private suspend fun restorePlayer() {
        val player = controller ?: return
        val s = mutableState.value
        if (!s.loaded || playerRestored) return
        val saved = savedPlaybackForRestore ?: return
        val currentRevision = BrinkStorage.playbackRevision()
        if (savedPlaybackEpoch != BrinkStorage.restoreEpoch() || savedPlaybackTimeline != timelineRevision ||
            savedPlaybackRevision != currentRevision) return
        if (player.currentMediaItem != null) { playerRestored = true; return }
        val id = saved.currentId ?: return
        val episodes = withContext(Dispatchers.IO) { (listOf(id) + saved.queue).mapNotNull(::episodePreview) }
        if (controller !== player || player.currentMediaItem != null || savedPlaybackTimeline != timelineRevision ||
            currentRevision != BrinkStorage.playbackRevision() || savedPlaybackEpoch != BrinkStorage.restoreEpoch()) return
        playerRestored = true
        if (episodes.firstOrNull()?.id != id) return
        check(episodes.size == saved.queue.size + 1) { "Saved queue contains unavailable episodes" }
        player.setMediaItems(episodes.map(::mediaItem),
            0, if (id in s.completed) 0 else saved.positionMs)
        // Restoring a session never starts playback or streams until Play is pressed.
    }
    private fun syncPlayer() {
        val player = controller ?: return
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val currentId = player.currentMediaItem?.mediaId
        val source = playbackPreviewSource()
        val cached = currentId?.let { playbackPreviews.get(it, source) }
        val current = cached ?: mutableState.value.current?.takeIf { it.id == currentId && displayedPreviewEpoch == source.epoch }
        if (cached != null) displayedPreviewEpoch = source.epoch
        if (currentId == null || cached != null) { playbackPreviewJob?.cancel(); playbackPreviewJob = null; playbackPreviewTicket = null }
        else resolvePlaybackPreview(currentId, source)
        val index = player.currentMediaItemIndex
        val size = player.mediaItemCount
        if (currentId != null && (observedQueueRevision != timelineRevision || observedQueueIndex != index || observedTimelineSize != size)) {
            observedQueue = (index + 1 until size).map { player.getMediaItemAt(it).mediaId }
            observedQueueRevision = timelineRevision
            observedQueueIndex = index
            observedTimelineSize = size
        }
        val queue = if (currentId == null) mutableState.value.queue else observedQueue
        val effective = BrinkPlaybackSettingsPolicy.effective(showPreferences(current?.showId.orEmpty()), mutableState.value.playbackSettings)
        val localPlayback = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL
        val tracks = player.currentTracks
        val video = if (!effective.videoAsAudio && localPlayback)
            BrinkPublisherVideo.surfaceSize(tracks, player.videoSize) else VideoSize.UNKNOWN
        val canSwitchVideoToAudio = localPlayback && currentId != null &&
            BrinkPublisherVideo.canSwitchAudioOnly(current, tracks,
                player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true,
                effective.videoAsAudio)
        updatePlaybackPosition()
        mutableState.update { it.copy(current = current, connected = true, playing = player.isPlaying, playbackRequested = BrinkPlaybackActionPolicy.shouldPause(player.isPlaying, player.playWhenReady, player.playerError != null, player.playbackState == Player.STATE_ENDED),
            buffering = player.playbackState == Player.STATE_BUFFERING, videoWidth = video.width, videoHeight = video.height,
            canSwitchVideoToAudio = canSwitchVideoToAudio,
            durationMs = player.duration.takeIf { d -> d > 0 } ?: ((current?.durationSeconds ?: 0) * 1000),
            speed = player.playbackParameters.speed, queue = queue,
            skipBackSeconds = effective.skipBackSeconds,
            skipForwardSeconds = effective.skipForwardSeconds,
            playbackError = player.playerError?.let { failure -> playbackErrorText(failure.errorCode) }) }
    }
    private fun updatePlaybackPosition() {
        controller?.let { mutablePosition.value = it.currentPosition.coerceAtLeast(0) }
    }
    private fun resolvePlaybackPreview(id: String, source: BrinkPlaybackPreviewCache.Source) {
        val ticket = PlaybackPreviewTicket(id, source)
        if (ticket == playbackPreviewTicket || !BrinkEpisodeLaunchIntents.validId(id)) return
        playbackPreviewTicket = ticket
        playbackPreviewJob?.cancel()
        playbackPreviewJob = viewModelScope.launch {
            try {
                val episode = withContext(Dispatchers.IO) {
                    val task = currentCoroutineContext()
                    BrinkStorage.transaction(getApplication()) {
                        BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                            task.ensureActive()
                            check(!BrinkStorage.restoring && source == playbackPreviewSource()) { "Library changed" }
                        }, readPreview = { BrinkCatalogStore.preview(getApplication(), it) })
                    }
                }
                if (episode != null && ticket == playbackPreviewTicket && source == playbackPreviewSource() &&
                    controller?.currentMediaItem?.mediaId == id && !mutableState.value.restoring && !mutableState.value.loadFailed) {
                    playbackPreviews.put(episode, source)
                    syncPlayer()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Retry only when the current item/library source changes. */ }
        }
    }
    private fun readCatalogHeaders() = BrinkStorage.transaction(getApplication()) {
        repository.cachedHeaders() to BrinkStorage.playbackRevision().library
    }

    private var searchIndexBuild: kotlinx.coroutines.Deferred<BrinkSearchPolicy.EpisodeIndex>? = null
    /** Bumped when a newer episode index is ready, so Search ranks the settled query again with it. */
    private val searchIndexReady = androidx.compose.runtime.mutableIntStateOf(0)
    internal val searchIndexGeneration: Int get() = searchIndexReady.intValue

    /**
     * The library's episode search text, built once per Search visit and library revision. The build runs in
     * this model's scope, so a keystroke that cancels one query's ranking does not throw away the build. While a refresh changes the library,
     * the previous index answers (its matches are read back from the current records) and the new one is built
     * behind it. Main thread only.
     */
    internal suspend fun searchEpisodeIndex(): BrinkSearchPolicy.EpisodeIndex = searchEpisodeIndex(wait = true)!!

    /** Starts building the index if it is missing or behind; with [wait] false, null instead of waiting for it. */
    internal suspend fun searchEpisodeIndex(wait: Boolean): BrinkSearchPolicy.EpisodeIndex? {
        val key = BrinkStorage.playbackRevision().library to BrinkStorage.restoreEpoch()
        BrinkSearchPolicy.episodeIndex(key.first, key.second)?.let { return it }
        // One build at a time: one for an older revision finishes first, and its completion asks Search to rank
        // again, which then brings the index up to date (only the shows that changed).
        val build = searchIndexBuild?.takeIf { it.isActive } ?: viewModelScope.async(Dispatchers.IO) {
            // Not one read of the whole library: a refresh may write shows meanwhile. Each show is read in one
            // transaction, and a show written after its read is picked up by the next build (its fingerprint).
            val app = getApplication<Application>()
            val job = currentCoroutineContext()
            val check = {
                job.ensureActive()
                brinkCheck(!BrinkStorage.restoring && key.second == BrinkStorage.restoreEpoch(), R.string.brink_ui2_library_changed_loading)
            }
            check()
            BrinkSearchPolicy.buildEpisodeIndex(key.first, key.second, BrinkCatalogStore.searchShows(app),
                { id -> BrinkCatalogStore.browsePreviews(app, showId = id, checkCurrent = check) }, check)
        }.also { started ->
            searchIndexBuild = started
            started.invokeOnCompletion { failure ->
                if (failure == null) viewModelScope.launch(Dispatchers.Main) { if (searchIndexBuild === started) searchIndexReady.intValue++ }
            }
        }
        // Same restore epoch only: a restore replaces the library, so nothing of the old one may answer.
        return BrinkSearchPolicy.latestEpisodeIndex()?.takeIf { it.epoch == key.second && !it.overflow }
            ?: if (wait) build.await() else null
    }

    /** Search opened: start building while the listener types the first query. */
    internal fun prepareSearchIndex() {
        viewModelScope.launch { runCatching { searchEpisodeIndex(wait = false) } }
    }

    /** Search closed: stop any index build and drop the indexes. */
    internal fun releaseSearchIndex() {
        searchIndexBuild?.cancel()
        searchIndexBuild = null
        BrinkSearchPolicy.clearIndex()
    }

    internal suspend fun <T> readCatalog(action: (Application, () -> Unit) -> T): T = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val epoch = BrinkStorage.restoreEpoch()
        val version = BrinkStorage.playbackRevision().library
        fun checkCurrent() {
            job.ensureActive()
            brinkCheck(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                version == BrinkStorage.playbackRevision().library, R.string.brink_ui2_library_changed_loading)
        }
        checkCurrent()
        action(getApplication(), ::checkCurrent).also { checkCurrent() }
    }

    internal suspend fun readEpisodePreviews(ids: Iterable<String>): List<Episode> = readCatalog { app, check ->
        ids.mapNotNull { id -> check(); BrinkCatalogStore.preview(app, id) }
    }

    internal fun episodePreview(id: String): Episode? = BrinkCatalogStore.preview(getApplication(), id)

    internal suspend fun recentShowPreviews(shows: List<Show>, followed: Set<String>, since: Long,
        includeUndated: Boolean): List<Show> = readCatalog { app, check ->
        shows.filter { it.id in followed && it.id != "local-files" }.map { show ->
            check()
            show.copy(episodes = BrinkCatalogStore.recentPreviews(app, show.id, since, includeUndated, check))
        }
    }

    private fun mediaItem(episode: Episode): MediaItem {
        val current = mutableState.value
        val offline = current.downloads[episode.id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri
        return episodeMediaItem(getApplication(), episode, offline, preferPublisherVideo = !current.playbackSettings.videoAsAudio)
    }
    /** [source] records where continuous playback continues; null keeps the previous list. */
    fun play(episode: Episode, positionMs: Long? = null, source: BrinkAutoPlaySource? = null, allowMetered: Boolean = false) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        if (BrinkYouTubeFeedUrl.isWatch(episode)) { openYouTube(episode, positionMs); return }
        val player = controller ?: return
        stopClipPreview()
        val ticket = ++playIntentGeneration
        pendingPlayJob?.cancel()
        pendingPlayJob = null
        if (!allowMetered && player.currentMediaItem?.mediaId != episode.id && shouldWarnBeforeStreaming(episode)) {
            mutableState.update { it.copy(streamWarning = BrinkStreamWarning(episode, positionMs, source)) }; return
        }
        if (mutableState.value.streamWarning != null) mutableState.update { it.copy(streamWarning = null) }
        if (source != null) enqueueMutation { BrinkAutoPlaySourceStore.write(getApplication(), source) }
        val state = mutableState.value
        if (state.playbackSettings.autoFollowOnPlay && episode.showId != "local-files" && episode.showId !in state.followed &&
            state.shows.any { it.id == episode.showId }) follow(episode.showId)
        playbackPreviews.put(episode, playbackPreviewSource())
        val epoch = BrinkStorage.restoreEpoch()
        val ended = player.currentMediaItem?.mediaId == episode.id && player.playbackState == Player.STATE_ENDED
        val replay = ended || episode.id in mutableState.value.completed
        val archived = episode.id in mutableState.value.archived
        if (replay || archived) {
            val mutation = enqueueProgress {
                if (replay) progressStore.replay(episode.id)
                if (archived) archiveStore.unarchive(listOf(episode.id))
            }
            pendingPlayJob = viewModelScope.launch {
                try {
                    if (mutation.awaitDurably() == null || ticket != playIntentGeneration || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    if (archived) readArchiveState()
                    startPlaying(episode, positionMs, replay = replay, ended = ended)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (epoch == BrinkStorage.restoreEpoch()) message(R.string.brink_msg_this_episode_could_not_restart_please_tr_64eebf) }
            }
        } else startPlaying(episode, positionMs, replay = false, ended = ended)
    }
    /**
     * YouTube's terms allow its videos only in its own player, on screen. The audio player pauses and the embedded
     * player opens at the saved position; [recordYouTubeProgress] keeps listening progress and history.
     */
    private fun openYouTube(episode: Episode, positionMs: Long?) {
        val id = BrinkYouTubeFeedUrl.videoId(episode.audio) ?: run { message(R.string.brink_youtube_player_error); return }
        controller?.takeIf { it.isPlaying }?.pause()
        stopClipPreview()
        val state = mutableState.value
        val start = positionMs ?: if (episode.id in state.completed) 0L else state.resumes[episode.id]?.positionMs ?: 0L
        val speed = BrinkPlaybackSettingsPolicy.effective(showPreferences(episode.showId), state.playbackSettings).speed
        val playback = BrinkYouTubePlayback(episode, id, start.coerceAtLeast(0), speed)
        youTubeSession = BrinkYouTubeSession(playback)
        mutableState.update { it.copy(youtubePlayback = playback) }
    }
    fun closeYouTube() { youTubeSession = null; mutableState.update { it.copy(youtubePlayback = null) } }
    /** The open YouTube episode's transport; the player's controls go to it instead of the audio player. */
    internal var youTubeSession: BrinkYouTubeSession? = null
        private set
    private fun openYouTubeSession(): BrinkYouTubeSession? =
        youTubeSession?.takeIf { mutableState.value.youtubePlayback == it.playback }
    private fun syncYouTubeSpeed() {
        val session = openYouTubeSession() ?: return
        val state = mutableState.value
        session.setRate(BrinkPlaybackSettingsPolicy.effective(showPreferences(session.playback.episode.showId), state.playbackSettings).speed)
    }
    /** [elapsedMs] is listening time since the last report, for stats. A finished video is marked played. */
    fun recordYouTubeProgress(episodeId: String, positionMs: Long, elapsedMs: Long, completed: Boolean) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        enqueueProgress { progressStore.record(episodeId, positionMs.coerceAtLeast(0), elapsedMs.coerceAtLeast(0), completed = completed,
            checkpoint = !completed) }
    }
    internal fun shouldWarnBeforeStreaming(episode: Episode): Boolean {
        val state = mutableState.value
        if (!state.playbackSettings.warnBeforeStreaming) return false
        val downloaded = BrinkPublisherVideo.canDownload(episode) && state.downloads[episode.id]?.let {
            it.status == DownloadManager.STATUS_SUCCESSFUL && !it.localUri.isNullOrBlank()
        } == true
        return !downloaded && BrinkStreamingPolicy.warn(episode.audio, BrinkStreamingPolicy.metered(getApplication()))
    }
    internal fun playCommute(rows: List<Episode>, onStarted: () -> Unit) {
        val s = mutableState.value
        if (rows.isEmpty() || rows.size > 8 || s.bulkWorking || s.restoring || !s.loaded || s.loadFailed || controller == null ||
            rows.any { it.id == s.current?.id || it.id in s.completed || it.id in s.archived || BrinkYouTubeFeedUrl.isWatch(it) }) return
        stopClipPreview()
        val ticket = ++playIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        pendingPlayJob?.cancel()
        pendingPlayJob = viewModelScope.launch {
            try {
                val index = withContext(Dispatchers.IO) { BrinkNamedQueues.index(getApplication()) }
                if (ticket != playIntentGeneration || epoch != BrinkStorage.restoreEpoch()) return@launch
                if (index.entries.size >= 16 && index.entries.none { it.id == BrinkNamedQueues.COMMUTE }) {
                    message(R.string.brink_mix_queue_full)
                    return@launch
                }
                rows.forEach { playbackPreviews.put(it, playbackPreviewSource()) }
                if (switchQueue(BrinkNamedQueues.COMMUTE, index.revision, epoch, rows.map { it.id })) {
                    onStarted()
                } else message(R.string.brink_queue_switch_failed)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_queue_switch_failed) }
        }
    }

    private fun startPlaying(episode: Episode, positionMs: Long?, replay: Boolean, ended: Boolean) {
        val player = controller ?: return
        // Offline, a stream spun for about a minute of retries before any error. Say why up front; playback still
        // tries, so a cached stream or a returning connection plays.
        val local = mutableState.value.downloads[episode.id]?.let {
            it.status == DownloadManager.STATUS_SUCCESSFUL && !it.localUri.isNullOrBlank()
        } == true
        if (BrinkConnectivity.online.value == false && episode.audio.startsWith("http") && !local)
            message(R.string.brink_ui2_help_tip_connection)
        val requestedPosition = BrinkPlaybackActionPolicy.requestedPosition(positionMs, replay || ended).let { requested ->
            if (positionMs == null && requested == 0L) BrinkShowPlaybackPolicy.initialPosition(0, showPreferences(episode.showId).skipIntroSeconds) else requested
        }
        val resolved = mediaItem(episode)
        if (player.currentMediaItem?.mediaId == episode.id) {
            val preparationStart = requestedPosition?.takeIf {
                player.playbackState == Player.STATE_IDLE && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL &&
                    !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            }
            if (preparationStart != null && preparationStart <= BrinkEpisodeCommands.MAX_POSITION_MS &&
                player.isSessionCommandAvailable(BrinkEpisodeCommands.command)) {
                playFromUnpreparedPosition(player, episode.id, preparationStart)
                return
            }
            if (preparationStart != null || player.currentMediaItem?.localConfiguration?.uri != resolved.localConfiguration?.uri) {
                val remaining = (player.currentMediaItemIndex + 1 until player.mediaItemCount).map(player::getMediaItemAt)
                player.setMediaItems(listOf(resolved) + remaining, 0, requestedPosition ?: if (replay) 0 else player.currentPosition)
            } else if (requestedPosition != null || replay) player.seekTo((requestedPosition ?: 0).coerceAtLeast(0))
            if (player.playbackState == Player.STATE_IDLE || ended) player.prepare()
            player.play()
        } else {
            val savedResume = requestedPosition ?: mutableState.value.resumes[episode.id]?.positionMs ?: 0L
            val resume = if (requestedPosition == null) BrinkShowPlaybackPolicy.initialPosition(savedResume, showPreferences(episode.showId).skipIntroSeconds) else savedResume
            if (player.currentMediaItem == null) {
                startDetachedPlayback(resolved, resume, requestedPosition)
                return
            }
            // Engine items are authoritative; a fresh automatic addition may not be indexed by the UI yet.
            val interrupted = player.currentMediaItem?.takeIf {
                BrinkPlaybackActionPolicy.keepsInterrupted(player.currentPosition, player.duration, it.mediaId in mutableState.value.completed)
            }
            val queue = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                .map(player::getMediaItemAt).filterNot { it.mediaId == episode.id || it.mediaId == interrupted?.mediaId }
            player.setMediaItems((listOf(resolved) + listOfNotNull(interrupted) + queue).distinctBy { it.mediaId }, 0, resume)
            player.prepare(); player.play()
        }
        mutableState.update { it.copy(error = null) }; syncPlayer()
    }
    private fun playFromUnpreparedPosition(player: MediaController, id: String, position: Long) {
        val intent = playIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        // MediaController drops seeks on a restored placeholder. The service can set the engine's
        // position before preparing it and start without applying a resume rewind.
        pendingPlayJob = viewModelScope.launch {
            try {
                val result = player.sendCustomCommand(BrinkEpisodeCommands.command,
                    BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayFrom, id, epoch, position)).awaitPlayerMenu()
                if (intent != playIntentGeneration || epoch != BrinkStorage.restoreEpoch()) return@launch
                if (result.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                    mutableState.update { it.copy(error = null) }
                    syncPlayer()
                } else message(R.string.brink_msg_playback_could_not_start_at_that_positio_e67be8)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (intent == playIntentGeneration && epoch == BrinkStorage.restoreEpoch())
                    message(R.string.brink_msg_playback_could_not_start_at_that_positio_e67be8)
            }
        }
    }
    private fun startDetachedPlayback(item: MediaItem, position: Long, requestedPosition: Long?) {
        val player = controller ?: return
        val intent = playIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        val timeline = timelineRevision
        detachedQueueIntentSerial++
        pendingPlayJob = viewModelScope.launch {
            try {
                repeat(3) {
                    val queueIntent = detachedQueueIntentSerial
                    val task = currentCoroutineContext()
                    val (queue, revision) = BrinkPersistenceExecutor.submit {
                        BrinkStorage.transaction(getApplication()) {
                            task.ensureActive()
                            val saved = playbackStore.snapshot()
                            val version = BrinkStorage.playbackRevision()
                            // Play tapped while the service was still restoring the saved episode: that half-played
                            // episode waits at the top of Up Next, as it would once restored. It used to vanish.
                            val interrupted = saved.currentId?.takeIf { it != item.mediaId && it !in progressStore.completedIds() }
                                ?.let { BrinkCatalogStore.preview(getApplication(), it) }
                                ?.takeIf { BrinkPlaybackActionPolicy.keepsInterrupted(saved.positionMs, it.durationSeconds * 1000, completed = false) }
                            val items = BrinkDetachedPlaybackPlan.pending((listOfNotNull(interrupted?.id) + saved.queue).distinct(), item.mediaId,
                                resolve = { id -> BrinkCatalogStore.preview(getApplication(), id)?.let(::mediaItem) },
                                checkActive = { task.ensureActive() })
                            items to version
                        }
                    }.awaitDurably()
                    if (intent != playIntentGeneration || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    // The restore finished first: start it the way Play does with a current episode, which keeps the
                    // half-played one and Up Next. This used to give up silently, so the tap did nothing.
                    if (player.currentMediaItem != null) {
                        val sameEpisode = player.currentMediaItem?.mediaId == item.mediaId
                        if (!sameEpisode || requestedPosition != null) {
                            val episode = withContext(Dispatchers.IO) { episodePreview(item.mediaId) }
                            val nowPlaying = player.currentMediaItem
                            if (episode != null && intent == playIntentGeneration && epoch == BrinkStorage.restoreEpoch() && nowPlaying != null) {
                                val start = if (nowPlaying.mediaId == item.mediaId) requestedPosition else position
                                startPlaying(episode, start, replay = false, ended = false)
                            }
                        } else { player.prepare(); player.play() }
                        return@launch
                    }
                    if (timeline != timelineRevision) return@launch
                    if (queueIntent != detachedQueueIntentSerial) return@repeat
                    val current = BrinkStorage.playbackRevision()
                    if (revision.library != current.library || revision.playback != current.playback) return@repeat
                    player.setMediaItems((listOf(item) + queue).distinctBy { it.mediaId }, 0, position)
                    player.prepare(); player.play()
                    mutableState.update { it.copy(error = null) }; syncPlayer()
                    return@launch
                }
                message(R.string.brink_msg_up_next_changed_tap_play_again_6bffca)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (intent == playIntentGeneration && epoch == BrinkStorage.restoreEpoch())
                message(R.string.brink_msg_playback_could_not_start_while_preservin_4661e2) }
        }
    }
    /** Retry the current source without rebuilding its queue or applying replay-from-zero semantics. */
    fun retryPlayback() {
        val player = controller ?: return
        if (mutableState.value.restoring || mutableState.value.loadFailed || player.currentMediaItem == null) return
        stopClipPreview()
        ++playIntentGeneration; pendingPlayJob?.cancel(); pendingPlayJob = null
        val position = BrinkPlaybackActionPolicy.retryPosition(player.currentPosition, mutablePosition.value)
        player.prepare()
        if (player.currentPosition != position) player.seekTo(position)
        player.play()
        syncPlayer()
    }
    fun playFromVoiceSearch(query: String): Boolean {
        val state = mutableState.value
        val player = controller ?: return false
        if (!state.loaded || state.restoring || state.loadFailed || query.isBlank() || query.length > 200 || query.any(Char::isISOControl)) return false
        stopClipPreview()
        ++playIntentGeneration; pendingPlayJob?.cancel(); pendingPlayJob = null
        player.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build()).build())
        player.prepare(); player.play()
        return true
    }
    /** Explicit launcher resume is idempotent: repeated launches never pause existing audio. */
    fun resumeFromShortcut(): Boolean {
        val state = mutableState.value
        val player = controller ?: return false
        if (!state.loaded || state.restoring || state.loadFailed) return false
        if (player.isPlaying || player.playWhenReady) return true
        if (player.currentMediaItem == null && savedPlaybackForRestore?.currentId == null && savedPlaybackForRestore?.queue.isNullOrEmpty()) {
            message(R.string.brink_msg_choose_an_episode_to_start_listening_f1303a); return false
        }
        if (player.currentMediaItem != null && player.playbackState == Player.STATE_IDLE) player.prepare()
        // The shared service callback resolves a cold timeline before applying explicit Play.
        player.play()
        return true
    }
    fun togglePlayback() {
        openYouTubeSession()?.let { it.toggle(); return }
        stopClipPreview()
        if (pendingPlayJob?.isActive == true) {
            ++playIntentGeneration; pendingPlayJob?.cancel(); pendingPlayJob = null
            return
        }
        val player = controller ?: return
        if (BrinkPlaybackActionPolicy.shouldPause(player.isPlaying, player.playWhenReady, player.playerError != null, player.playbackState == Player.STATE_ENDED)) player.pause()
        else mutableState.value.current?.let { current ->
            // A finished episode with Up Next waiting: Play starts the next one. It used to restart the finished
            // episode from 0:00 and clear its played mark. Replaying it from its own row still works.
            val finished = player.playbackState == Player.STATE_ENDED || current.id in mutableState.value.completed
            val next = if (finished) pendingQueue().firstOrNull { it != current.id } else null
            if (next == null) play(current)
            else viewModelScope.launch {
                val episode = withContext(Dispatchers.IO) { episodePreview(next) }
                if (episode != null && controller?.currentMediaItem?.mediaId == current.id) play(episode) else if (episode == null) play(current)
            }
        }
    }
    fun playPlaylist(id: String) {
        val playlist = mutableState.value.playlists.firstOrNull { it.id == id } ?: return
        playEpisodeBatch(playlist.episodeIds, BrinkAutoPlaySource.Playlist(playlist.id))
    }
    /** Read only by the visible transcript on the controller's main application looper. */
    fun transcriptPlaybackPosition(episodeId: String): Long {
        val player = controller
        return if (player != null && player.currentMediaItem?.mediaId == episodeId) player.currentPosition
        else mutablePosition.value.takeIf { mutableState.value.current?.id == episodeId } ?: -1L
    }
    fun seek(position: Long) {
        openYouTubeSession()?.let { it.seek(position); return }
        stopClipPreview()
        val player = controller ?: return
        val target = position.coerceIn(0, mutableState.value.durationMs.coerceAtLeast(0))
        // Publish the target at once: the position ticker only catches up on its next poll, so the scrubber and
        // time labels jumped back to the old position after a drag or skip, then forward.
        if (player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) { player.seekTo(target); mutablePosition.value = target; return }
        // Until an episode is prepared (the one restored at launch waits for play), Media3 reports it as
        // unseekable and the controller drops seeks: scrubber, skip buttons. The service applies them instead.
        val id = player.currentMediaItem?.mediaId ?: return
        if (!player.isSessionCommandAvailable(BrinkEpisodeCommands.command)) return
        mutablePosition.value = target
        runCatching { player.sendCustomCommand(BrinkEpisodeCommands.command,
            BrinkEpisodeCommands.args(BrinkEpisodeCommand.Seek, id, BrinkStorage.restoreEpoch(), target)) }
    }
    fun skip(seconds: Int) {
        openYouTubeSession()?.let { it.seek(it.position.longValue + seconds * 1000L); return }
        seek(mutablePosition.value + seconds * 1000L)
    }
    fun setSpeed(speed: Float) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        openYouTubeSession()?.let { session ->
            session.setRate(speed)
            val showId = session.playback.episode.showId
            if (showPreferences(showId).customPlayback) updateShowPreferences(showId) { it.copy(speed = speed) }
            else updatePlaybackSettings { it.copy(speed = speed) }
            return
        }
        val current = mutableState.value.current
        if (current != null && showPreferences(current.showId).customPlayback) {
            updateShowPreferences(current.showId) { it.copy(speed = speed) }; return
        }
        updatePlaybackSettings { it.copy(speed = speed) }
    }
    private fun readRuntimeSettings() {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val playback = playbackSettingsStore.snapshot()
        val timer = BrinkSleepStore.snapshot(getApplication())
        val settings = BrinkSleepStore.settings(getApplication())
        val sleepUntil = timer.deadlineMs.takeIf { timer.mode == BrinkSleepMode.Time }
        mutableState.update {
            if (it.playbackSettings == playback && it.skipSilence == playback.skipSilence &&
                it.volumeBoost == playback.volumeBoost && it.sleepTimer == timer &&
                it.sleepSettings == settings && it.sleepUntil == sleepUntil) it
            else it.copy(playbackSettings = playback, skipSilence = playback.skipSilence,
                volumeBoost = playback.volumeBoost, sleepTimer = timer, sleepSettings = settings,
                sleepUntil = sleepUntil)
        }
    }
    private val librarySettingsStore by lazy { BrinkLibrarySettingsStore(application) }
    private var librarySettingsEdits = 0L
    internal fun readLibrarySettings() {
        val epoch = BrinkStorage.restoreEpoch(); val ticket = librarySettingsEdits
        viewModelScope.launch {
            try {
                val value = BrinkPersistenceExecutor.submit { librarySettingsStore.snapshot() }.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch() && ticket == librarySettingsEdits) {
                    mutableState.update { it.copy(librarySettings = value) }
                    BrinkNightMode.apply(getApplication(), value.theme)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Defaults stay in use; the next edit rewrites the record. */ }
        }
    }
    /** Library, appearance and region choices; the transform also runs against the saved copy on the writer. */
    fun updateLibrarySettings(transform: (BrinkLibrarySettings) -> BrinkLibrarySettings) {
        val state = mutableState.value
        if (state.restoring || state.loadFailed) return
        val previousRegion = state.librarySettings.storefront()
        val value = runCatching { transform(state.librarySettings).validated() }.getOrElse { message(R.string.brink_msg_that_library_change_could_not_be_saved_29171e); return }
        librarySettingsEdits++
        mutableState.update { it.copy(librarySettings = value) }
        val write = enqueueMutation { librarySettingsStore.save(transform(librarySettingsStore.snapshot())) }
        // With the write queued: a theme change can recreate the activity (the ViewModel survives).
        if (value.theme != state.librarySettings.theme) BrinkNightMode.apply(getApplication(), value.theme)
        viewModelScope.launch {
            try { write.awaitDurably(); readLibrarySettings() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { readLibrarySettings() }
            if (value.storefront() != previousRegion) repository.clearDirectoryCache(); searchAnswers.clear()
        }
    }
    /** Pocket Casts "Refresh all artwork": drop cached images so publisher artwork downloads again when shown. */
    fun refreshArtwork() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val loader = coil3.SingletonImageLoader.get(app)
                    loader.memoryCache?.clear(); loader.diskCache?.clear()
                    clearBrinkArtworkColors()
                }
                BrinkPersistenceExecutor.submit { BrinkPlayerWidgets.refresh(app) }
                mutableState.update { it.copy(artworkGeneration = it.artworkGeneration + 1) }
                message(R.string.brink_msg_artwork_will_refresh_as_it_appears_2c7c92)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_artwork_could_not_be_refreshed_try_again_297c07) }
        }
    }
    private var externalEditRevision = -1L
    /** Notification/car actions may change likes or a show's speed in the service; adopt them here. */
    private fun readExternalEdits() {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val revision = preferences.getLong(BrinkExternalEdits.KEY, 0)
        if (revision == externalEditRevision) return
        externalEditRevision = revision
        val epoch = BrinkStorage.restoreEpoch()
        val likedTicket = likedEditGeneration
        val showTicket = showPreferencesEditGeneration
        viewModelScope.launch {
            try {
                val (liked, shows) = BrinkPersistenceExecutor.submit { preferences.getStringSet("liked", emptySet()).orEmpty().toSet() to showPreferencesStore.snapshot() }.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring && externalEditRevision == revision) {
                    mutableState.update { it.copy(
                        liked = if (likedTicket == likedEditGeneration) liked else it.liked,
                        showPreferences = if (showTicket == showPreferencesEditGeneration) shows else it.showPreferences,
                    ) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (externalEditRevision == revision) externalEditRevision = -1 }
        }
    }
    /** Mark the playing episode played through the service-owned ticketed action. */
    fun markCurrentPlayed() {
        openYouTubeSession()?.let { session ->
            recordYouTubeProgress(session.playback.episode.id, session.durationMs, 0, completed = true)
            closeYouTube(); message(R.string.brink_msg_marked_as_played_1ee7bc); return
        }
        val id = controller?.currentMediaItem?.mediaId ?: return
        viewModelScope.launch {
            val view = openPlayerMenu(id) ?: run { message(R.string.brink_msg_playback_changed_try_again_a708ed); return@launch }
            if (executePlayerMenu(view, BrinkPlayerMenuAction.MarkPlayed)) message(R.string.brink_msg_marked_as_played_1ee7bc)
        }
    }
    /** Pocket Casts Clear Up Next: removes every waiting episode, keeping the current one; history keeps a copy. */
    fun clearQueue() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val player = controller ?: return
        val pending = if (player.currentMediaItem == null) state.queue else
            (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (pending.isEmpty()) return
        rememberQueueEdit("Before clearing Up Next", pending)
        if (player.currentMediaItem == null) {
            mutableState.update { it.copy(queue = emptyList()) }; saveDetachedQueue(BrinkDetachedQueueEdit.Remove(pending.toSet()))
        } else { player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount); syncPlayer() }
        message(R.string.brink_msg_up_next_cleared_restore_it_from_queue_hi_8b44df)
    }
    /** Stop and dismiss the current episode; Up Next stays for the next Play. */
    fun endPlayback() {
        if (openYouTubeSession() != null) { closeYouTube(); return }
        val state = mutableState.value
        val player = controller ?: return
        if (!state.loaded || state.restoring || state.loadFailed || player.currentMediaItem == null) return
        stopClipPreview()
        ++playIntentGeneration; pendingPlayJob?.cancel(); pendingPlayJob = null
        val epoch = BrinkStorage.restoreEpoch()
        viewModelScope.launch {
            try {
                val result = player.sendCustomCommand(BrinkEpisodeCommands.command, BrinkEpisodeCommands.args(BrinkEpisodeCommand.EndPlayback, null, epoch)).awaitPlayerMenu()
                if (result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) message(R.string.brink_msg_playback_could_not_end_try_again_8adbc4)
                syncPlayer(); refreshDetachedQueue()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_playback_could_not_end_try_again_8adbc4) }
        }
    }
    internal fun setPlayerVideoAsAudio(episodeId: String, enabled: Boolean) {
        val state = mutableState.value
        if (state.current?.id != episodeId || !state.canSwitchVideoToAudio || state.youtubePlayback != null) return
        updatePlaybackSettings { it.copy(videoAsAudio = enabled) }
    }

    fun updatePlaybackSettings(transform: (BrinkPlaybackSettings) -> BrinkPlaybackSettings) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation { playbackSettingsStore.save(transform(playbackSettingsStore.snapshot()).validated()) }
        viewModelScope.launch {
            try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch()) { readRuntimeSettings(); syncPlayer(); syncYouTubeSpeed() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    internal fun applyPlaybackSettings(
        showId: String?,
        updateGlobal: ((BrinkPlaybackSettings) -> BrinkPlaybackSettings)?,
        updateShow: ((BrinkShowPreferences) -> BrinkShowPreferences)?,
    ) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        if (updateGlobal == null && (showId == null || updateShow == null)) return
        val epoch = BrinkStorage.restoreEpoch()
        var savedShow: BrinkShowPreferences? = null
        val write = enqueueMutation {
            if (updateGlobal != null) playbackSettingsStore.save(updateGlobal(playbackSettingsStore.snapshot()))
            if (showId != null && updateShow != null) {
                val updated = updateShow(showPreferencesStore.get(showId))
                showPreferencesStore.save(showId, updated)
                savedShow = updated
            }
        }
        viewModelScope.launch {
            try {
                write.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    val committed = savedShow
                    if (showId != null && committed != null) mutableState.update { it.copy(showPreferences = it.showPreferences + (showId to committed)) }
                    readRuntimeSettings(); syncPlayer(); syncYouTubeSpeed()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    private fun sleepCommand(action: () -> Unit) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation(action)
        viewModelScope.launch {
            try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch()) readRuntimeSettings() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    fun startSleepMinutes(value: Int) { sleepCommand { BrinkSleepStore.startMinutes(getApplication(), value) }
        announceSleep(R.plurals.brink_p12_sleep_set_minutes, value) }
    fun startSleepEpisodes(value: Int) { sleepCommand { BrinkSleepStore.startEpisodes(getApplication(), value) }
        announceSleep(R.plurals.brink_p12_sleep_set_episodes, value, single = R.string.brink_p12_sleep_set_this_episode) }
    fun startSleepChapters(value: Int) { sleepCommand { BrinkSleepStore.startChapters(getApplication(), value) }
        announceSleep(R.plurals.brink_p12_sleep_set_chapters, value, single = R.string.brink_p12_sleep_set_this_chapter) }
    fun addSleepMinutes(value: Int) { sleepCommand { BrinkSleepStore.addMinutes(getApplication(), value) }
        announceSleep(R.plurals.brink_p12_sleep_extended, value) }
    fun restartSleepTimer() = sleepCommand { BrinkSleepStore.restart(getApplication()) }
    fun cancelSleepTimer() { sleepCommand { BrinkSleepStore.cancel(getApplication()) }; announceSleep(null, 0) }
    /** TalkBack hears the timer change once the sheet has closed (iPhone 12-12); never for the silent launch restore. */
    private fun announceSleep(@androidx.annotation.PluralsRes plural: Int?, count: Int, @androidx.annotation.StringRes single: Int? = null) {
        val app = getApplication<Application>()
        if (!BrinkAssistiveTiming.touchExploration(app)) return
        // "This episode" is its own string: plural 'one' also covers 0, 21 and more in many languages.
        val text = when {
            plural == null -> app.getString(R.string.brink_p12_sleep_off)
            count == 1 && single != null -> app.getString(single)
            else -> app.resources.getQuantityString(plural, count, count)
        }
        viewModelScope.launch { kotlinx.coroutines.delay(600); BrinkAssistiveTiming.announce(app, text) }
    }
    fun updateSleepSettings(transform: (BrinkSleepSettings) -> BrinkSleepSettings) = sleepCommand {
        BrinkSleepStore.saveSettings(getApplication(), transform(BrinkSleepStore.settings(getApplication())).validated())
    }
    fun sleep(minutes: Int?) { if (minutes == null) cancelSleepTimer() else startSleepMinutes(minutes) }
    internal suspend fun publisherAdAction(id: String, start: Long? = null, undo: String? = null): String? {
        val player = controller ?: return null
        if (mutableState.value.restoring || mutableState.value.current?.id != id) return null
        return try {
            val outcome = player.sendCustomCommand(BrinkPublisherAdCommands.command,
                BrinkPublisherAdCommands.args(id, start, undo)).awaitPlayerMenu()
            if (outcome.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                message(R.string.brink_msg_this_ad_chapter_could_not_be_skipped_saf_eed7ea); null
            } else { syncPlayer(); outcome.extras.getString("undo") }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message(R.string.brink_msg_this_ad_chapter_could_not_be_skipped_saf_eed7ea); null }
    }
    /**
     * The service jumped past a publisher-marked ad on its own. Undo goes when the service's receipt expires, even if
     * the app was in the background, so it never reappears later as a button that cannot work.
     */
    private fun offerPublisherAdUndo(id: String, receipt: String, detected: Boolean) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.current?.id != id) return
        val item = BrinkUndo(if (detected) R.string.brink_auto_ad_skipped else R.string.brink_publisher_ad_skipped, BrinkStorage.restoreEpoch()) {
            viewModelScope.launch { publisherAdAction(id, undo = receipt) }
        }
        mutableUndo.value = item
        // Match the service window, leaving a little time to deliver the command.
        val window = BrinkAssistiveTiming.undoWindowMs(getApplication(), 10_000) - 500
        viewModelScope.launch { kotlinx.coroutines.delay(window); mutableUndo.compareAndSet(item, null) }
    }
    internal suspend fun openPlayerMenu(id: String): BrinkPlayerMenuView? {
        val state = mutableState.value
        val player = controller ?: return null
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return null
        val epoch = BrinkStorage.restoreEpoch()
        return try {
            val result = player.sendCustomCommand(BrinkPlayerMenuCommands.open, BrinkPlayerMenuCommands.opening(id, epoch)).awaitPlayerMenu()
            if (result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) null
            else BrinkPlayerMenuView.decode(result.extras)?.takeIf { it.id == id && it.epoch == epoch }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
    internal suspend fun executePlayerMenu(target: BrinkPlayerMenuView, action: BrinkPlayerMenuAction): Boolean {
        val state = mutableState.value
        val player = controller ?: return false
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking || target.epoch != BrinkStorage.restoreEpoch()) return false
        return try {
            val result = player.sendCustomCommand(BrinkPlayerMenuCommands.execute, BrinkPlayerMenuCommands.execution(target.token, action)).awaitPlayerMenu()
            if (target.epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) false
            else if (result.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) { syncPlayer(); readProgress(force = true); true }
            else { message(R.string.brink_msg_playback_changed_open_episode_actions_ag_0afb81); false }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message(R.string.brink_msg_episode_actions_could_not_finish_try_aga_9e7db9); false }
    }
    internal fun episodeRowAction(episode: Episode, play: () -> Unit) {
        val state = mutableState.value
        val action = BrinkEpisodeRowPolicy.primary(state, episode)
        if (!BrinkEpisodeRowPolicy.enabled(action, state)) return
        when (action) {
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.Play,
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.RetryPlayback -> play()
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.Pause -> togglePlayback()
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.MarkUnplayed -> markCompleted(episode.id)
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.Download -> download(episode)
            club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.CancelDownload -> removeDownload(episode.id)
        }
    }
    internal fun episodeQueueSwipe(episode: Episode) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking || !state.connected) return
        if (controller?.currentMediaItem?.mediaId == episode.id) return
        when (BrinkEpisodeRowPolicy.queue(state, episode.id)) {
            club.cred.brink.thirdparty.PocketCastsQueueRowAction.Next -> enqueue(episode, true)
            club.cred.brink.thirdparty.PocketCastsQueueRowAction.Last -> enqueue(episode, false)
            club.cred.brink.thirdparty.PocketCastsQueueRowAction.Remove -> removeQueued(episode.id)
            null -> Unit
        }
    }
    fun enqueue(episode: Episode, next: Boolean = false, announce: Boolean = true) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        // The audio queue can't hold a YouTube video: it plays only in YouTube's embedded player.
        if (BrinkYouTubeFeedUrl.isWatch(episode)) { message(R.string.brink_youtube_up_next_unsupported); return }
        if (episode.id in state.archived) {
            val epoch = BrinkStorage.restoreEpoch()
            val write = enqueueMutation { archiveStore.unarchive(listOf(episode.id)) }
            viewModelScope.launch {
                try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) { readArchiveState(); enqueueAccepted(episode, next, announce) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Ordered writer reports failure. */ }
            }
        } else enqueueAccepted(episode, next, announce)
    }
    internal fun dropEpisodeNext(episode: Episode, playing: String): BrinkQueueDrop? {
        val s = mutableState.value
        if (!s.loaded || !s.connected || s.restoring || s.loadFailed || s.bulkWorking ||
            s.current?.id != playing || controller?.currentMediaItem?.mediaId != playing ||
            episode.id in s.archived || BrinkYouTubeFeedUrl.isWatch(episode)) return null
        val change = BrinkQueueDrop.capture(episode.id, playing, BrinkStorage.restoreEpoch(), pendingQueue())
        if (change == null) {
            if (episode.id != playing) message(R.string.brink_msg_playing_next_b23445)
            return null
        }
        enqueueAccepted(episode, next = true, announce = false)
        return change
    }

    internal fun undoEpisodeDrop(change: BrinkQueueDrop) {
        val s = mutableState.value
        if (!s.loaded || !s.connected || s.restoring || s.loadFailed || s.bulkWorking) return
        val target = change.undoIndex(controller?.currentMediaItem?.mediaId, BrinkStorage.restoreEpoch(), pendingQueue()) ?: return
        if (target < 0) removeQueued(change.id) else moveQueuedTo(change.id, target)
    }

    private fun enqueueAccepted(episode: Episode, next: Boolean, announce: Boolean = true) {
        val player = controller ?: return
        val s = mutableState.value
        val audioKey = BrinkQueueIdentity.normalizedAudioKey(episode.audio)
        val currentUriKey = BrinkQueueIdentity.normalizedAudioKey(player.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty())
        if (episode.id == player.currentMediaItem?.mediaId ||
            episode.id == s.current?.id ||
            (s.current != null && BrinkQueueIdentity.sameRelease(episode, s.current)) ||
            (audioKey.isNotEmpty() && audioKey == currentUriKey)) return
        if (!s.loaded || s.restoring || s.loadFailed || s.bulkWorking) return
        val active = player.currentMediaItem != null
        if (active) {
            val firstPending = player.currentMediaItemIndex + 1
            val existingIndex = (firstPending until player.mediaItemCount).firstOrNull { index ->
                val item = player.getMediaItemAt(index)
                item.mediaId == episode.id ||
                    (audioKey.isNotEmpty() && BrinkQueueIdentity.normalizedAudioKey(item.localConfiguration?.uri?.toString().orEmpty()) == audioKey)
            }
            if (existingIndex != null) {
                val matchedId = player.getMediaItemAt(existingIndex).mediaId
                // Re-queuing an existing episode (even via an alternate audio link) is one move.
                moveQueuedTo(matchedId, if (next) 0 else player.mediaItemCount - firstPending - 1)
                if (announce) message(if (next) R.string.brink_msg_playing_next_b23445 else R.string.brink_msg_moved_to_the_end_of_up_next_f23155)
                return
            }
        }
        val edit = BrinkDetachedQueueEdit.Add(listOf(episode.id), next)
        BrinkAutoQueueOwnership.manual(getApplication(), listOf(episode.id))
        mutableState.update { it.copy(queue = edit.apply(it.queue)) }
        if (active) {
            if (next) player.addMediaItem(player.currentMediaItemIndex + 1, mediaItem(episode)) else player.addMediaItem(mediaItem(episode))
        } else saveDetachedQueue(edit)
        if (announce) message(if (next) R.string.brink_msg_playing_next_b23445 else R.string.brink_msg_added_to_up_next_a2f639)
    }
    private fun rememberQueueEdit(label: String, pending: List<String> = mutableState.value.queue) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val captured = pending.toList()
        BrinkPersistenceExecutor.mutate(getApplication(), epoch) {
            BrinkQueueHistoryStore.capture(getApplication(), label, captured, epoch)
        }.whenComplete { result, failure ->
            if (failure != null || result == BrinkQueueHistoryCapture.Failed || result == BrinkQueueHistoryCapture.TooLarge)
                viewModelScope.launch {
                    if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                        message(R.string.brink_msg_queue_changed_but_its_undo_history_could_2550bd)
                }
        }
    }

    internal fun sortQueue(mode: BrinkQueueSort) {
        val state = mutableState.value
        val player = controller ?: return
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        detachedQueueIntentSerial++
        mutableState.update { it.copy(bulkWorking = true) }
        val future = try { player.sendCustomCommand(BrinkQueueSortCommands.sort, BrinkQueueSortCommands.arguments(mode, epoch)) }
        catch (_: Exception) {
            mutableState.update { it.copy(bulkWorking = false) }
            message(R.string.brink_msg_up_next_could_not_be_sorted_try_again_0575e0)
            return
        }
        future.addListener({
            if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                try {
                    val result = future.get()
                    if (result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS)
                        messageOr(result.extras.getString("message"), R.string.brink_msg_up_next_could_not_be_sorted_try_again_0575e0)
                    else {
                        if (player.currentMediaItem == null) refreshDetachedQueue() else syncPlayer()
                        message(when {
                            !result.extras.getBoolean("changed") -> R.string.brink_msg_up_next_is_already_in_this_order_574c59
                            !result.extras.getBoolean("saved", true) -> R.string.brink_msg_queue_sorted_saving_will_retry_747997
                            !result.extras.getBoolean("undoSaved", true) -> R.string.brink_msg_queue_sorted_undo_history_could_not_be_s_aa1ded
                            else -> R.string.brink_msg_queue_sorted_undo_in_queue_history_f59f12
                        })
                    }
                } catch (_: Exception) { message(R.string.brink_msg_up_next_could_not_be_sorted_try_again_0575e0) }
                finally { mutableState.update { it.copy(bulkWorking = false) } }
            }
        }, { it.run() })
    }

    internal suspend fun switchQueue(id: String, revision: String, epoch: Long, mix: List<String>? = null): Boolean {
        val player = controller ?: return false
        val state = mutableState.value
        if (state.restoring || state.loadFailed || !state.loaded || state.bulkWorking || epoch != BrinkStorage.restoreEpoch()) return false
        detachedQueueIntentSerial++
        val args = android.os.Bundle().apply {
            putString("entry", id)
            putString("generation", revision)
            putLong("epoch", epoch)
            putBoolean("named", true)
            if (mix != null) putStringArrayList("commute", ArrayList(mix))
            putString("action", BrinkQueueHistoryAction.Replace.name)
        }
        val future = player.sendCustomCommand(BrinkQueueHistoryCommands.restore, args)
        val result = withContext(Dispatchers.IO) { future.get() }
        if (epoch != BrinkStorage.restoreEpoch() || result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) return false
        if (player.currentMediaItem == null) refreshDetachedQueue() else syncPlayer()
        readArchiveState()
        val missing = result.extras.getInt("missing")
        if (missing > 0) message(BrinkNotice.plural(R.plurals.brink_msg_unavailable_episodes_skipped_04177c, missing))
        return true
    }

    internal fun restoreQueueHistory(history: BrinkQueueHistoryResolved, action: BrinkQueueHistoryAction) {
        if (mutableState.value.restoring || mutableState.value.loadFailed || !mutableState.value.loaded) return
        val player = controller ?: return
        val epoch = BrinkStorage.restoreEpoch()
        if (history.restoreEpoch != epoch) { message(R.string.brink_msg_this_queue_history_belongs_to_an_older_l_2a20e1); return }
        detachedQueueIntentSerial++
        val future = player.sendCustomCommand(BrinkQueueHistoryCommands.restore, BrinkQueueHistoryCommands.arguments(history, action))
        future.addListener({
            viewModelScope.launch {
                if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                try {
                    val result = future.get()
                    if (result.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                        messageOr(result.extras.getString("message"), R.string.brink_msg_queue_changed_reopen_queue_history_and_t_e99d8b); return@launch
                    }
                    if (player.currentMediaItem == null) refreshDetachedQueue() else syncPlayer()
                    readArchiveState()
                    val missing = result.extras.getInt("missing", 0)
                    val restored = if (action == BrinkQueueHistoryAction.Replace) BrinkNotice.text(R.string.brink_msg_up_next_restored_4bc669) else {
                        val count = result.extras.getInt("added")
                        if (count == 0) BrinkNotice.text(R.string.brink_msg_no_episodes_to_add_46f603) else BrinkNotice.plural(R.plurals.brink_msg_added_to_up_next_508a7b, count)
                    }
                    message(restored + BrinkNotice.plural(R.plurals.brink_msg_unavailable_episodes_skipped_04177c, missing).takeIf { missing > 0 } +
                        BrinkNotice.text(R.string.brink_msg_undo_history_could_not_be_saved_c8c7a7).takeIf { !result.extras.getBoolean("undoSaved", true) })
                } catch (_: Exception) { message(R.string.brink_msg_queue_history_could_not_be_restored_plea_b3b1ef) }
            }
        }, { it.run() })
    }

    fun removeQueued(id: String) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val player = controller
        if (id in mutableState.value.queue) { rememberQueueEdit("Before removing an episode"); message(R.string.brink_msg_removed_from_up_next_410e02) }
        val active = player != null && player.currentMediaItem != null
        val index = if (active) (player.currentMediaItemIndex + 1 until player.mediaItemCount).firstOrNull {
            player.getMediaItemAt(it).mediaId == id
        } else null
        mutableState.update { it.copy(queue = it.queue - id) }
        if (active) {
            if (index != null) player.removeMediaItem(index)
            observedQueue = observedQueue - id
            observedQueueRevision = timelineRevision
            observedQueueIndex = player.currentMediaItemIndex
            observedTimelineSize = player.mediaItemCount
        } else {
            saveDetachedQueue(BrinkDetachedQueueEdit.Remove(setOf(id)))
        }
    }
    fun moveQueue(id: String, direction: Int) {
        val from = mutableState.value.queue.indexOf(id)
        val to = from + direction
        if (from < 0 || to !in mutableState.value.queue.indices) return
        moveQueuedTo(id, to)
    }
    /** Commit one timeline move on drop, never a sequence of writes during pointer movement. */
    fun moveQueuedTo(id: String, targetIndex: Int) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val player = controller
        val active = player != null && player.currentMediaItem != null
        val pending = if (active) (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            else mutableState.value.queue
        val reordered = BrinkQueueOrder.move(pending, id, targetIndex)
        if (reordered == pending) return
        rememberQueueEdit("Before reordering", pending)
        val from = pending.indexOf(id)
        val to = reordered.indexOf(id)
        mutableState.update { it.copy(queue = reordered) }
        if (active) {
            player.moveMediaItem(player.currentMediaItemIndex + 1 + from, player.currentMediaItemIndex + 1 + to)
            observedQueue = reordered
            observedQueueRevision = timelineRevision
            observedQueueIndex = player.currentMediaItemIndex
            observedTimelineSize = player.mediaItemCount
        } else {
            saveDetachedQueue(BrinkDetachedQueueEdit.Move(id, reordered.getOrNull(to + 1)))
        }
    }
    private fun saveDetachedQueue(edit: BrinkDetachedQueueEdit) {
        detachedQueueIntentSerial++
        var applied = false
        val write = enqueueMutation {
            // Rebase operations onto the latest snapshot. An acknowledged automatic addition
            // must survive an older UI queue that was rendered before its committed event.
            val saved = playbackStore.snapshot()
            if (saved.currentId == null) { playbackStore.detachedQueue(edit.apply(saved.queue)); applied = true }
        }
        viewModelScope.launch {
            try {
                val committed = write.awaitDurably()
                if (committed != null && !applied && !mutableState.value.restoring)
                    message(R.string.brink_msg_playback_changed_before_the_queue_edit_p_173ed9)
                refreshDetachedQueue()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { refreshDetachedQueue() }
        }
    }
    fun like(id: String) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val liking = id !in mutableState.value.liked
        updateLiked(setOf(id), liking)
        // iPhone 12-12: an Unlike offers Undo, which likes it again only if nothing liked it back meanwhile.
        if (!liking) {
            val epoch = BrinkStorage.restoreEpoch()
            mutableUndo.value = BrinkUndo(R.string.brink_p12_unliked, epoch) {
                if (epoch == BrinkStorage.restoreEpoch() && id !in mutableState.value.liked) updateLiked(setOf(id), true)
            }
        }
    }

    private fun updateLiked(ids: Set<String>, liked: Boolean): CompletableFuture<Unit?> {
        fun apply(current: Set<String>) = if (liked) current + ids else current - ids
        val ticket = ++likedEditGeneration
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(liked = apply(it.liked)) }
        val write = enqueueMutation {
            val current = BrinkStorage.stringSet(getApplication(), "brink-native", "liked")
            check(preferences.commitChanges { putStringSet("liked", apply(current)) })
        }
        viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* enqueueMutation reports the write failure. */ }
            finally {
                if (isActive && ticket == likedEditGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    val committed = BrinkStorage.stringSet(getApplication(), "brink-native", "liked")
                    mutableState.update { it.copy(liked = committed) }
                }
            }
        }
        return write
    }
    fun showPreferences(id: String): BrinkShowPreferences = mutableState.value.showPreferences[id] ?: BrinkShowPreferences()
    internal fun updateAutoQueueLimit(limit: Int) = autoQueueCommand {
        BrinkAutoQueueStore.setLimit(getApplication(), limit, BrinkStorage.restoreEpoch())
    }
    internal fun updateAutoQueueLimitBehaviour(behaviour: BrinkAutoQueueLimitBehaviour) = autoQueueCommand {
        BrinkAutoQueueStore.setLimitBehaviour(getApplication(), behaviour, BrinkStorage.restoreEpoch())
    }
    internal fun updateAutoQueueMode(id: String, mode: BrinkAutoQueueMode) {
        val wasOff = BrinkAutoQueueStore.mode(getApplication(), id) == BrinkAutoQueueMode.Off
        autoQueueCommand { BrinkAutoQueueStore.setMode(getApplication(), id, mode, BrinkStorage.restoreEpoch()) }
        if (wasOff && mode != BrinkAutoQueueMode.Off) queueNewestForAutoAdd(id, mode)
    }
    /**
     * Turning Auto Add on for one show starts with its newest available episode (iPhone 12-12); future releases follow
     * through the ledger. Played, archived, already queued, video and releases older than 14 days are passed over.
     */
    private fun queueNewestForAutoAdd(showId: String, mode: BrinkAutoQueueMode) {
        val app = getApplication<Application>()
        val epoch = BrinkStorage.restoreEpoch()
        viewModelScope.launch {
            val newest = withContext(Dispatchers.IO) {
                runCatching {
                    val state = mutableState.value
                    val now = System.currentTimeMillis()
                    val skip = state.completed + state.archived + state.queue + listOfNotNull(state.current?.id)
                    BrinkCatalogStore.latestEligiblePreview(app, showId, now, {}) { it !in skip }
                        ?.takeIf { it.publishedAt > now - BrinkAutoQueuePolicy.MAX_RELEASE_AGE_MS && !BrinkYouTubeFeedUrl.isWatch(it) }
                }.getOrNull()
            } ?: return@launch
            if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
            if (newest.id in mutableState.value.queue || newest.id == mutableState.value.current?.id) return@launch
            enqueue(newest, next = mode == BrinkAutoQueueMode.Next)
        }
    }
    internal fun updateAutoQueueShowLimit(id: String, limit: Int?) = autoQueueCommand {
        BrinkAutoQueueStore.setShowLimit(getApplication(), id, limit, BrinkStorage.restoreEpoch())
    }
    private fun autoQueueCommand(action: () -> Boolean) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation { brinkCheck(action(), R.string.brink_ui2_auto_queue_changed) }
        viewModelScope.launch {
            try { if (write.awaitDurably() != null && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                mutableState.update { it.copy(autoQueueVersion = it.autoQueueVersion + 1) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports persistence failure. */ }
        }
    }
    internal fun updateShowDisplay(id: String, value: BrinkShowDisplaySettings?) = displayCommand {
        BrinkShowDisplayStore.setOverride(getApplication(), id, value, BrinkStorage.restoreEpoch())
    }
    internal fun updateShowDisplaySort(id: String?, sort: BrinkShowEpisodeSort, applyToExisting: Boolean,
        legacy: BrinkShowSortOrder) = displayCommand {
        val settings = if (id == null) BrinkShowDisplayStore.defaults(getApplication()).settings
            else BrinkShowDisplayStore.effective(getApplication(), id, legacy).settings
        if (id == null) BrinkShowDisplayStore.setDefaults(getApplication(), settings.copy(sort = sort), applyToExisting, BrinkStorage.restoreEpoch())
        else BrinkShowDisplayStore.setOverride(getApplication(), id, settings.copy(sort = sort), BrinkStorage.restoreEpoch())
    }
    internal fun updateShowDisplayGrouping(id: String?, grouping: BrinkShowEpisodeGrouping, applyToExisting: Boolean,
        legacy: BrinkShowSortOrder) = displayCommand {
        val settings = if (id == null) BrinkShowDisplayStore.defaults(getApplication()).settings
            else BrinkShowDisplayStore.effective(getApplication(), id, legacy).settings
        if (id == null) BrinkShowDisplayStore.setDefaults(getApplication(), settings.copy(grouping = grouping), applyToExisting, BrinkStorage.restoreEpoch())
        else BrinkShowDisplayStore.setOverride(getApplication(), id, settings.copy(grouping = grouping), BrinkStorage.restoreEpoch())
    }
    private fun displayCommand(action: () -> Unit) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation(action)
        viewModelScope.launch {
            try { if (write.awaitDurably() != null && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                mutableState.update { it.copy(showDisplayVersion = it.showDisplayVersion + 1) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports persistence failure. */ }
        }
    }
    internal suspend fun indexShowEpisodes(showId: String, query: BrinkShowEpisodeQuery,
        membership: BrinkShowEpisodeQueryContext): BrinkShowEpisodeQueries.BrowseIndex = readCatalog { app, check ->
        val generation = BrinkStorage.playbackRevision().library
        val keys = if (BrinkCatalogStore.containsShow(app, showId)) BrinkCatalogStore.browseKeys(app, showId, check) else emptySequence()
        BrinkShowEpisodeQueries.browseIndex(query, keys, membership, generation, check)
    }

    internal suspend fun showEpisodePreviews(showId: String, index: BrinkShowEpisodeQueries.BrowseIndex,
        start: Int, end: Int): List<Episode> = readCatalog { app, check ->
        check(BrinkStorage.playbackRevision().library == index.generation)
        BrinkCatalogStore.previews(app, showId, List(end - start) { index.idAt(start + it) }).also { check() }
    }
    internal suspend fun bookmarkIndex(bookmarks: List<Bookmark>, query: BrinkBookmarkQuery): IntArray =
        readCatalog { app, check ->
            BrinkBookmarkQueries.index(bookmarks, query, readPreview = { BrinkCatalogStore.preview(app, it) },
                checkActive = check, folderFor = { bookmarkFolderStore.folderFor(it.episodeId, it.positionMs) })
        }

    internal suspend fun bookmarkPreviews(ids: List<String>): Map<String, Episode?> = readCatalog { app, check ->
        val previews = BrinkCatalogStore.previews(app, ids)
        check()
        ids.zip(previews).toMap()
    }

    fun updateShowPreferences(id: String, transform: (BrinkShowPreferences) -> BrinkShowPreferences) {
        if (id == "local-files" || mutableState.value.restoring || mutableState.value.loadFailed) return
        val value = transform(showPreferences(id)).validated()
        ++showPreferencesEditGeneration
        mutableState.update { it.copy(showPreferences = if (value == BrinkShowPreferences()) it.showPreferences - id else it.showPreferences + (id to value)) }
        enqueueMutation { showPreferencesStore.save(id, value) }
        syncPlayer()
    }
    fun updateDownloadAutomation(transform: (BrinkDownloadAutomationSettings) -> BrinkDownloadAutomationSettings) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val value = transform(mutableState.value.downloadAutomation).validated()
        mutableState.update { it.copy(downloadAutomation = value) }
        enqueueMutation { BrinkDownloadAutomation.saveSettings(getApplication(), value) }
    }
    fun toggleShowPriority(id: String) = updateShowPreferences(id) { it.copy(priority = !it.priority) }
    fun follow(id: String) {
        if (id == "local-files" || mutableState.value.restoring || mutableState.value.loadFailed) return
        val newlyFollowed = id !in mutableState.value.followed
        updateFollowed(id, newlyFollowed)
        if (newlyFollowed) downloadOnFollow(id)
    }
    /** iPhone "Unfollow and Remove …": leave Up Next first, since a queued download can't be removed. */
    fun unfollowAndClean(id: String, queued: Set<String>, downloads: List<String>) {
        if (id !in mutableState.value.followed || mutableState.value.restoring || mutableState.value.loadFailed) return
        removeFromUpNext(queued, "Before unfollowing a show")
        follow(id)
        if (downloads.isEmpty()) return
        viewModelScope.launch {
            withTimeoutOrNull(3_000) {
                while (withContext(Dispatchers.IO) { BrinkPersistenceExecutor.submit { playbackStore.snapshot().queue }.get() }
                        .any { it in queued }) delay(100)
            }
            bulkEpisodes(downloads, BrinkBulkAction.RemoveDownloads)
        }
    }
    private fun downloadOnFollow(id: String) = enqueueMutation {
        if (BrinkDownloadAutomation.settings(getApplication()).autoDownloadOnFollow && id in preferences.getStringSet("followed", emptySet()).orEmpty())
            BrinkDownloadAutomation.queueOnFollow(getApplication(), id)
    }
    /** [updateFollowed] for an imported batch: one write of the follow list, follow dates kept in file order. */
    private fun followMany(ids: List<String>): CompletableFuture<Unit?> {
        val ticket = ++followedEditGeneration
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(followed = it.followed + ids) }
        val write = enqueueMutation {
            val current = BrinkStorage.stringSet(getApplication(), "brink-native", "followed")
            check(preferences.commitChanges { putStringSet("followed", current + ids) })
            val settings = librarySettingsStore.snapshot()
            val now = System.currentTimeMillis()
            val room = (BrinkLibrarySettings.MAX_SHOWS - settings.followedAt.size).coerceAtLeast(0)
            val dated = ids.filter { it !in settings.followedAt }.take(room).withIndex().associate { (at, id) -> id to now + at }
            if (dated.isNotEmpty()) librarySettingsStore.save(settings.copy(followedAt = settings.followedAt + dated))
        }
        viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* enqueueMutation reports the write failure. */ }
            finally {
                if (isActive && ticket == followedEditGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    mutableState.update { it.copy(followed = BrinkStorage.stringSet(getApplication(), "brink-native", "followed")) }
                    readLibrarySettings()
                }
            }
        }
        return write
    }
    private fun updateFollowed(id: String, followed: Boolean): CompletableFuture<Unit?> {
        fun apply(current: Set<String>) = if (followed) current + id else current - id
        val ticket = ++followedEditGeneration
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(followed = apply(it.followed)) }
        val write = enqueueMutation {
            val current = BrinkStorage.stringSet(getApplication(), "brink-native", "followed")
            check(preferences.commitChanges { putStringSet("followed", apply(current)) })
            val settings = librarySettingsStore.snapshot()
            val updated = if (followed) {
                if (id in settings.followedAt || settings.followedAt.size >= BrinkLibrarySettings.MAX_SHOWS) settings
                else settings.copy(followedAt = settings.followedAt + (id to System.currentTimeMillis()))
            } else settings.copy(followedAt = settings.followedAt - id, customOrder = settings.customOrder - id)
            if (updated != settings) librarySettingsStore.save(updated)
            // Its automatic downloads in progress kept running (and notified) after the show was unfollowed.
            if (!followed) {
                val saved = playbackStore.snapshot()
                if (downloadStore.cancelAutomatic(id, keep = saved.queue.toSet() + listOfNotNull(saved.currentId)) > 0)
                    BrinkDownloadAutomation.requestRun(getApplication())
            }
        }
        viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* enqueueMutation reports the write failure. */ }
            finally {
                if (isActive && ticket == followedEditGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    val committed = BrinkStorage.stringSet(getApplication(), "brink-native", "followed")
                    mutableState.update { it.copy(followed = committed) }
                    readLibrarySettings()
                }
            }
        }
        return write
    }
    private suspend fun readBookmarks() {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        if (bookmarksStore.revision() == lastBookmarksRevision) return
        val epoch = BrinkStorage.restoreEpoch()
        val result = withContext(Dispatchers.IO) {
            BrinkStorage.transaction(getApplication()) {
                val revision = bookmarksStore.revision()
                if (revision == lastBookmarksRevision) null else revision to bookmarksStore.snapshot()
            }
        } ?: return
        if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return
        lastBookmarksRevision = result.first
        mutableState.update { it.copy(bookmarks = result.second) }
    }
    internal fun bookmark(episodeId: String, onSaved: (Bookmark?) -> Unit) {
        val state = mutableState.value
        val player = controller
        if (!state.loaded || state.restoring || state.loadFailed || player == null || player.currentMediaItem?.mediaId != episodeId) {
            onSaved(null)
            return
        }
        val capture = Bookmark(episodeId, player.currentPosition.coerceAtLeast(0))
        saveBookmark(capture, null, quick = true, onSaved = onSaved)
    }

    internal fun bookmarkPosition(episodeId: String): Long? = controller
        ?.takeIf { it.currentMediaItem?.mediaId == episodeId }?.currentPosition?.coerceAtLeast(0)

    internal fun saveBookmark(capture: Bookmark, folderId: String?, quick: Boolean = false, onSaved: (Bookmark?) -> Unit) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed) {
            onSaved(null)
            return
        }
        val epoch = BrinkStorage.restoreEpoch()
        var added = false
        val write = enqueueMutation {
            BrinkStorage.transaction(getApplication()) {
                added = bookmarksStore.add(capture)
                if (added && folderId != null) bookmarkFolderStore.move(capture, folderId)
            }
        }
        viewModelScope.launch {
            val saved = try {
                if (write.awaitDurably() == null || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) null
                else {
                    readBookmarks()
                    if (epoch != BrinkStorage.restoreEpoch()) null
                    // The store stamps a creation time, so hand back the saved row for later edits to target.
                    else if (added) mutableState.value.bookmarks.firstOrNull { it.episodeId == capture.episodeId && it.positionMs == capture.positionMs } ?: capture
                    else if (quick) mutableState.value.bookmarks.firstOrNull { it.matchesCapture(capture) }
                    else null // A duplicate must never silently swallow a draft.
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            onSaved(saved)
            // Saved first, titled after: a missing transcript never delays or fails the bookmark.
            if (quick && saved != null && added) suggestBookmarkTitle(saved)
        }
    }
    fun editBookmark(bookmark: Bookmark, note: String, excerpt: String = bookmark.excerpt, title: String = bookmark.title) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        bookmarkChange { bookmarksStore.edit(bookmark, note, excerpt, title.take(Bookmark.TITLE_MAX)) }
    }
    /** Bookmarks multi-select: one write for the whole batch, folder memberships cleared with each row. */
    fun removeBookmarks(bookmarks: Collection<Bookmark>) {
        if (bookmarks.isEmpty() || mutableState.value.restoring || mutableState.value.loadFailed) return
        val rows = bookmarks.toList()
        bookmarkChange { bookmarksStore.removeAll(rows) }
    }
    /** iPhone "Export…": Markdown or JSON through the share sheet. Previews are read a page at a time, never whole bodies. */
    internal fun exportBookmarks(bookmarks: List<Bookmark>, format: BrinkBookmarkExport.Format) = sharingJob(R.string.brink_p15_bm_export_failed) {
        if (bookmarks.isEmpty()) { message(R.string.brink_p15_bm_export_empty); return@sharingJob }
        val app = getApplication<Application>()
        val folderNames = mutableState.value.bookmarkFolders.associate { it.id to it.name }
        val file = withContext(Dispatchers.Default) {
            val previews = HashMap<String, Episode?>()
            bookmarks.map { it.episodeId }.distinct().chunked(BrinkEpisodePaging.PAGE_SIZE).forEach { ids ->
                previews.putAll(ids.zip(BrinkCatalogStore.previews(app, ids)))
            }
            val records = bookmarks.map { bookmark ->
                BrinkBookmarkExport.record(bookmark, previews[bookmark.episodeId],
                    bookmarkFolderStore.folderFor(bookmark.episodeId, bookmark.positionMs)?.let(folderNames::get))
            }
            val text = BrinkBookmarkExport.encode(records, format)
            File(BrinkShareCards.shareDirectory(app), BrinkBookmarkExport.fileName(format)).also { it.writeText(text) }
        }
        app.startActivity(BrinkShareCards.shareFile(app, file, format.mime, null))
    }
    /** Smart Bookmark title from a transcript already on this device; never downloads one. A rename made meanwhile wins. */
    internal fun suggestBookmarkTitle(bookmark: Bookmark) {
        if (bookmark.title.isNotEmpty() || mutableState.value.restoring || mutableState.value.loadFailed) return
        viewModelScope.launch {
            val title = withContext(Dispatchers.Default) {
                runCatching { BrinkSmartBookmarkTitler.fromCache(getApplication(), bookmark) }.getOrNull()
            } ?: return@launch
            bookmarkChange { bookmarksStore.suggestTitle(bookmark.episodeId, bookmark.positionMs, title) }
        }
    }
    /** Transcript passage → bookmark at the passage's start, with the passage saved as its excerpt. */
    fun bookmarkPassage(episodeId: String, startMs: Long, text: String) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed) return
        val excerpt = BrinkShareLinks.excerpt(text)
        if (excerpt.isEmpty()) return
        val epoch = BrinkStorage.restoreEpoch()
        var added = false
        val write = enqueueMutation { added = bookmarksStore.add(Bookmark(episodeId, startMs.coerceAtLeast(0), excerpt = excerpt)) }
        viewModelScope.launch {
            try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch()) { readBookmarks(); message(if (added) R.string.brink_msg_passage_bookmarked_70066d else R.string.brink_msg_this_moment_is_already_bookmarked_b4de39) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_the_passage_could_not_be_bookmarked_549571) }
        }
    }
    fun removeBookmark(bookmark: Bookmark) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        bookmarkChange { bookmarksStore.remove(bookmark) }
    }
    private fun bookmarkChange(action: () -> Unit) {
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueMutation(action)
        viewModelScope.launch {
            try { write.awaitDurably(); if (epoch == BrinkStorage.restoreEpoch()) readBookmarks() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    internal suspend fun bookmarkFolder(bookmark: Bookmark): String? = readCatalog { _, _ ->
        bookmarkFolderStore.folderFor(bookmark.episodeId, bookmark.positionMs)
    }

    internal fun createBookmarkFolder(name: String, onSaved: (BrinkBookmarkFolder?) -> Unit) =
        editBookmarkFolders({ bookmarkFolderStore.create(name) }, onSaved)

    internal fun renameBookmarkFolder(id: String, name: String, onSaved: (Boolean) -> Unit) =
        editBookmarkFolders({ bookmarkFolderStore.rename(id, name) }) { onSaved(it != null) }

    internal fun deleteBookmarkFolder(id: String) = editBookmarkFolders({ bookmarkFolderStore.delete(id) }) {
        if (it == null) message(R.string.brink_msg_the_bookmark_folder_couldn_t_be_deleted_1a2463)
    }

    internal fun moveBookmarkToFolder(bookmark: Bookmark, folderId: String?, onSaved: (Boolean) -> Unit) =
        editBookmarkFolders({
            brinkCheck(bookmarksStore.containsMoment(bookmark), R.string.brink_ui2_bookmark_unavailable)
            bookmarkFolderStore.move(bookmark, folderId)
        }) { onSaved(it != null) }

    private fun <T : Any> editBookmarkFolders(action: () -> T, onSaved: (T?) -> Unit) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed) { onSaved(null); return }
        val epoch = BrinkStorage.restoreEpoch()
        val write = BrinkPersistenceExecutor.mutate(getApplication(), epoch) { action() to bookmarkFolderStore.folders() }
        viewModelScope.launch {
            val result = try {
                val saved = write.awaitDurably()
                if (saved == null || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) null else {
                    mutableState.update { it.copy(bookmarkFolders = saved.second, bookmarkFoldersVersion = it.bookmarkFoldersVersion + 1) }
                    saved.first
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            onSaved(result)
        }
    }

    fun haptics(enabled: Boolean) {
        mutableState.update { it.copy(haptics = enabled) }
        enqueueMutation { check(preferences.commitChanges { putBoolean("haptics", enabled) }) }
    }
    fun dynamicColor(enabled: Boolean) {
        mutableState.update { it.copy(dynamicColor = enabled) }
        enqueueMutation { check(preferences.commitChanges { putBoolean("dynamicColor", enabled) }) }
    }
    fun skipSilence(enabled: Boolean) = updatePlaybackSettings { it.copy(trimMode = if (enabled) it.trimMode.takeUnless { mode -> mode == BrinkTrimMode.Off } ?: BrinkTrimMode.Mild else BrinkTrimMode.Off) }
    fun volumeBoost(enabled: Boolean) = updatePlaybackSettings { it.copy(volumeBoost = enabled) }
    fun meteredDownloads(enabled: Boolean) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        mutableState.update { it.copy(meteredDownloads = enabled) }; enqueueMutation { downloadStore.setMetered(enabled) }
    }
    fun markCompleted(id: String) {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        val completed = id !in mutableState.value.completed
        // The playing episode finishes and playback moves on, as the player's own Mark as played does.
        if (completed && controller?.currentMediaItem?.mediaId == id) { markCurrentPlayed(); return }
        mutableState.update { it.copy(completed = if (completed) it.completed + id else it.completed - id,
            resumes = if (completed || controller?.currentMediaItem?.mediaId == id) it.resumes else it.resumes - id) }
        enqueueProgress { progressStore.markCompleted(id, completed) }
        if (completed) removeFromUpNext(setOf(id))
    }
    /**
     * A played episode leaves Up Next, as in other podcast apps: marking one played used to leave it waiting in the
     * queue. Queue history keeps the order from before, so the removal can be undone. The current episode is not
     * touched here.
     */
    /** iPhone "Keep Played Episodes"; turning it off empties Earlier in the same ordered write. */
    fun setKeepPlayedInUpNext(on: Boolean) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        updatePlaybackSettings { it.copy(keepPlayedInUpNext = on) }
        if (!on) enqueueMutation { BrinkKeptPlayed.clear(getApplication()) }
    }
    /** Take rows out of Up Next's Earlier group; Undo puts them back where they were. */
    fun removeKeptPlayed(ids: Collection<String>) {
        if (ids.isEmpty() || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        val removing = ids.toList()
        var before: List<String> = emptyList()
        enqueueMutation { before = BrinkKeptPlayed.ids(getApplication()); BrinkKeptPlayed.remove(getApplication(), removing) }
        mutableUndo.value = BrinkUndo(if (removing.size == 1) R.string.brink_p15_un_removed_earlier else R.string.brink_p15_un_cleared_earlier, epoch) {
            enqueueMutation { if (epoch == BrinkStorage.restoreEpoch()) BrinkKeptPlayed.putBack(getApplication(), before) }
        }
    }
    /**
     * iPhone "Apply to All Podcasts" ([reset] false) clears every show's own speed, trim, boost and skip intervals so
     * all follow the defaults; "Reset Playback Settings" also returns the defaults to how Brink ships. One ordered
     * write rewrites only the shows that differ.
     */
    fun applyPlaybackDefaultsToAllShows(reset: Boolean) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        val epoch = BrinkStorage.restoreEpoch()
        ++showPreferencesEditGeneration
        val write = enqueueMutation {
            BrinkStorage.transaction(getApplication()) {
                for ((id, value) in showPreferencesStore.snapshot()) {
                    if (!BrinkPlaybackOverrides.differs(value)) continue
                    showPreferencesStore.save(id, BrinkPlaybackOverrides.cleared(value))
                }
                if (reset) playbackSettingsStore.save(BrinkPlaybackOverrides.factory(playbackSettingsStore.snapshot()).validated())
            }
        }
        viewModelScope.launch {
            try {
                write.awaitDurably()
                if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                val shows = withContext(Dispatchers.IO) { showPreferencesStore.snapshot() }
                mutableState.update { it.copy(showPreferences = shows) }
                readRuntimeSettings(); syncPlayer(); syncYouTubeSpeed()
                message(if (reset) R.string.brink_p15_un_reset_done else R.string.brink_p15_un_applied_done)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered writer reports failure. */ }
        }
    }
    private fun removeFromUpNext(ids: Set<String>, history: String = MARK_PLAYED_HISTORY) {
        val player = controller ?: return
        if (ids.isEmpty() || mutableState.value.restoring || mutableState.value.loadFailed) return
        val pending = if (player.currentMediaItem == null) mutableState.value.queue else
            (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (pending.none { it in ids }) return
        rememberQueueEdit(history, pending)
        // Marked played from Up Next or elsewhere: with Keep Played Episodes on, they wait in Earlier.
        if (history == MARK_PLAYED_HISTORY) pending.filter { it in ids }.let { played -> enqueueMutation { BrinkKeptPlayed.record(getApplication(), played) } }
        if (player.currentMediaItem == null) {
            mutableState.update { it.copy(queue = pending.filterNot(ids::contains)) }
            saveDetachedQueue(BrinkDetachedQueueEdit.Remove(ids))
        } else {
            (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                .filter { player.getMediaItemAt(it).mediaId in ids }.sortedDescending()
                .forEach(player::removeMediaItem)
            syncPlayer()
        }
    }
    internal fun removeFromContinueListening(id: String) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.current?.id == id) return
        val position = state.resumes[id]?.positionMs ?: 0L
        val epoch = BrinkStorage.restoreEpoch()
        enqueueProgress {
            if (playbackStore.snapshot().currentId != id) progressStore.forgetPosition(id)
        }
        // This erased the saved place with no way back; Undo puts it back unless the episode was played since.
        if (position > 0) mutableUndo.value = BrinkUndo(R.string.brink_ui2_removed_from_continue, epoch) {
            enqueueProgress { progressStore.restorePosition(id, position) }
        }
    }
    fun markAllListened(showId: String) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                var count = 0
                // iPhone 12-12: the playing episode is marked too and keeps playing from its place; archive rules pick it
                // up once the listener leaves it, since they never touch the current episode.
                val playingId = controller?.currentMediaItem?.mediaId
                enqueueProgress {
                    if (playingId != null) progressStore.keepPlaceWhilePlayed(playingId)
                    count = progressStore.markAllCompleted(BrinkCatalogStore.episodeIds(getApplication(), showId))
                }.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    readProgress()
                    // The show's waiting episodes leave Up Next with the rest of the show.
                    val queued = mutableState.value.queue
                    val fromShow = withContext(Dispatchers.IO) {
                        queued.filterTo(HashSet()) { id ->
                            ensureActive()
                            BrinkCatalogStore.episodeShowIds(getApplication(), setOf(id)) { ensureActive() }.firstOrNull() == showId
                        }
                    }
                    removeFromUpNext(fromShow)
                    message(brinkEpisodeCount(count, R.plurals.brink_msg_episodes_marked_as_played_af217e, none = R.string.brink_msg_every_episode_is_already_played_ff8704))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered progress writer reports failure. */ }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    /** Undoes Mark all as listened for one show (iPhone's toggle); the playing episode keeps its place. */
    fun unmarkAllListened(showId: String) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                var count = 0
                enqueueProgress { count = progressStore.unmarkAllCompleted(BrinkCatalogStore.episodeIds(getApplication(), showId)) }.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    readProgress()
                    message(brinkEpisodeCount(count, R.plurals.brink_msg_episodes_marked_unplayed_36f2b0))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered progress writer reports failure. */ }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }
    fun removeFromHistory(id: String) {
        val state = mutableState.value
        if (state.restoring || state.loadFailed || state.history.none { it.episodeId == id }) return
        mutableState.update { it.copy(history = it.history.filterNot { entry -> entry.episodeId == id }) }
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueProgress { progressStore.removeFromHistory(id) }
        viewModelScope.launch {
            try {
                if (write.awaitDurably() != null && epoch == BrinkStorage.restoreEpoch())
                    message(R.string.brink_removed_from_listening_history)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered progress writer reports and reloads after failure. */ }
        }
    }
    /** Removes the selected History rows in one ordered write (iPhone Remove from History). */
    fun removeFromHistory(ids: Collection<String>) {
        val state = mutableState.value
        val wanted = ids.toHashSet()
        if (state.restoring || state.loadFailed || wanted.isEmpty() || state.history.none { it.episodeId in wanted }) return
        mutableState.update { it.copy(history = it.history.filterNot { entry -> entry.episodeId in wanted }) }
        val epoch = BrinkStorage.restoreEpoch()
        val write = enqueueProgress { progressStore.removeFromHistory(wanted) }
        viewModelScope.launch {
            try {
                if (write.awaitDurably() != null && epoch == BrinkStorage.restoreEpoch())
                    message(R.string.brink_removed_from_listening_history)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Ordered progress writer reports and reloads after failure. */ }
        }
    }
    fun clearHistory() {
        if (mutableState.value.restoring || mutableState.value.loadFailed) return
        mutableState.update { it.copy(history = emptyList()) }
        enqueueProgress { progressStore.clearHistory() }
        message(R.string.brink_msg_listening_history_cleared_a0ab0d)
    }
    fun dismissError() { mutableState.update { it.copy(error = null) } }
    /** The player's own words for a playback failure, never the provider's raw error. */
    private fun playbackErrorText(code: Int): String = getApplication<Application>().getString(BrinkPlaybackActionPolicy.errorMessage(code))
    private companion object { const val MAX_PLAYLIST_EPISODES = 1000; const val MARK_PLAYED_HISTORY = "Before marking episodes played" }
    fun message(text: String) { mutableState.update { it.copy(error = text) } }
    fun message(@androidx.annotation.StringRes text: Int, vararg args: Any) = message(BrinkNotice.text(text, *args))
    fun message(notice: BrinkNotice) { mutableState.update { it.copy(notice = notice) } }
    /** Shows [text] (exception or service text, kept as written) when present, else the [fallback] resource. */
    fun messageOr(text: String?, @androidx.annotation.StringRes fallback: Int, vararg args: Any) {
        if (text != null) message(text) else message(fallback, *args)
    }
    /** Shows [failure]'s listener-facing notice, else [fallback]. [Throwable.message] is English and kept for logs only. */
    fun messageFor(failure: Throwable, @androidx.annotation.StringRes fallback: Int, vararg args: Any) {
        message(failure.brinkNotice() ?: BrinkNotice.text(fallback, *args))
    }
    fun dismissNotice() { mutableState.update { it.copy(notice = null) } }
    fun download(episode: Episode) { work {
        brinkRequire(BrinkPublisherVideo.canDownload(episode), R.string.brink_ui2_stream_only)
        val epoch = BrinkStorage.restoreEpoch()
        BrinkPersistenceExecutor.mutate(getApplication(), epoch) {
            archiveStore.unarchive(listOf(episode.id)); downloadStore.request(episode)
        }.awaitDurably()
        readArchiveState(); pollDownloads(); message(R.string.brink_msg_download_added_cb2f53)
    } }
    fun removeDownload(id: String) { work {
        val epoch = BrinkStorage.restoreEpoch()
        val finished = mutableState.value.downloads[id]?.status == DownloadManager.STATUS_SUCCESSFUL
        val removed = BrinkPersistenceExecutor.mutate(getApplication(), epoch) { downloadStore.remove(id) }.awaitDurably()
        if (removed == false) message(R.string.brink_msg_this_download_is_in_use_or_in_up_next_re_285cff)
        else if (removed == true) message(if (finished) R.string.brink_msg_download_removed_9f4bbd else R.string.brink_msg_download_cancelled_ba5475)
        pollDownloads()
    } }

    private fun work(action: suspend () -> Unit): Job {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try { action() } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { messageFor(error, R.string.brink_msg_something_went_wrong_please_try_again_9a3ea0) }
        }
        libraryJobs += job
        job.invokeOnCompletion { libraryJobs.remove(job) }
        job.start()
        return job
    }
    private suspend fun mergeShows(incoming: List<Show>, onCommitted: () -> Unit = {}) {
        catalogMutex.withLock {
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.IO + NonCancellable) {
                brinkCheck(!mutableState.value.loadFailed, R.string.brink_ui2_recover_before_catalog)
                for (show in incoming) BrinkCatalogStore.upsertShow(getApplication(), show)
                onCommitted()
                publishCatalogHeaders()
            }
        }
    }

    /** Runs on IO. Unchanged shows keep their instances (rows skip recomposition) and the revision is
     * marked read, so the revision collector does not decode every header a second time. */
    private fun publishCatalogHeaders() {
        val (fresh, version) = readCatalogHeaders()
        val shows = BrinkShowLoadingPolicy.reuseUnchanged(mutableState.value.shows, fresh)
        mutableState.update {
            it.copy(shows = BrinkShowLoadingPolicy.reuseUnchanged(it.shows,
                BrinkShowLoadingPolicy.preserveNewSelections(shows, it.shows.filter { show -> show.id in pendingShowHeaders })),
                catalogVersion = version)
        }
        if (version == BrinkStorage.playbackRevision().library) lastCatalogRevision = version
    }

    // A single feed can repair several synced queue entries. Serialize requests and
    // throttle even failed lookups without marking a show fresh for manual refresh.
    private val queueRepair = Mutex()
    private val queueChecks = linkedMapOf<String, Long>()

    internal suspend fun recoverQueueDescription(row: Episode, epoch: Long, online: Boolean): String {
        val app = getApplication<Application>()
        suspend fun savedText() = withContext(Dispatchers.IO) {
            BrinkCatalogStore.episode(app, row.id)?.takeIf { it.showId == row.showId }
                ?.let { BrinkCatalogCodec.uiEpisode(it).description }.orEmpty()
        }
        try {
            val local = savedText()
            if (local.isNotBlank() || !online) return local
            delay(350)
            return queueRepair.withLock {
                val state = mutableState.value
                if (epoch != BrinkStorage.restoreEpoch() || state.restoring || state.loadFailed || !state.loaded ||
                    BrinkConnectivity.online.value == false) return@withLock ""
                val id = row.showId
                val feed = state.shows.firstOrNull { it.id == id }?.feedUrl.orEmpty()
                val now = android.os.SystemClock.elapsedRealtime()
                val key = "$epoch:$id"
                if (id !in state.loadingShows && BrinkShowLoadingPolicy.shouldFetch(feed, queueChecks[key], now)) {
                    try {
                        if (repository.refreshCatalogShow(id) != null) readBackgroundCatalogUpdates()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep the saved queue usable when a publisher is unavailable. */ }
                    queueChecks[key] = android.os.SystemClock.elapsedRealtime()
                    if (queueChecks.size > 128) queueChecks.remove(queueChecks.keys.first())
                }
                savedText()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return "" }
    }

    private val refreshedShows = mutableMapOf<String, Long>()
    private val homeChecks = BrinkHomeReleaseChecks()

    /** Called by the resumed Home screen. This reads new releases only, without a full library refresh. */
    internal suspend fun checkHomeReleases() {
        val snapshot = mutableState.value
        val ids = homeChecks.take(snapshot, refreshedShows, android.os.SystemClock.elapsedRealtime(),
            metered = BrinkConnectivity.metered.value != false)
        if (ids.isEmpty()) return
        val epoch = BrinkStorage.restoreEpoch()
        val parallel = if (BrinkDeviceProfile.from(getApplication<Application>()).constrained) 1 else 2
        forEachBounded(ids, parallel) { id ->
            fun current(): Boolean = epoch == BrinkStorage.restoreEpoch() && BrinkConnectivity.online.value != false &&
                BrinkHomeReleaseChecks.eligible(mutableState.value, id)
            if (!current()) return@forEachBounded
            try {
                repository.refreshDownloadFeed(id, ::current)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the saved feed and continue with the next publisher. */ }
            if (current()) homeChecks.recordAttempt(id, android.os.SystemClock.elapsedRealtime())
        }
        readBackgroundCatalogUpdates()
    }

    /** Keepers refreshed this launch because a duplicate follow's merge found an episode missing on them. */
    private val duplicateKeeperRefreshes = HashSet<String>()
    private var visibleShowId: String? = null
    private var visibleShowJob: Job? = null
    private var visibleLoadingId: String? = null
    private var visibleLoadToken: Any? = null
    fun closeShowExcept(id: String? = null) {
        if (visibleShowId != id) {
            visibleShowJob?.cancel()
            visibleShowJob = null
            visibleLoadingId?.let { old -> mutableState.update { it.copy(loadingShows = it.loadingShows - old) } }
            visibleLoadingId = null
            visibleLoadToken = null
            visibleShowId = null
        }
    }
    /** Resolve one directory row on selection; prefix search results stay session-only. */
    fun openShow(id: String, directoryShow: Show? = null): String? {
        val state = mutableState.value
        if (state.restoring || state.loadFailed) return null
        val show = BrinkShowLoadingPolicy.resolveSelection(id, state.shows, state.searchShows, state.discoveryShows, directoryShow, state.followed)
            ?: return null
        val saved = state.shows.find { it.id == show.id }
        val resolvedId = show.id
        val registration = if (saved == null) {
            // Save a selected directory header even if the user leaves before the RSS request.
            pendingShowHeaders += resolvedId
            mutableState.update { it.copy(shows = it.shows + show) }
            work {
                try { mergeShows(listOf(show)) }
                finally { pendingShowHeaders -= resolvedId }
            }
        } else null
        if (visibleShowId == resolvedId) return resolvedId
        closeShowExcept()
        visibleShowId = resolvedId
        // A successful empty feed is still fresh; revisiting it must not refetch in a loop.
        val shouldFetch = BrinkShowLoadingPolicy.shouldFetch(show.feedUrl, refreshedShows[resolvedId], android.os.SystemClock.elapsedRealtime())
        if (!shouldFetch || resolvedId in mutableState.value.loadingShows) return resolvedId
        mutableState.update { it.copy(loadingShows = it.loadingShows + resolvedId, showLoadErrors = it.showLoadErrors - resolvedId) }
        val token = Any()
        visibleLoadToken = token
        visibleLoadingId = resolvedId
        visibleShowJob = work {
            try {
                delay(250)
                registration?.join()
                if (repository.refreshCatalogShow(resolvedId) != null) readBackgroundCatalogUpdates()
                refreshedShows[resolvedId] = android.os.SystemClock.elapsedRealtime()
                if (visibleLoadToken === token) mutableState.update { it.copy(showLoadErrors = it.showLoadErrors - resolvedId) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (visibleLoadToken === token) BrinkShowLoadingPolicy.failureMessage(failure)?.let { error ->
                    mutableState.update { it.copy(showLoadErrors = it.showLoadErrors + (resolvedId to error)) }
                }
            } finally {
                if (visibleLoadToken === token) {
                    mutableState.update { it.copy(loadingShows = it.loadingShows - resolvedId) }
                    visibleLoadingId = null
                    visibleLoadToken = null
                }
            }
        }
        return resolvedId
    }
    private suspend fun enqueueAutoQueueReleases(showId: String) {
        try {
            BrinkPersistenceExecutor.submit {
                val app = getApplication<Application>()
                if (BrinkStorage.restoring) return@submit
                val epoch = BrinkStorage.restoreEpoch()
                BrinkStorage.transaction(app) {
                    if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@transaction
                    val followed = BrinkStorage.stringSet(app, "brink-native", "followed")
                    if (showId !in followed) return@transaction
                    val state = BrinkAutoQueueStore.state(app)
                    val mode = state.modes[showId] ?: BrinkAutoQueueMode.Off
                    if (mode == BrinkAutoQueueMode.Off) return@transaction
                    val episodes = BrinkCatalogStore.showPreviewPage(app, showId, 0, 128).episodes
                    val eligibility = BrinkAutoQueueEligibility(
                        followed = followed,
                        completed = emptySet(),
                        archived = emptySet(),
                        available = episodes.mapTo(HashSet()) { it.id },
                    )
                    BrinkAutoQueueStore.baselineAndEnqueue(
                        app, showId, episodes, eligibility,
                        epoch, state.generation, state.rulesRevision,
                    )
                }
            }.awaitDurably()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Background automation retries later without failing feed refresh.
        }
    }

    fun refreshShow(id: String) {
        val show = mutableState.value.shows.find { it.id == id } ?: return
        if (mutableState.value.restoring || mutableState.value.loadFailed || id in mutableState.value.loadingShows) return
        mutableState.update { it.copy(loadingShows = it.loadingShows + id, showLoadErrors = it.showLoadErrors - id) }
        work {
            try {
                if (repository.refreshCatalogShow(show.id) != null) {
                    readBackgroundCatalogUpdates()
                    enqueueAutoQueueReleases(show.id)
                }
                refreshedShows[id] = android.os.SystemClock.elapsedRealtime()
                mutableState.update { it.copy(showLoadErrors = it.showLoadErrors - id) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                BrinkShowLoadingPolicy.failureMessage(failure)?.let { error ->
                    mutableState.update { it.copy(showLoadErrors = it.showLoadErrors + (id to error)) }
                }
            } finally { mutableState.update { it.copy(loadingShows = it.loadingShows - id) } }
        }
    }
    /** [announce] false keeps the current message, such as a restore's confirmation, on screen. */
    fun refreshLibrary(reportInbox: Boolean = false, announce: Boolean = true) {
        if (mutableState.value.refreshing || mutableState.value.restoring || mutableState.value.loadFailed) return
        mutableState.update { it.copy(refreshing = true) }
        work {
            try {
                val before = if (reportInbox) inboxReleaseIds(mutableState.value) else emptySet()
                val shows = mutableState.value.shows.filter { it.id in mutableState.value.followed }
                var successes = 0
                var alreadyLoading = 0
                var withoutFeed = 0
                val progress = BrinkRefreshNotifications.begin(getApplication(), shows.size, mutableState.value.librarySettings.notifyRefresh)
                val refillingBackup = preferences.getBoolean(REFILL_FEEDS_KEY, false)
                val parallelism = brinkFeedParallelism(getApplication(), restoringBackup = refillingBackup)
                try { forEachBounded(shows, parallelism) { saved ->
                    currentCoroutineContext().ensureActive()
                    val show = mutableState.value.shows.find { it.id == saved.id } ?: saved
                    if (show.id in mutableState.value.loadingShows) { alreadyLoading++; progress?.advance(); return@forEachBounded }
                    if (show.feedUrl.isBlank()) { withoutFeed++; progress?.advance(); return@forEachBounded }
                    mutableState.update { it.copy(loadingShows = it.loadingShows + show.id, showLoadErrors = it.showLoadErrors - show.id) }
                    try {
                        // The visible-state collector reloads headers about once a second; reloading after each show
                        // here repeated that for every one of hundreds of shows.
                        if (repository.refreshCatalogShow(show.id) != null) enqueueAutoQueueReleases(show.id)
                        currentCoroutineContext().ensureActive()
                        refreshedShows[show.id] = android.os.SystemClock.elapsedRealtime()
                        mutableState.update { it.copy(showLoadErrors = it.showLoadErrors - show.id) }
                        successes++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        currentCoroutineContext().ensureActive()
                        BrinkShowLoadingPolicy.failureMessage(failure)?.let { error ->
                            mutableState.update { it.copy(showLoadErrors = it.showLoadErrors + (show.id to error)) }
                        }
                    } finally { mutableState.update { it.copy(loadingShows = it.loadingShows - show.id) }; progress?.advance() }
                } } finally { progress?.close() }
                readBackgroundCatalogUpdates()
                // A pass that reached publishers (any success) has refilled what can be refilled. Requiring every feed
                // to succeed kept the flag forever in any library with one dead feed (28 of 531 in the torture library),
                // so every launch re-downloaded and re-parsed every followed show (~4 minutes at 531 shows).
                if (successes > 0) {
                    val reached = System.currentTimeMillis()
                    mutableState.update { it.copy(releasesRefreshedAt = reached) }
                    enqueueMutation { preferences.commitChanges { putLong(RELEASES_REFRESHED_KEY, reached) } }
                }
                if ((successes > 0 || successes + withoutFeed == shows.size) && preferences.getBoolean(REFILL_FEEDS_KEY, false))
                    enqueueMutation { preferences.commitChanges { remove(REFILL_FEEDS_KEY) } }
                if (!announce) Unit
                // With no network every feed fails, and "Updated 0 of 11 shows · Retry unavailable shows" hid why.
                else if (successes == 0 && shows.isNotEmpty() && BrinkConnectivity.online.value == false) message(R.string.brink_empty_offline)
                else if (reportInbox && successes > 0) {
                    val added = inboxReleaseIds(mutableState.value).count { it !in before }
                    message(if (added == 0) BrinkNotice.text(R.string.brink_msg_no_new_episodes_8116fb) else BrinkNotice.plural(R.plurals.brink_msg_new_episodes_aec25b, added))
                } else message(BrinkShowLoadingPolicy.refreshSummary(shows.size, successes, alreadyLoading, withoutFeed))
            } finally {
                val now = System.currentTimeMillis()
                mutableState.update { it.copy(refreshing = false, lastRefreshAt = now) }
                enqueueMutation { preferences.commitChanges { putLong("lastRefreshAt", now) } }
            }
        }
    }
    private suspend fun inboxReleaseIds(state: BrinkState): Set<String> {
        val zone = java.time.ZoneId.systemDefault()
        val settings = state.librarySettings.inbox
        val today = java.time.LocalDate.now(zone)
        val cutoff = today.minusDays(settings.windowDays - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val releases = recentShowPreviews(state.shows, state.followed, cutoff, includeUndated = settings.windowDays == 14)
        val window = BrinkInboxPolicy.window(BrinkInboxPolicy.followedEpisodes(releases, state.followed), settings.windowDays, today, zone)
        return BrinkInboxPolicy.available(window, settings, state.archived, state.completed, state.queueSet,
            state.current?.id).mapTo(HashSet()) { it.id }
    }
    fun stopSearch() {
        searchGate.advance()
        searchJob?.cancel()
        searchJob = null
        activeSearchKey = null
        discoveryGate.advance()
        discoveryJob?.cancel()
        discoveryJob = null
        mutableState.update { it.copy(searching = false, discovering = false) }
    }
    fun searchRemote(query: String, immediate: Boolean = false) {
        if (mutableState.value.restoring || mutableState.value.loadFailed || BrinkConnectivity.online.value == false) return
        val key = BrinkSearchPolicy.requestKey(query)
        if (!immediate && key == activeSearchKey && (searchJob?.isActive == true || mutableState.value.searchQuery == key)) return
        val ticket = searchGate.advance()
        searchJob?.cancel()
        activeSearchKey = key
        if (key.length < 2) {
            mutableState.update { it.copy(searching = false, searchQuery = key, searchShows = emptyList(), searchResults = emptyList(), searchEpisodes = emptyList(), searchError = null, searchCorrection = null) }
            return
        }
        discoveryGate.advance()
        discoveryJob?.cancel()
        discoveryJob = null
        mutableState.update { it.copy(discovering = false) }
        val region = mutableState.value.librarySettings.storefront()
        searchAnswers.get("$region|$key")?.let { cached ->
            mutableState.update { it.copy(searching = false, searchQuery = key, searchShows = cached.shows, searchResults = cached.shows.map(Show::id),
                searchEpisodes = cached.episodes, searchError = null, searchCorrection = cached.correction) }
            return
        }
        mutableState.update { it.copy(searching = true, searchQuery = key, searchError = null,
            searchShows = if (it.searchQuery == key) it.searchShows else emptyList(),
            searchResults = if (it.searchQuery == key) it.searchResults else emptyList(),
            searchEpisodes = if (it.searchQuery == key) it.searchEpisodes else emptyList(),
            searchCorrection = if (it.searchQuery == key) it.searchCorrection else null) }
        searchJob = viewModelScope.launch {
            try {
                if (!immediate) delay(250)
                val answer = understoodSearch(query, region)
                ensureActive()
                searchAnswers.put("$region|$key", answer)
                if (searchGate.accepts(ticket)) mutableState.update {
                    it.copy(searchQuery = key, searchShows = answer.shows, searchResults = answer.shows.map(Show::id),
                        searchEpisodes = answer.episodes, searchError = null, searchCorrection = answer.correction)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (searchGate.acceptsFailure(ticket, failure)) mutableState.update {
                    it.copy(searchError = R.string.brink_ui2_search_failed)
                }
            } finally {
                if (searchGate.accepts(ticket)) mutableState.update { it.copy(searching = false) }
            }
        }
    }
    private class SearchAnswer(val shows: List<Show>, val episodes: List<BrinkRemoteEpisode>, val correction: String?)
    /** Final answers after any spelling retry, so returning to a query never repeats the retries. */
    private val searchAnswers = BrinkDirectoryCache<SearchAnswer>(capacity = 24)

    /**
     * The directory's answer for what the listener meant. The typed query goes first; only when it comes back
     * thin does Brink retry, at most twice, with the cleaned or corrected query, then shows' leading words.
     */
    private suspend fun understoodSearch(query: String, region: String): SearchAnswer = kotlinx.coroutines.coroutineScope {
        suspend fun episodesFor(term: String) = runCatching { repository.searchEpisodes(term, region) }
            .getOrElse { if (it is CancellationException) throw it; emptyList() }
        // Shows and episodes load together; an episode-search failure never hides show results.
        val typedEpisodes = async { episodesFor(query) }
        val typedShows = repository.search(query, mutableState.value.shows, region)
        if (BrinkSearchUnderstanding.satisfied(query, typedShows.map(Show::title))) {
            return@coroutineScope SearchAnswer(typedShows, typedEpisodes.await(), null)
        }
        val current = mutableState.value
        val vocabulary = withContext(Dispatchers.Default) {
            BrinkSearchUnderstanding.vocabulary((current.shows.asSequence() + current.discoveryShows.asSequence() +
                repository.cachedPodcastChart(region, null).orEmpty().asSequence().map(BrinkRankedShow::show) + typedShows.asSequence())
                .flatMap { sequenceOf(it.title, it.publisher) })
        }
        var shows = typedShows
        var correction: String? = null
        // Both retries go out together: one after the other added a whole directory round trip before any show
        // appeared. They are still taken best first, and the other is dropped once one answers better.
        val lookups = BrinkSearchUnderstanding.alternatives(query, vocabulary).take(2).map { term ->
            term to async {
                runCatching { repository.search(term, current.shows, region) }
                    .getOrElse { if (it is CancellationException) throw it; emptyList() }
            }
        }
        for ((term, lookup) in lookups) {
            val found = lookup.await()
            val better = found.isNotEmpty() && (typedShows.isEmpty() ||
                BrinkSearchUnderstanding.satisfied(term, found.map(Show::title)) && !BrinkSearchUnderstanding.satisfied(query, typedShows.map(Show::title), 1))
            if (better) {
                shows = (found + typedShows).distinctBy { it.feedUrl.trim().ifBlank { it.id } }.take(40)
                correction = term
                break
            }
        }
        lookups.forEach { it.second.cancel() }
        var episodes = typedEpisodes.await()
        if (episodes.isEmpty() && correction != null) episodes = episodesFor(correction)
        SearchAnswer(shows, episodes, correction)
    }

    internal fun cachedPodcastChart(region: String, genre: Int?) = repository.cachedPodcastChart(region, genre)

    internal suspend fun podcastChart(region: String, genre: Int?) = repository.podcastChart(region, genre)

    fun loadDiscover(force: Boolean = false) {
        if (BrinkConnectivity.online.value == false) return
        if (mutableState.value.restoring || mutableState.value.loadFailed || mutableState.value.discovering || (!force && mutableState.value.discoveryShows.isNotEmpty())) return
        val ticket = discoveryGate.advance()
        mutableState.update { it.copy(discovering = true, discoveryError = null) }
        discoveryJob = work {
            try {
                val shows = repository.discover(knownShows = mutableState.value.shows, force = force)
                currentCoroutineContext().ensureActive()
                if (discoveryGate.accepts(ticket)) mutableState.update { it.copy(discoveryShows = shows, discoveries = shows.map(Show::id), discoveryError = null) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (discoveryGate.acceptsFailure(ticket, failure)) mutableState.update {
                    it.copy(discoveryError = R.string.brink_ui2_discovery_failed)
                }
            } finally { if (discoveryGate.accepts(ticket)) mutableState.update { it.copy(discovering = false) } }
        }
    }
    fun addFeed(url: String) { work {
        val show = repository.addFeed(url)
        readBackgroundCatalogUpdates()
        val newlyFollowed = show.id !in mutableState.value.followed
        // "Download when following" applied only to follows from the show page, not Search or a feed URL.
        if (updateFollowed(show.id, true).awaitDurably() != null) {
            if (newlyFollowed) downloadOnFollow(show.id)
            message(R.string.brink_msg_following_772802, show.title)
        }
    } }
    /**
     * What a pasted link names, for the search link card: the show with Add or Open, a password prompt, or why not.
     * Nothing is saved. A YouTube link is resolved to its channel through Brink's backend first.
     */
    internal suspend fun previewLink(link: String): BrinkLinkPreview {
        val youtube = BrinkYouTubeFeedUrl.isYouTubeLink(link)
        return try {
            val feedUrl = if (youtube) withContext(Dispatchers.IO) { youTubeFeedUrl(link) } else link
            val show = repository.previewFeed(feedUrl)
            val following = show.id in mutableState.value.followed ||
                BrinkFeedIdentity.find(mutableState.value.shows, show.feedUrl, mutableState.value.followed)?.id in mutableState.value.followed
            BrinkLinkPreview.Ready(show, show.feedUrl.ifBlank { feedUrl }, following, youtube)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BrinkFeedAuthRequired) { BrinkLinkPreview.NeedsPassword(failure.feedUrl) }
        catch (failure: BrinkYouTubeCatalog.LookupException) { BrinkLinkPreview.YouTubeFailed(failure.failure) }
        catch (failure: Exception) {
            val invalid = failure is BrinkUserArgumentFailure
            when {
                youtube -> BrinkLinkPreview.YouTubeFailed(if (invalid) BrinkYouTubeCatalog.LookupFailure.NotFound
                    else BrinkYouTubeCatalog.LookupFailure.Unavailable)
                invalid -> BrinkLinkPreview.NotFollowable
                else -> BrinkLinkPreview.Unreachable
            }
        }
    }

    private fun youTubeFeedUrl(link: String): String = when (val target = BrinkYouTubeFeedUrl.target(link)) {
        is BrinkYouTubeFeedUrl.Target.Feed -> target.url
        is BrinkYouTubeFeedUrl.Target.ChannelLookup ->
            BrinkYouTubeFeedUrl.feedUrlForChannel(BrinkYouTubeCatalog.resolveChannel(target.link).id)
        null -> throw BrinkYouTubeCatalog.LookupException(BrinkYouTubeCatalog.LookupFailure.NotFound)
    }

    /** Follows the show a link card previewed and returns its ID, or throws for the card to explain. */
    internal suspend fun followLink(preview: BrinkLinkPreview.Ready): String {
        val state = mutableState.value
        brinkCheck(state.loaded && !state.restoring && !state.loadFailed, R.string.brink_ui2_refresh_library_changed)
        val show = repository.addFeed(preview.feedUrl, refreshExisting = false)
        readBackgroundCatalogUpdates()
        val newlyFollowed = show.id !in mutableState.value.followed
        if (newlyFollowed) {
            brinkCheck(updateFollowed(show.id, true).awaitDurably() != null, R.string.brink_ui2_refresh_library_changed)
            if (!preview.youtube) downloadOnFollow(show.id)
        }
        return show.id
    }

    /** Saves a feed's sign-in on this phone. The card previews the link again with it. */
    suspend fun saveFeedPassword(feedUrl: String, username: String, password: String) = withContext(Dispatchers.IO) {
        BrinkFeedCredentials.save(getApplication(), feedUrl, BrinkFeedCredentials.Credential(username, password))
    }

    /** Open a podcast by feed URL (podroll and recommendations) without following it. */
    fun openFeed(url: String, onOpened: (String) -> Unit) { work {
        // A show already saved opens at once, offline too; its page refreshes it. This downloaded the whole feed
        // first (a raw network error offline), then the page refreshed it again.
        val show = repository.addFeed(url, refreshExisting = false)
        readBackgroundCatalogUpdates()
        if (!mutableState.value.restoring) onOpened(show.id)
    } }
    private fun prepareTranscriptDuringPlayback(current: Episode) {
        val s = mutableState.value
        if (!s.playing || s.current?.id != current.id || s.restoring) return
        if (current.chaptersUrl.isNotBlank() && s.chaptersEpisodeId != current.id && !s.chaptersLoading) loadChapters(current)
        if (s.transcriptEpisodeId != current.id || (s.transcript.isEmpty() && !s.transcriptLoading)) loadTranscript(current)
    }
    fun loadTranscript(episode: Episode) {
        val ticket = transcriptGate.advance()
        transcriptJob?.cancel()
        mutableState.update { it.copy(transcriptEpisodeId = episode.id, transcript = emptyList(), transcriptLoading = true, transcriptError = null) }
        transcriptJob = viewModelScope.launch {
            try {
                var prepared: BrinkStudioCache.Entry? = null
                val reading = repository.transcript(episode) { prepared = it }
                fun publish(cues: List<TranscriptCue>) {
                    if (transcriptGate.accepts(ticket) && mutableState.value.transcriptEpisodeId == episode.id) {
                        mutableState.update { it.copy(transcript = cues, transcriptLoading = false) }
                    }
                }
                ensureActive()
                publish(reading)
                val entry = prepared ?: return@launch
                mutableState.map { it.current?.id == episode.id }.distinctUntilChanged().collectLatest { current ->
                    if (!current) publish(reading)
                    else BrinkTranscriptPlayback.follow(getApplication(), episode, entry).collect { verified ->
                        publish(verified.ifEmpty { reading })
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (transcriptGate.acceptsFailure(ticket, failure) && mutableState.value.transcriptEpisodeId == episode.id) mutableState.update {
                    it.copy(transcriptError = R.string.brink_ui2_transcript_failed)
                }
            } finally {
                if (transcriptGate.accepts(ticket) && mutableState.value.transcriptEpisodeId == episode.id) mutableState.update { it.copy(transcriptLoading = false) }
            }
        }
    }
    private var requestedChapterUrl: String? = null

    fun ensureChapters(episode: Episode, reconnected: Boolean = false) {
        if (shouldLoadChapters(episode, mutableState.value, requestedChapterUrl, reconnected)) loadChapters(episode)
    }

    fun loadChapters(episode: Episode) {
        if (chapterJob?.isActive == true && mutableState.value.chaptersEpisodeId == episode.id &&
            requestedChapterUrl == episode.chaptersUrl) return
        requestedChapterUrl = episode.chaptersUrl
        val ticket = chapterGate.advance()
        chapterJob?.cancel()
        mutableState.update { it.copy(chaptersEpisodeId = episode.id, chapters = episode.chapters, chaptersLoading = true, chaptersError = null, skippedChapters = emptySet()) }
        chapterJob = viewModelScope.launch {
            try {
                val skipped = BrinkPersistenceExecutor.submit { BrinkChapterSkipStore.read(getApplication(), episode.id) }.awaitDurably().orEmpty()
                if (chapterGate.accepts(ticket) && mutableState.value.chaptersEpisodeId == episode.id) mutableState.update { it.copy(skippedChapters = skipped) }
                val chapters = repository.chapters(episode)
                ensureActive()
                if (chapterGate.accepts(ticket) && mutableState.value.chaptersEpisodeId == episode.id) mutableState.update { it.copy(chapters = chapters) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (chapterGate.acceptsFailure(ticket, failure) && mutableState.value.chaptersEpisodeId == episode.id) mutableState.update {
                    it.copy(chaptersError = R.string.brink_ui2_chapters_failed)
                }
            } finally {
                if (chapterGate.accepts(ticket) && mutableState.value.chaptersEpisodeId == episode.id) mutableState.update { it.copy(chaptersLoading = false) }
            }
        }
    }
    /** Select or deselect one chapter of the loaded episode; at least one chapter stays selected. */
    fun setChapterIncluded(episodeId: String, startMs: Long, include: Boolean) {
        val state = mutableState.value
        if (state.restoring || state.loadFailed || state.chaptersEpisodeId != episodeId) return
        val next = BrinkChapterSkipPolicy.toggle(state.chapters, state.skippedChapters, startMs, include)
            ?: run { message(R.string.brink_msg_keep_at_least_one_chapter_selected_f0f214); return }
        val previous = state.skippedChapters
        mutableState.update { it.copy(skippedChapters = next) }
        val epoch = BrinkStorage.restoreEpoch()
        viewModelScope.launch {
            try { BrinkPersistenceExecutor.mutate(getApplication(), epoch) { BrinkChapterSkipStore.write(getApplication(), episodeId, next) }.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (mutableState.value.chaptersEpisodeId == episodeId) mutableState.update { it.copy(skippedChapters = previous) }
                message(R.string.brink_msg_chapter_choice_could_not_be_saved_95bf8c)
            }
        }
    }
    private fun saveCollections(value: BrinkCollections, automatic: Boolean = false,
        updateSettings: ((BrinkLibrarySettings) -> BrinkLibrarySettings)? = null): Boolean {
        val state = mutableState.value
        if (state.restoring || state.loadFailed || !state.loaded) return false
        val known = state.shows.mapTo(HashSet()) { it.id }
        val settings = try {
            BrinkCollectionsStore.validate(value) { it in known }
            updateSettings?.invoke(state.librarySettings)?.validated() ?: state.librarySettings
        } catch (_: IllegalArgumentException) {
            message(R.string.brink_msg_choose_a_valid_name_and_shows_for_this_c_5cc152)
            return false
        }
        val previous = BrinkCollections(state.folders, state.smartPlaylists)
        val ticket = ++collectionEditGeneration
        val epoch = BrinkStorage.restoreEpoch()
        if (updateSettings != null) librarySettingsEdits++
        mutableState.update { it.copy(folders = value.folders, smartPlaylists = value.smartPlaylists, librarySettings = settings) }
        val write = enqueueMutation {
            // A cleanup the app runs on its own keeps the fields' edit times; see BrinkStorage.keepSyncEditTimes.
            if (automatic) BrinkStorage.keepSyncEditTimes(getApplication())
            if (updateSettings != null) librarySettingsStore.save(updateSettings(librarySettingsStore.snapshot()))
            collectionsStore.save(value)
            // Folder History keeps the layout this edit replaced; automatic cleanups aren't layouts the listener made.
            if (!automatic) runCatching { BrinkFolderHistory.record(getApplication(), previous.folders, value.folders) }
        }
        viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val durable = withContext(Dispatchers.IO) { runCatching { collectionsStore.snapshot() }.getOrDefault(previous) }
                if (ticket == collectionEditGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                    mutableState.update { it.copy(folders = durable.folders, smartPlaylists = durable.smartPlaylists) }
            }
            if (updateSettings != null && epoch == BrinkStorage.restoreEpoch()) readLibrarySettings()
        }
        return true
    }
    /** Folder History: put an earlier folder layout back. The current layout goes into the history first. */
    internal fun restoreFolderLayout(entry: BrinkFolderHistory.Entry): Boolean {
        val state = mutableState.value
        val known = state.shows.mapTo(HashSet()) { it.id }
        val referenced = state.smartPlaylists.mapNotNullTo(HashSet()) { it.rules.folderId }
        val folders = BrinkFolderHistory.restorable(entry, state.folders, referenced) { it in known }
        val saved = saveCollections(BrinkCollections(folders, state.smartPlaylists))
        if (saved) message(R.string.brink_p15_au_folder_restored)
        return saved
    }
    fun saveFolder(id: String?, name: String, showIds: List<String>, color: Int? = null, setColor: Boolean = false): Boolean {
        val state = mutableState.value
        if (id != null && state.folders.none { it.id == id }) return false
        val folder = BrinkFolder(id ?: java.util.UUID.randomUUID().toString(), name.trim(), showIds.distinct())
        val updated = club.cred.brink.thirdparty.PocketCastsFolderPolicy.upsert(state.folders, folder)
        val folders = if (id == null) updated.drop(1) + updated.first() else updated
        return saveCollections(BrinkCollections(folders, state.smartPlaylists), updateSettings = if (setColor) { settings ->
            settings.copy(folderColors = if (color == null) settings.folderColors - folder.id else settings.folderColors + (folder.id to color))
        } else null)
    }
    /** Library "Add suggested folders": the genre groups become saved folders in one write; returns how many. */
    internal fun addSuggestedFolders(suggestions: List<Pair<String, List<String>>>): Int {
        val state = mutableState.value
        val taken = state.folders.mapTo(HashSet()) { it.name.trim().lowercase() }
        val added = suggestions.filter { (name, ids) -> name.isNotBlank() && ids.isNotEmpty() && taken.add(name.trim().lowercase()) }
            .map { (name, ids) -> BrinkFolder(java.util.UUID.randomUUID().toString(), name.trim(), ids.distinct()) }
        if (added.isEmpty()) { message(R.string.brink_p15_lib_no_suggestions); return 0 }
        if (!saveCollections(BrinkCollections(state.folders + added, state.smartPlaylists))) return 0
        message(BrinkNotice.plural(R.plurals.brink_p15_lib_added_folders, added.size))
        return added.size
    }
    fun deleteFolder(id: String) {
        val state = mutableState.value
        if (state.smartPlaylists.any { it.rules.folderId == id }) {
            message(R.string.brink_msg_edit_the_smart_playlists_using_this_fold_1ca2e1); return
        }
        saveCollections(BrinkCollections(state.folders.filterNot { it.id == id }, state.smartPlaylists)) { settings ->
            settings.copy(folderSorts = settings.folderSorts - id, folderColors = settings.folderColors - id)
        }
    }
    fun moveFolder(id: String, direction: Int) {
        val state = mutableState.value
        saveCollections(BrinkCollections(club.cred.brink.thirdparty.PocketCastsFolderPolicy.move(state.folders, id, direction), state.smartPlaylists))
    }
    internal fun saveSmartPlaylist(id: String, name: String, rules: BrinkSmartRules): Boolean {
        val state = mutableState.value
        val original = state.smartPlaylists.firstOrNull { it.id == id } ?: return false
        return saveComposedSmartPlaylist(original, name, rules, state.librarySettings.playlistFolderColors["smart:$id"])
    }
    internal fun saveComposedSmartPlaylist(original: BrinkSmartPlaylist?, name: String, rules: BrinkSmartRules, color: Int?): Boolean {
        val state = mutableState.value
        if (original != null && state.smartPlaylists.firstOrNull { it.id == original.id } != original) {
            message(R.string.brink_ui2_library_changed_loading)
            return false
        }
        val playlist = BrinkSmartPlaylist(original?.id ?: java.util.UUID.randomUUID().toString(), name.trim(), rules)
        val existing = state.smartPlaylists.indexOfFirst { it.id == playlist.id }
        val values = state.smartPlaylists.toMutableList().apply { if (existing < 0) add(playlist) else set(existing, playlist) }
        val key = "smart:${playlist.id}"
        val updateColor: ((BrinkLibrarySettings) -> BrinkLibrarySettings)? =
            if (state.librarySettings.playlistFolderColors[key] == color) null
            else { settings -> settings.withPlaylistFolderColor(key, color) }
        return saveCollections(BrinkCollections(state.folders, values), updateSettings = updateColor)
    }

    internal suspend fun seedPlaylistStarters(newReleases: String, underAnHour: String) {
        val epoch = BrinkStorage.restoreEpoch()
        val app = getApplication<Application>()
        val canUseLibrary = withContext(Dispatchers.IO) {
            val recovery = BrinkGoogleSync.signInRecovery.value
            if (recovery.pending || recovery == BrinkSignInRecovery.Review) false
            else !BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || BrinkGoogleAccounts.email(app) == null ||
                BrinkStorage.googleSyncState(app).baseline != null ||
                BrinkGoogleSync.status.value in setOf(BrinkGoogleSyncPhase.Saved, BrinkGoogleSyncPhase.Restored, BrinkGoogleSyncPhase.NoBackup) ||
                recovery in setOf(BrinkSignInRecovery.Current, BrinkSignInRecovery.Restored, BrinkSignInRecovery.NoBackup) ||
                BrinkGoogleAccounts.deviceSignIn && BrinkDriveBackup.prefs(app).getBoolean("restoreChecked", false)
        }
        val state = mutableState.value
        if (!canUseLibrary || epoch != BrinkStorage.restoreEpoch() || !state.loaded || state.loadFailed || state.restoring ||
            state.bulkWorking || state.pendingRestore != null || state.iphoneBackupPreparing || state.librarySettings.playlistStartersInitialized) return
        val existing = state.playlists.isNotEmpty() || state.smartPlaylists.isNotEmpty()
        val shows = state.shows.filter { it.id in state.followed && it.id != "local-files" }
        if (!existing && shows.isEmpty()) return
        val updated = if (existing) state.smartPlaylists else BrinkSmartPlaylistDefaults.starters(shows, newReleases, underAnHour).asReversed()
        saveCollections(BrinkCollections(state.folders, updated)) { it.copy(playlistStartersInitialized = true) }
    }
    /**
     * Folds a feed followed under more than one show ID into one follow (see [BrinkFeedIdentity] and
     * [BrinkDuplicateFollowMerge]). Runs at launch and after a sync or restore applies; once the library has no
     * duplicates it finds nothing to do. Copies spelled differently hold the same episode under different IDs, so each
     * dropped copy's stateful episodes are matched to the kept copy's (guid, then audio URL, then title and date) and
     * their likes, progress, History, bookmarks, archive choices, downloads, playlists and Up Next places move first. A
     * feed with an episode that can't be matched, a dropped episode playing now, or a download still running is left
     * followed as it is and tried again later. One feed at a time, each in one transaction.
     *
     * The keeper is chosen from synced data only, so another phone running this keeps the same copy and its moves are
     * the same edits; the sync merge then sees matching changes rather than fighting over which copy survives.
     */
    private fun mergeDuplicateFollows(followedBeforeSync: Set<String>? = null) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        if (duplicateFollowJob?.isActive == true && followedBeforeSync == null) return
        val epoch = BrinkStorage.restoreEpoch()
        val previous = duplicateFollowJob
        duplicateFollowJob = viewModelScope.launch {
            previous?.join()
            try { foldDuplicateFollows(epoch, followedBeforeSync) }
            catch (cancelled: CancellationException) { throw cancelled }
            // A failed step committed nothing (each feed is one transaction); the next launch tries again.
            catch (_: Exception) { }
        }
    }

    /**
     * [followedBeforeSync] is the follow list before a sync version applied. A copy that version unfollowed while the
     * same feed stays followed is another phone's merge; this phone's own unsynced state on that copy came along in the
     * merged version and is moved onto the keeper too, instead of staying on a show nobody follows.
     */
    private suspend fun foldDuplicateFollows(epoch: Long, followedBeforeSync: Set<String>?) {
        fun current() = epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring && !mutableState.value.loadFailed
        settleDuplicateQueue(epoch)
        val state = mutableState.value
        if (state.followed.isEmpty() || !current()) return
        val found = withContext(Dispatchers.Default) {
            val inFolders = state.folders.flatMapTo(HashSet()) { it.showIds }
            val inSmart = state.smartPlaylists.flatMapTo(HashSet()) { it.rules.showIds }
            val duplicates = if (state.followed.size < 2) emptyList() else BrinkFeedIdentity.duplicateFollows(state.shows, state.followed) { id ->
                id in state.showPreferences || id in state.showRetention || id in inFolders || id in inSmart
            }
            val unfollowed = followedBeforeSync.orEmpty() - state.followed
            if (unfollowed.isEmpty()) return@withContext duplicates
            val keepers = BrinkFeedIdentity.ids(state.shows.filter { it.id in state.followed }, state.followed)
            val byId = state.shows.associateBy(Show::id)
            duplicates + unfollowed.mapNotNull { id -> byId[id]?.feedUrl?.let(BrinkFeedIdentity::key)?.let(keepers::get)?.let { it to id } }
                .groupBy({ it.first }, { it.second }).map { (keep, drop) -> BrinkFeedIdentity.DuplicateFollow(keep, drop.sorted()) }
        }
        val kept = ArrayList<String>()
        for (merge in found) {
            if (!current()) return
            val task = currentCoroutineContext()
            suspend fun decide() = withContext(Dispatchers.IO) {
                runCatching { duplicateFollowStore.plan(merge) { task.ensureActive() } }.getOrNull()
            }
            var decision = decide()
            // Once per keeper per launch: a feed whose missing episode is truly gone costs one conditional fetch.
            if (BrinkDuplicateFollowMerge.refreshKeeperFirst(decision) && duplicateKeeperRefreshes.add(merge.keep)) {
                android.util.Log.i(DUPLICATE_TAG, "Refreshing ${merge.keep} before merging ${merge.drop}: $decision")
                val refreshed = runCatching { repository.refreshCatalogShow(merge.keep) }
                if (refreshed.isSuccess) { readBackgroundCatalogUpdates(); refreshedShows[merge.keep] = android.os.SystemClock.elapsedRealtime() }
                if (!current()) return
                decision = decide()
            }
            val plan = (decision as? BrinkDuplicateFollowMerge.Decision.Merge)?.plan ?: run {
                android.util.Log.i(DUPLICATE_TAG, "Left ${merge.drop} followed beside ${merge.keep}: ${decision ?: "a copy is still being saved"}")
                null
            } ?: continue
            val timeline = duplicateTimeline(plan)
            if (!current()) return
            ++followedEditGeneration
            val outcome = try {
                BrinkPersistenceExecutor.mutate(getApplication(), epoch) { duplicateFollowStore.apply(plan, timeline) }.awaitDurably()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (outcome == BrinkDuplicateFollowStore.Outcome.Merged) kept += plan.keep
            android.util.Log.i(DUPLICATE_TAG, "Merging ${plan.drop} into ${plan.keep}: ${outcome ?: "failed"}")
        }
        if (kept.isEmpty() || !current()) return
        mutableState.update { it.copy(followed = BrinkStorage.stringSet(getApplication(), "brink-native", "followed")) }
        readPreferences(); readProgress(force = true); readArchiveState(force = true); pollDownloads(); readLibrarySettings()
        settleDuplicateQueue(epoch)
        // The kept copy is refreshed so its page lists every episode.
        kept.forEach { if (it in mutableState.value.followed) refreshShow(it) }
    }

    /**
     * Who owns Up Next for a feed whose dropped episodes are queued. With a session loaded the service owns it, and the
     * merge needs the controller to replace those items afterwards; at launch the session may still be restoring, so
     * this waits a few seconds for it.
     */
    private suspend fun duplicateTimeline(plan: BrinkDuplicateFollowMerge.FeedPlan): BrinkDuplicateFollowStore.Timeline {
        val saved = BrinkPersistenceExecutor.submit { playbackStore.snapshot() }.awaitDurably()
        if (saved.currentId == null) return if (controller?.currentMediaItem == null) BrinkDuplicateFollowStore.Timeline.Detached
            else BrinkDuplicateFollowStore.Timeline.Unavailable
        if (saved.queue.none { it in plan.moves }) return BrinkDuplicateFollowStore.Timeline.Active
        val player = withTimeoutOrNull(5_000) {
            var ready: MediaController? = null
            while (ready == null) { ready = controller?.takeIf { it.currentMediaItem != null }; if (ready == null) delay(100) }
            ready
        } ?: return BrinkDuplicateFollowStore.Timeline.Unavailable
        return if (player.currentMediaItem?.mediaId == saved.currentId) BrinkDuplicateFollowStore.Timeline.Active
            else BrinkDuplicateFollowStore.Timeline.Unavailable
    }

    /**
     * Applies Up Next moves a merge left for the playback service (see [BrinkDuplicateFollowStore]): the queued
     * dropped episodes are replaced by the kept ones through the controller, as a linked queue is, and once the service
     * has saved the new queue the moves are settled. With no session loaded the saved queue is rewritten directly.
     */
    private suspend fun settleDuplicateQueue(epoch: Long) {
        val moves = BrinkPersistenceExecutor.submit { duplicateFollowStore.queueMoves() }.awaitDurably()
        if (moves.isEmpty() || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return
        val player = controller
        if (player == null || player.currentMediaItem == null) {
            if (BrinkPersistenceExecutor.mutate(getApplication(), epoch) { duplicateFollowStore.settleDetachedQueue() }.awaitDurably() == true)
                refreshDetachedQueue()
            return
        }
        val start = player.currentMediaItemIndex + 1
        val pending = (start until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val target = BrinkDuplicateFollowMerge.moveQueue(pending, player.currentMediaItem?.mediaId, moves)
        if (target != pending) {
            // Offline copies moved with the merge; their media items must name the kept episode's file.
            pollDownloads()
            val episodes = readEpisodePreviews(target)
            if (episodes.map(Episode::id) != target || controller !== player || epoch != BrinkStorage.restoreEpoch()) return
            val now = (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            if (player.currentMediaItemIndex + 1 != start || now != pending) return
            player.replaceMediaItems(start, player.mediaItemCount, episodes.map(::mediaItem))
            withTimeoutOrNull(3_000) {
                while (BrinkPersistenceExecutor.submit { playbackStore.snapshot().queue }.awaitDurably() != target) delay(50)
            }
        }
        BrinkPersistenceExecutor.mutate(getApplication(), epoch) { duplicateFollowStore.settleQueue() }.awaitDurably()
    }
    /** A suggested smart playlist, saved under its fixed ID; a second tap or an existing copy adds nothing. */
    internal fun addSmartPlaylistTemplate(template: BrinkSmartPlaylistDefaults.Template, name: String) {
        val state = mutableState.value
        val values = BrinkSmartPlaylistDefaults.withTemplate(state.smartPlaylists, template, name) ?: return
        saveCollections(BrinkCollections(state.folders, values))
    }
    /** iPhone's genre suggestion ("From shows you follow"). */
    internal fun addSmartPlaylistGenre(genre: String) {
        val state = mutableState.value
        val values = BrinkSmartPlaylistDefaults.withGenre(state.smartPlaylists, genre) ?: return
        saveCollections(BrinkCollections(state.folders, values))
    }
    /**
     * iPhone "Delete All Playlists": every manual and smart playlist, their colours and their automatic downloads.
     * Episodes, downloads already on the phone and listening history stay.
     */
    internal fun deleteAllPlaylists() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        if (state.smartPlaylists.isNotEmpty() && !saveCollections(BrinkCollections(state.folders, emptyList()),
                updateSettings = { settings -> settings.playlistFolderColors.keys.filter { it.startsWith("smart:") }
                    .fold(settings) { next, key -> next.withPlaylistFolderColor(key, null) } })) return
        val manualColours = mutableState.value.librarySettings.playlistFolderColors.keys.filter { it.startsWith("manual:") }
        if (state.playlists.isNotEmpty()) {
            if (manualColours.isNotEmpty()) librarySettingsEdits++
            mutableState.update { current -> current.copy(playlists = emptyList(), librarySettings = manualColours
                .fold(current.librarySettings) { next, key -> next.withPlaylistFolderColor(key, null) }) }
            persistPlaylists()
            if (manualColours.isNotEmpty()) enqueueMutation {
                librarySettingsStore.save(manualColours.fold(librarySettingsStore.snapshot()) { next, key -> next.withPlaylistFolderColor(key, null) })
            }
        }
        if (state.downloadAutomation.playlistIds.isNotEmpty() || state.downloadAutomation.playlistLimits.isNotEmpty())
            updateDownloadAutomation { it.copy(playlistIds = emptySet(), playlistLimits = emptyMap()) }
    }
    /** Bulk "Remove from Playlist" (iPhone "Remove N Episodes"); one write for the whole selection. */
    internal fun removeFromPlaylist(playlistId: String, episodeIds: Collection<String>) {
        val remove = episodeIds.toHashSet()
        if (remove.isEmpty()) return
        val playlist = mutableState.value.playlists.firstOrNull { it.id == playlistId } ?: return
        val kept = playlist.episodeIds.filterNot { it in remove }
        if (kept.size == playlist.episodeIds.size) return
        mutableState.update { it.copy(playlists = it.playlists.map { p -> if (p.id == playlistId) p.copy(episodeIds = kept) else p }) }
        persistPlaylists()
        message(BrinkNotice.plural(R.plurals.brink_p15_playlist_removed, playlist.episodeIds.size - kept.size))
    }
    /**
     * Folds identical copies of a suggested smart playlist (see [BrinkSmartPlaylistDefaults]). It runs after every
     * library read, including the one after a sync merge, and only removes untouched, unreferenced copies, so the
     * removal syncs like a delete and the other phone, running the same rule, keeps the same copy.
     */
    private fun collapseDuplicateDefaultSmartPlaylists() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val colours = state.librarySettings.playlistFolderColors
        val downloads = state.downloadAutomation.playlistIds
        val values = BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(state.smartPlaylists) { id ->
            "smart:$id" in colours || "smart:$id" in downloads
        } ?: return
        val value = BrinkCollections(state.folders, values)
        // A library that doesn't validate yet (a show still loading) waits for the next read rather than raising
        // the edit-failed message for a cleanup the listener never asked for.
        val known = state.shows.mapTo(HashSet()) { it.id }
        if (runCatching { BrinkCollectionsStore.validate(value) { it in known } }.isFailure) return
        saveCollections(value, automatic = true)
    }
    fun deleteSmartPlaylist(id: String) {
        val state = mutableState.value
        val key = "smart:$id"
        saveCollections(BrinkCollections(state.folders, state.smartPlaylists.filterNot { it.id == id }),
            updateSettings = if (key in state.librarySettings.playlistFolderColors) {
                { settings -> settings.withPlaylistFolderColor(key, null) }
            } else null)
    }

    internal fun setPlaylistFolderColor(key: String, color: Int?) {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || state.bulkWorking) return
        val id = key.substringAfter(':')
        val exists = when {
            key.startsWith("manual:") -> state.playlists.any { it.id == id }
            key.startsWith("smart:") -> state.smartPlaylists.any { it.id == id }
            else -> false
        }
        if (exists) updateLibrarySettings { it.withPlaylistFolderColor(key, color) }
    }

    /** Caller presents queue replacement confirmation; keep the amount of native timeline work bounded. */
    fun playEpisodeBatch(ids: List<String>, source: BrinkAutoPlaySource? = null) = playEpisodeBatch(ids, allowMetered = false, source = source)

    private fun playEpisodeBatch(ids: List<String>, allowMetered: Boolean, source: BrinkAutoPlaySource?) {
        val state = mutableState.value
        if (state.restoring || state.loadFailed || !state.loaded || controller == null) return
        stopClipPreview()
        dismissStreamWarning()
        val requested = ids.asSequence().distinct().take(100).toList()
        val ticket = ++playIntentGeneration
        val epoch = BrinkStorage.restoreEpoch()
        pendingPlayJob?.cancel()
        pendingPlayJob = viewModelScope.launch {
            try {
                val episodes = readEpisodePreviews(requested)
                if (episodes.isEmpty() || ticket != playIntentGeneration || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                val first = episodes.first()
                if (!allowMetered && shouldWarnBeforeStreaming(first)) {
                    mutableState.update { it.copy(streamWarning = BrinkStreamWarning(first, null, source, batchIds = requested)) }
                    return@launch
                }
                val archived = episodes.map { it.id }.filter { it in mutableState.value.archived }
                if (archived.isNotEmpty()) {
                    if (enqueueMutation { archiveStore.unarchive(archived) }.awaitDurably() == null ||
                        ticket != playIntentGeneration || epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                    readArchiveState()
                }
                if (ticket == playIntentGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                    if (source != null) enqueueMutation { BrinkAutoPlaySourceStore.write(getApplication(), source) }
                    startEpisodeBatch(episodes)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.brink_msg_the_selected_episodes_could_not_be_loade_0aef49) }
        }
    }
    private fun startEpisodeBatch(episodes: List<Episode>) {
        val player = controller ?: return
        rememberQueueEdit("Before replacing queue")
        // The first episode resumes where it was left, as tapping its row does; it restarted at 0:00 and its next
        // checkpoint overwrote the saved place.
        val first = episodes.first()
        val saved = if (first.id in mutableState.value.completed) 0L else mutableState.value.resumes[first.id]?.positionMs ?: 0L
        player.setMediaItems(episodes.map(::mediaItem), 0,
            BrinkShowPlaybackPolicy.initialPosition(saved, showPreferences(first.showId).skipIntroSeconds))
        player.prepare(); player.play(); syncPlayer()
    }

    fun bulkEpisodes(ids: List<String>, action: BrinkBulkAction) {
        launchBulk(ids, { brinkBulkSummary(action, it) }) { selected, epoch ->
            when (action) {
                BrinkBulkAction.Archive, BrinkBulkAction.Unarchive -> archiveEpisodes(selected, action == BrinkBulkAction.Archive, epoch)
                BrinkBulkAction.PlayNext, BrinkBulkAction.PlayLast -> {
                    val rows = readEpisodePreviews(selected).associateBy { it.id }
                    if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launchBulk 0 to selected.size
                    enqueueMutation { archiveStore.unarchive(rows.keys) }.awaitDurably(); readArchiveState()
                    val player = controller ?: brinkFail(R.string.brink_ui2_wait_for_playback_queue)
                    val currentId = player.currentMediaItem?.mediaId
                    val accepted = selected.filter { it != currentId && it in rows }
                    val pending = if (currentId == null) mutableState.value.queue else
                        (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                    val next = action == BrinkBulkAction.PlayNext
                    val merged = BrinkBulkQueuePolicy.merge(pending, accepted, currentId, next)
                    if (currentId == null) {
                        mutableState.update { it.copy(queue = merged) }
                        saveDetachedQueue(BrinkDetachedQueueEdit.Add(accepted, next))
                    } else {
                        val chosen = accepted.toSet()
                        val indexes = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                            .filter { player.getMediaItemAt(it).mediaId in chosen }.sortedDescending()
                        // Remove contiguous ranges from the end, retaining the active item and its position.
                        var end = -1; var start = -1
                        for (index in indexes) {
                            if (end < 0) { end = index + 1; start = index }
                            else if (index == start - 1) start = index
                            else { player.removeMediaItems(start, end); end = index + 1; start = index }
                        }
                        if (end >= 0) player.removeMediaItems(start, end)
                        val items = accepted.mapNotNull(rows::get).map(::mediaItem)
                        if (items.isNotEmpty()) player.addMediaItems(if (next) player.currentMediaItemIndex + 1 else player.mediaItemCount, items)
                        syncPlayer()
                    }
                    accepted.size to (selected.size - accepted.size)
                }
                BrinkBulkAction.RemoveFromQueue -> {
                    val player = controller ?: brinkFail(R.string.brink_ui2_wait_for_playback_queue)
                    val chosen = selected.toSet()
                    val pending = if (player.currentMediaItem == null) mutableState.value.queue else
                        (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                    val removed = pending.count { it in chosen }
                    if (removed > 0) rememberQueueEdit("Before removing episodes", pending)
                    if (player.currentMediaItem == null) {
                        val remaining = pending.filterNot { it in chosen }
                        mutableState.update { it.copy(queue = remaining) }; saveDetachedQueue(BrinkDetachedQueueEdit.Remove(chosen))
                    } else {
                        val indexes = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                            .filter { player.getMediaItemAt(it).mediaId in chosen }.sortedDescending()
                        var end = -1; var start = -1
                        for (index in indexes) {
                            if (end < 0) { end = index + 1; start = index }
                            else if (index == start - 1) start = index
                            else { player.removeMediaItems(start, end); end = index + 1; start = index }
                        }
                        if (end >= 0) player.removeMediaItems(start, end)
                        syncPlayer()
                    }
                    removed to (selected.size - removed)
                }
                BrinkBulkAction.MarkPlayed, BrinkBulkAction.MarkUnplayed -> {
                    // The playing episode is finished through the player, so playback moves on; written here it kept
                    // playing while labelled played, and a later Resume restarted it from the beginning.
                    val playingId = controller?.currentMediaItem?.mediaId?.takeIf { action == BrinkBulkAction.MarkPlayed && it in selected }
                    val written = if (playingId == null) selected else selected - playingId
                    val before = mutableState.value.completed
                    val changed = written.count { (it in before) != (action == BrinkBulkAction.MarkPlayed) } + (if (playingId != null) 1 else 0)
                    if (written.isNotEmpty()) enqueueProgress { progressStore.markManyCompleted(written, action == BrinkBulkAction.MarkPlayed) }.awaitDurably()
                    if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) {
                        readProgress()
                        if (action == BrinkBulkAction.MarkPlayed) removeFromUpNext(written.toSet())
                        if (playingId != null) markCurrentPlayed()
                    }
                    changed to 0
                }
                BrinkBulkAction.Like, BrinkBulkAction.Unlike -> {
                    val before = mutableState.value.liked
                    val changed = selected.count { (it in before) != (action == BrinkBulkAction.Like) }
                    updateLiked(selected.toSet(), action == BrinkBulkAction.Like).awaitDurably()
                    changed to 0
                }
                BrinkBulkAction.Download, BrinkBulkAction.RemoveDownloads -> {
                    var processed = 0; var skipped = 0
                    for ((index, id) in selected.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) break
                        // Nothing to remove, or already downloading or downloaded. Removing a download that didn't
                        // exist still counted as done and blocked that episode's later automatic download.
                        val existing = mutableState.value.downloads[id]?.status
                        if (action == BrinkBulkAction.RemoveDownloads && existing == null) continue
                        if (action == BrinkBulkAction.Download && existing != null && existing != DownloadManager.STATUS_FAILED) continue
                        val episode = withContext(Dispatchers.IO) { episodePreview(id) }
                        if (episode == null || (action == BrinkBulkAction.Download &&
                            (!episode.audio.startsWith("https://", true) || !BrinkPublisherVideo.canDownload(episode)))) { skipped++; continue }
                        try {
                            val applied = BrinkPersistenceExecutor.mutate(getApplication(), epoch) {
                                if (action == BrinkBulkAction.RemoveDownloads) {
                                    val saved = playbackStore.snapshot()
                                    if (id == saved.currentId || id in saved.queue || id in BrinkDownloadPlaybackProtection.snapshot()) false
                                    else downloadStore.remove(id)
                                } else { archiveStore.unarchive(listOf(id)); downloadStore.request(episode); true }
                            }.awaitDurably()
                            if (applied == true) processed++ else skipped++
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { skipped++ }
                        if (index % 10 == 9) yield()
                    }
                    pollDownloads()
                    processed to skipped
                }
            }
        }
    }
    fun bulkAddToPlaylist(ids: List<String>, playlistId: String) {
        val name: Any = mutableState.value.playlists.firstOrNull { it.id == playlistId }?.name ?: BrinkNotice.Text(R.string.brink_msg_the_playlist_0bed1e)
        launchBulk(ids, { added -> if (added == 0) BrinkNotice.text(R.string.brink_msg_already_in_2ba27c, name) else BrinkNotice.plural(R.plurals.brink_msg_added_episodes_to_e4e149, added, added, name) }) { selected, epoch ->
            val state = mutableState.value
            val playlist = state.playlists.firstOrNull { it.id == playlistId } ?: brinkFail(R.string.brink_ui2_playlist_unavailable)
            val merged = (playlist.episodeIds + selected).distinct()
            val updated = state.playlists.map { p -> if (p.id == playlistId) p.copy(episodeIds = merged) else p }
            val ticket = ++playlistEditGeneration
            mutableState.update { it.copy(playlists = updated) }
            try {
                enqueueMutation {
                    val rows = JSONArray().apply { updated.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("episodes", JSONArray(it.episodeIds))) } }
                    check(preferences.commitChanges { putString("playlists", rows.toString()) })
                }.awaitDurably()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (ticket == playlistEditGeneration && epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                    mutableState.update { it.copy(playlists = state.playlists) }
                throw failure
            }
            // Episodes already in it aren't "skipped or unavailable"; the message says when all were already there.
            (merged.size - playlist.episodeIds.size) to 0
        }
    }
    private fun launchBulk(ids: List<String>, describe: (Int) -> BrinkNotice,
        action: suspend (List<String>, Long) -> Pair<Int, Int>) {
        val state = mutableState.value
        if (state.bulkWorking || state.restoring || state.loadFailed || !state.loaded) return
        val requested = ids.asSequence().filter { it.isNotBlank() }.distinct().take(100).toList()
        if (requested.isEmpty()) { message(R.string.brink_msg_choose_episodes_available_in_this_librar_be53eb); return }
        val epoch = BrinkStorage.restoreEpoch()
        mutableState.update { it.copy(bulkWorking = true) }
        bulkJob = viewModelScope.launch {
            try {
                val selected = readCatalog { app, check -> requested.filter {
                    check(); BrinkCatalogStore.containsEpisode(app, it, excludeLocalFiles = false)
                } }
                if (epoch != BrinkStorage.restoreEpoch() || mutableState.value.restoring) return@launch
                if (selected.isEmpty()) { message(R.string.brink_msg_choose_episodes_available_in_this_librar_be53eb); return@launch }
                val (processed, skipped) = action(selected, epoch)
                val unavailable = skipped + requested.size - selected.size
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring)
                    message(describe(processed) + BrinkNotice.plural(R.plurals.brink_msg_skipped_or_unavailable_6a59ba, unavailable).takeIf { unavailable > 0 })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) message(R.string.brink_msg_the_bulk_action_could_not_finish_your_co_d7e00d) }
            finally { if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(bulkWorking = false) } }
        }
    }

    fun requestPlaylist(id: String?) { mutableState.update { it.copy(playlistEpisodeId = id) } }
    /** Copies the live order (current first) into a new manual playlist; Up Next is not modified. */
    fun saveUpNextAsPlaylist() {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed) return
        val player = controller
        val ids = (listOfNotNull(player?.currentMediaItem?.mediaId ?: state.current?.id) + (if (player?.currentMediaItem != null)
            (player.currentMediaItemIndex + 1 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } else state.queue))
            .filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) { message(R.string.brink_msg_up_next_is_empty_7507b7); return }
        if (ids.size > MAX_PLAYLIST_EPISODES) { message(R.string.brink_p12_playlist_save_limit); return }
        val name = getApplication<Application>().getString(R.string.brink_ui_up_next_f9730e) + " · " +
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date())
        val playlist = Playlist(java.util.UUID.randomUUID().toString(), name, ids)
        mutableState.update { it.copy(playlists = it.playlists + playlist) }; persistPlaylists()
        message(BrinkNotice.plural(R.plurals.brink_msg_saved_episodes_to_31dd81, ids.size, ids.size, name))
    }
    /** Shuffle chooses each following episode at random; turning it on picks one immediately. */
    fun toggleUpNextShuffle() {
        val enabling = !mutableState.value.playbackSettings.upNextShuffle
        updatePlaybackSettings { it.copy(upNextShuffle = enabling) }
        val player = controller
        if (enabling && player?.currentMediaItem != null) BrinkShufflePolicy.pick(player.currentMediaItemIndex, player.mediaItemCount)?.let { from ->
            val to = player.currentMediaItemIndex + 1
            if (from != to) { rememberQueueEdit("Before shuffling", (to until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }); player.moveMediaItem(from, to); syncPlayer() }
        }
        message(if (enabling) R.string.brink_msg_shuffle_on_a_random_episode_from_up_next_497aa5 else R.string.brink_msg_shuffle_off_e59f97)
    }
    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        val playlist = Playlist(java.util.UUID.randomUUID().toString(), name.trim(), listOfNotNull(mutableState.value.playlistEpisodeId))
        mutableState.update { it.copy(playlists = it.playlists + playlist, playlistEpisodeId = null) }; persistPlaylists()
        // Same feedback as adding to an existing playlist.
        if (playlist.episodeIds.isNotEmpty()) message(R.string.brink_msg_added_to_b5883c, playlist.name)
    }
    internal fun createComposedPlaylist(name: String, color: Int?): Boolean {
        val state = mutableState.value
        if (!state.loaded || state.restoring || state.loadFailed || name.isBlank() || name.length > 80) return false
        val playlist = Playlist(java.util.UUID.randomUUID().toString(), name.trim())
        val colorEntry = color?.let { "manual:${playlist.id}" to it }
        val settings = if (colorEntry == null) state.librarySettings else
            state.librarySettings.withPlaylistFolderColor(colorEntry.first, colorEntry.second)
        if (colorEntry != null) librarySettingsEdits++
        mutableState.update { it.copy(playlists = it.playlists + playlist, librarySettings = settings) }
        persistPlaylists(addedColor = colorEntry)
        return true
    }
    fun renamePlaylist(id: String, name: String) { if (name.isNotBlank()) { mutableState.update { it.copy(playlists = it.playlists.map { p -> if (p.id == id) p.copy(name = name.trim()) else p }) }; persistPlaylists() } }
    fun deletePlaylist(id: String) {
        val state = mutableState.value
        if (state.restoring || state.loadFailed || state.playlists.none { it.id == id }) return
        val key = "manual:$id"
        val colorKey = key.takeIf { it in state.librarySettings.playlistFolderColors }
        if (colorKey != null) librarySettingsEdits++
        mutableState.update { current ->
            current.copy(playlists = current.playlists.filterNot { it.id == id },
                librarySettings = if (colorKey == null) current.librarySettings
                    else current.librarySettings.withPlaylistFolderColor(colorKey, null))
        }
        persistPlaylists(removedColorKey = colorKey)
    }
    fun addToPlaylist(id: String) {
        val episode = mutableState.value.playlistEpisodeId ?: return
        mutableState.value.playlists.firstOrNull { it.id == id }?.let { playlist ->
            message(if (episode in playlist.episodeIds) R.string.brink_msg_already_in_2ba27c else R.string.brink_msg_added_to_b5883c, playlist.name)
        }
        mutableState.update { it.copy(playlists = it.playlists.map { p -> if (p.id == id) p.copy(episodeIds = (p.episodeIds + episode).distinct()) else p }, playlistEpisodeId = null) }; persistPlaylists()
    }
    /**
     * Manage playlists (iPhone 12-12): a tap adds the episode, a tap on a checked playlist removes it. The picker stays
     * open so one episode can join or leave several playlists.
     */
    fun togglePlaylistMembership(id: String) {
        val episode = mutableState.value.playlistEpisodeId ?: return
        val playlist = mutableState.value.playlists.firstOrNull { it.id == id } ?: return
        val member = episode in playlist.episodeIds
        if (!member && playlist.episodeIds.size >= MAX_PLAYLIST_EPISODES) { message(R.string.brink_p12_playlist_no_changes); return }
        mutableState.update { it.copy(playlists = it.playlists.map { p -> if (p.id != id) p
            else p.copy(episodeIds = if (member) p.episodeIds - episode else (p.episodeIds + episode).distinct()) }) }
        persistPlaylists()
        message(if (member) R.string.brink_p12_removed_from_playlist else R.string.brink_msg_added_to_b5883c, playlist.name)
    }
    internal fun savePlaylistLayout(value: BrinkPlaylistLayout) {
        if (mutablePlaylistLayout.value == value) return
        val generation = ++playlistLayoutGeneration
        mutablePlaylistLayout.value = value
        val write = BrinkPersistenceExecutor.submit { playlistLayoutStore.write(value) }
        viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val saved = withContext(Dispatchers.IO) { playlistLayoutStore.read() }
                if (generation == playlistLayoutGeneration) {
                    mutablePlaylistLayout.value = saved
                    message(R.string.brink_msg_playlist_order_couldn_t_be_saved_try_aga_0ff267)
                }
            }
        }
    }

    fun movePlaylistEpisode(playlistId: String, episodeId: String, direction: Int) {
        mutableState.update { s -> s.copy(playlists = s.playlists.map { p ->
            if (p.id != playlistId) p else {
                val ids = p.episodeIds.toMutableList(); val from = ids.indexOf(episodeId); val to = from + direction
                if (from >= 0 && to in ids.indices) { ids.add(to, ids.removeAt(from)); p.copy(episodeIds = ids) } else p
            }
        }) }; persistPlaylists()
    }
    fun removeFromPlaylist(playlistId: String, episodeId: String) {
        mutableState.update { it.copy(playlists = it.playlists.map { p -> if (p.id == playlistId) p.copy(episodeIds = p.episodeIds - episodeId) else p }) }; persistPlaylists()
    }
    private fun persistPlaylists(removedColorKey: String? = null, addedColor: Pair<String, Int>? = null) {
        ++playlistEditGeneration
        val state = mutableState.value
        brinkCheck(!state.restoring && !state.loadFailed, R.string.brink_ui2_recover_before_change)
        val write = enqueueMutation {
            val rows = JSONArray().apply {
                state.playlists.forEach { playlist ->
                    put(JSONObject().put("id", playlist.id).put("name", playlist.name).put("episodes", JSONArray(playlist.episodeIds)))
                }
            }
            check(preferences.commitChanges { putString("playlists", rows.toString()) })
            if (removedColorKey != null) {
                librarySettingsStore.save(librarySettingsStore.snapshot().withPlaylistFolderColor(removedColorKey, null))
            }
            if (addedColor != null) {
                librarySettingsStore.save(librarySettingsStore.snapshot().withPlaylistFolderColor(addedColor.first, addedColor.second))
            }
        }
        if (removedColorKey != null || addedColor != null) viewModelScope.launch {
            try { write.awaitDurably() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The persistence writer reports the failure. */ }
            readLibrarySettings()
        }
    }
    internal fun backupDocument(): BrinkPreparedBackup {
        brinkCheck(!mutableState.value.loadFailed && !mutableState.value.restoring, R.string.brink_ui2_recover_before_export)
        return BrinkBackupSnapshot.persisted(getApplication())
    }
    fun exportBackup(uri: Uri) { work {
        brinkCheck(!mutableState.value.loadFailed && !mutableState.value.restoring, R.string.brink_ui2_recover_before_export)
        val prepared = BrinkBackupSnapshot.afterPendingWrites(getApplication(), trimCatalog = true)
        try {
            withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use(prepared::copyTo)
                    ?: brinkFail(R.string.brink_ui2_backup_file_unopened)
            }
            message(R.string.brink_msg_library_backup_exported_imported_audio_f_13b2fb)
        } finally { withContext(Dispatchers.IO + NonCancellable) { prepared.close() } }
    } }
    internal fun previewBackup(prepared: BrinkPreparedBackup, checkOwner: (() -> Unit)? = null) {
        brinkCheck(!mutableState.value.restoring, R.string.brink_ui2_wait_for_restore)
        ++backupPreviewGeneration
        if (pendingBackup !== prepared) releaseBackupPreviews()
        pendingBackup = prepared
        pendingBackupOwner = checkOwner
        mutableState.update { it.copy(pendingRestore = prepared.preview) }
    }
    fun cancelRestore() {
        ++backupPreviewGeneration
        releaseBackupPreviews()
        mutableState.update { it.copy(pendingRestore = null) }
    }
    private fun releaseBackupPreviews() {
        val files = listOfNotNull(pendingBackup, pendingIphoneBackup)
        pendingBackup = null
        pendingBackupOwner = null
        pendingIphoneBackup = null
        pendingIphoneImportReceipt = null
        for (file in files) BrinkPersistenceExecutor.submit { file.close() }
    }

    fun importIphoneBackup(uri: Uri) = prepareIphoneBackup { context, checkActive ->
        context.contentResolver.openInputStream(uri)?.use { input ->
            BrinkIphoneLibraryBackup.prepare(context, input, checkActive)
        } ?: brinkFail(R.string.brink_ui2_file_unopened)
    }

    /**
     * [automatic]: an Apple sign-in asked for this library, so it is merged without the confirmation dialog. It
     * still asks while something plays (importing pauses playback) or while another restore is waiting to be
     * confirmed. [recordImport] runs in the library transaction. A null from [prepare] skips quietly.
     */
    internal fun prepareIphoneBackup(
        checkOwner: (() -> Unit)? = null,
        automatic: Boolean = false,
        recordImport: (() -> Unit)? = null,
        prepare: (Context, () -> Unit) -> BrinkIphoneLibraryBackup?,
    ) {
        if (iphonePreviewJob?.isCompleted == false || mutableState.value.restoring) return
        val ticket = ++backupPreviewGeneration
        mutableState.update { it.copy(iphoneBackupPreparing = true) }
        iphonePreviewJob = work {
            val context = getApplication<Application>()
            val coroutine = currentCoroutineContext()
            var prepared: BrinkIphoneLibraryBackup? = null
            try {
                val ready = withContext(Dispatchers.IO) {
                    checkOwner?.invoke()
                    prepare(context) {
                        coroutine.ensureActive()
                        checkOwner?.invoke()
                    }.also { prepared = it }
                } ?: return@work
                if (ticket != backupPreviewGeneration) return@work
                checkOwner?.invoke()
                brinkCheck(!mutableState.value.restoring, R.string.brink_ui2_wait_for_restore)
                if (BrinkAppleImportPolicy.withoutAsking(automatic, controller?.isPlaying, mutableState.value.pendingRestore != null)) {
                    prepared = null
                    try {
                        restoreBackup(null, recovery = false, iphone = ready, checkOwner = checkOwner, recordImport = recordImport)
                    } finally {
                        withContext(Dispatchers.IO + NonCancellable) { ready.close() }
                    }
                    return@work
                }
                releaseBackupPreviews()
                pendingIphoneBackup = ready
                pendingIphoneImportReceipt = recordImport
                pendingBackupOwner = checkOwner
                mutableState.update { it.copy(pendingRestore = ready.preview) }
                prepared = null
            } finally {
                withContext(Dispatchers.IO + NonCancellable) { prepared?.close() }
                mutableState.update { it.copy(iphoneBackupPreparing = false) }
            }
        }
    }

    fun cancelIphoneBackupPreparation() {
        ++backupPreviewGeneration
        iphonePreviewJob?.cancel()
        mutableState.update { it.copy(iphoneBackupPreparing = false) }
    }

    fun requestPreviousLibrary() {
        cancelRestore()
        mutableState.update { it.copy(pendingRestore = RestorePreview(0, 0, 0, 0, 0, recovery = true)) }
    }
    /**
     * A reinstall or a new phone brings back the library file Android's backup carries (BrinkAndroidBackup), not the
     * database. A library that is still empty restores from it, as a fresh install restores a Drive backup, and the
     * shows' episode lists then reload from their feeds. A library that already has follows, likes or Up Next keeps its
     * data and the file is dropped.
     */
    private fun restoreAndroidBackup() {
        val app = getApplication<Application>()
        val file = BrinkAndroidBackup.restoredFile(app) ?: return
        val current = mutableState.value
        if (current.restoring || current.followed.isNotEmpty() || current.liked.isNotEmpty() || current.queue.isNotEmpty()) {
            BrinkPersistenceExecutor.submit { file.delete() }
            return
        }
        work {
            val coroutine = currentCoroutineContext()
            var prepared: BrinkPreparedBackup? = null
            var finished = false
            try {
                prepared = withContext(Dispatchers.IO) {
                    file.inputStream().use { BrinkPreparedBackup.fromInput(app, it) { coroutine.ensureActive() } }
                }
                restoreBackup(prepared, recovery = false, iphone = null)
                finished = true
                message(R.string.brink_msg_your_library_was_restored_from_your_andr_24d4fd)
            } finally {
                withContext(Dispatchers.IO + NonCancellable) {
                    prepared?.close()
                    // A file that fails to restore is dropped too, so a damaged one cannot fail every launch.
                    if (finished || coroutine.isActive) file.delete()
                }
            }
        }
    }
    fun confirmRestore() {
        val preview = mutableState.value.pendingRestore ?: return
        val document = pendingBackup
        val checkOwner = pendingBackupOwner
        val iphone = pendingIphoneBackup
        val recordImport = pendingIphoneImportReceipt
        pendingBackup = null
        pendingBackupOwner = null
        pendingIphoneBackup = null
        pendingIphoneImportReceipt = null
        ++backupPreviewGeneration
        mutableState.update { it.copy(pendingRestore = null) }
        work {
            try {
                restoreBackup(document, recovery = preview.recovery, iphone = iphone, checkOwner = checkOwner, recordImport = recordImport)
            } finally {
                withContext(Dispatchers.IO + NonCancellable) {
                    document?.close()
                    iphone?.close()
                }
            }
        }
    }
    internal val canCheckCloud: Boolean get() = mutableState.value.let { it.loaded && !it.loadFailed }
    internal val canApplyCloud: Boolean get() = mutableState.value.let {
        canCheckCloud && !it.restoring && it.pendingRestore == null && !it.bulkWorking && controller?.playWhenReady == false
    }
    internal suspend fun canAutomaticallyRecover(allowCompletedOnboarding: Boolean = false): Boolean {
        val state = mutableState.value
        if (state.followed.isNotEmpty() || state.liked.isNotEmpty() || state.playlists.isNotEmpty() ||
            state.bookmarks.isNotEmpty() || state.queue.isNotEmpty() || state.folders.isNotEmpty() ||
            state.smartPlaylists.isNotEmpty() || state.shows.any { it.id == "local-files" }) return false
        return withContext(Dispatchers.IO) {
            val extras = BrinkStorage.preferences(getApplication(), "brink-extras")
            val progress = progressStore.snapshot()
            (allowCompletedOnboarding || !extras.getBoolean("onboardingComplete", false)) &&
                progress.resumes.isEmpty() && progress.completed.isEmpty() &&
                (!allowCompletedOnboarding || progress.history.isEmpty()) &&
                extras.getString("savedArticles", "[]") == "[]"
        }
    }

    internal suspend fun refreshLinkedLibrary() {
        if (canCheckCloud && !mutableState.value.restoring) {
            readPreferences(force = true)
        }
    }

    /** A linked queue changes only the pending tail and leaves the selected item and playhead alone. */
    internal suspend fun applyLinkedQueue(expected: List<String>, shared: List<String>): Boolean {
        if (!canApplyCloud) return false
        val player = controller ?: return false
        val epoch = BrinkStorage.restoreEpoch()
        val intent = playIntentGeneration
        val before = BrinkPersistenceExecutor.submit { playbackStore.snapshot() }.awaitDurably()
        val deviceOnly = withContext(Dispatchers.IO) {
            before.queue.filter { BrinkLinkedLibrary.localOnlyEpisode(getApplication(), it) }
        }
        val target = BrinkLinkedLibrary.queueTarget(expected, shared, before, deviceOnly)
        if (before.queue == target) return true
        val episodes = readEpisodePreviews(target)
        if (episodes.map(Episode::id) != target) return false
        if (controller !== player || epoch != BrinkStorage.restoreEpoch() || intent != playIntentGeneration || !canApplyCloud) return false
        if (player.currentMediaItem == null) {
            val applied = BrinkPersistenceExecutor.submit {
                BrinkStorage.transaction(getApplication()) {
                    val latest = playbackStore.snapshot()
                    if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring ||
                        latest.currentId != null || latest.queue != before.queue) return@transaction false
                    playbackStore.detachedQueue(target)
                    true
                }
            }.awaitDurably()
            if (applied) refreshDetachedQueue()
            return applied
        }
        val start = player.currentMediaItemIndex + 1
        val pending = (start until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (pending != before.queue || player.currentMediaItem?.mediaId != before.currentId) return false
        player.replaceMediaItems(start, player.mediaItemCount, episodes.map(::mediaItem))
        // The playback service owns active timeline persistence. Retain the linked
        // projection until the service's committed queue confirms the replacement.
        return withTimeoutOrNull(3_000) {
            while (true) {
                if (epoch != BrinkStorage.restoreEpoch() || intent != playIntentGeneration) return@withTimeoutOrNull false
                val saved = BrinkPersistenceExecutor.submit { playbackStore.snapshot() }.awaitDurably()
                if (saved.queue == target) return@withTimeoutOrNull true
                delay(50)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } ?: false
    }

    /** A cloud transfer is already holding the account/restore lock. */
    /**
     * [saveRecovery] keeps a copy of the whole library first. Google sync asks for it only when it first joins this
     * library to an account: a routine sync merges from a known baseline, and copying every catalog row on each one
     * would rewrite hundreds of megabytes on a large library.
     */
    internal suspend fun applyCloudVersion(prepared: BrinkPreparedBackup, revision: Long, saveRecovery: Boolean,
        refillFeeds: Boolean, onCommit: () -> Unit) {
        brinkCheck(canApplyCloud, R.string.brink_ui2_pause_for_google)
        restoreBackupLocked(prepared, recovery = false, iphone = null, expectedRevision = revision, onCommit = onCommit,
            saveRecovery = saveRecovery, refillFeeds = refillFeeds)
    }

    private suspend fun restoreBackup(
        prepared: BrinkPreparedBackup?,
        recovery: Boolean,
        iphone: BrinkIphoneLibraryBackup?,
        checkOwner: (() -> Unit)? = null,
        recordImport: (() -> Unit)? = null,
    ) = BrinkDriveBackup.mutex.withLock {
        checkOwner?.invoke()
        restoreBackupLocked(prepared, recovery, iphone, checkIphoneOwner = checkOwner, recordIphoneImport = recordImport)
    }

    private suspend fun restoreBackupLocked(
        prepared: BrinkPreparedBackup?,
        recovery: Boolean,
        iphone: BrinkIphoneLibraryBackup?,
        expectedRevision: Long? = null,
        onCommit: (() -> Unit)? = null,
        checkIphoneOwner: (() -> Unit)? = null,
        recordIphoneImport: (() -> Unit)? = null,
        saveRecovery: Boolean = true,
        refillFeeds: Boolean = iphone == null && expectedRevision == null && !recovery,
    ) {
        val followedBefore = mutableState.value.followed
        bulkJob?.cancel()
        ++collectionEditGeneration
        mutableState.update { it.copy(restoring = true) }
        // Drive backups and file exports carry only the episodes the listener acted on; feeds supply the rest.
        var refreshFeeds = false
        try {
            ++playIntentGeneration; pendingPlayJob?.cancel(); pendingPlayJob = null
            val currentJob = currentCoroutineContext()[Job]
            libraryJobs.toList().filter { it != currentJob }.forEach { it.cancelAndJoin() }
            transcriptGate.advance(); chapterGate.advance()
            stopSearch(); searchJob?.cancelAndJoin(); transcriptJob?.cancelAndJoin(); chapterJob?.cancelAndJoin(); repository.clearDirectoryCache(); searchAnswers.clear(); refreshedShows.clear(); homeChecks.clear(); closeShowExcept()
            BrinkPersistenceExecutor.submit { Unit }.awaitDurably()
            catalogMutex.withLock {
                if (!recovery && iphone == null) withContext(Dispatchers.IO) {
                    requireNotNull(prepared).verify()
                    if (expectedRevision != null) brinkCheck(BrinkStorage.googleSyncState(getApplication()).revision == expectedRevision,
                        R.string.brink_ui2_google_sync_changed)
                }
                if (iphone != null) {
                    checkIphoneOwner?.invoke()
                    brinkCheck(mutableState.value.loaded && !mutableState.value.loadFailed, R.string.brink_ui2_recover_before_iphone)
                }
                mutableState.update { it.copy(restoring = true) }
                BrinkStorage.restoring = true
                BrinkPlayerWidgets.restoring(getApplication(), true)
                try {
                    val player = controller ?: brinkFail(R.string.brink_ui2_wait_for_playback_restore)
                    val currentPosition = if (iphone != null) player.currentMediaItem?.mediaId?.let { id ->
                        id to player.currentPosition.coerceAtLeast(0L)
                    } else null
                    player.pause(); player.clearMediaItems()
                    withTimeout(3000) { while (player.currentMediaItem != null) delay(25) }
                    withContext(Dispatchers.IO + NonCancellable) {
                        if (iphone == null && expectedRevision == null) BrinkDownloadRepair.invalidateForReplacement(getApplication())
                        if (iphone != null) BrinkStorage.transaction(getApplication()) {
                            checkIphoneOwner?.invoke()
                            currentPosition?.let { (id, position) -> playbackStore.savePosition(id, position) }
                            iphone.merge(getApplication())
                            recordIphoneImport?.invoke()
                            checkIphoneOwner?.invoke()
                        } else if (recovery) {
                            // recoverPreviousLibrary owns its transaction; the outer gate remains active.
                            BrinkStorage.recoverPreviousLibrary(getApplication()) {
                                repository.cachedHeaders(); progressStore.snapshot(); playbackStore.snapshot()
                                BrinkQueueHistoryStore.clearForReplacement(getApplication())
                                BrinkAutoQueueStore.clearForReplacement(getApplication())
                            }
                        } else BrinkStorage.transaction(getApplication()) {
                            if (expectedRevision != null) brinkCheck(BrinkStorage.googleSyncState(getApplication()).revision == expectedRevision,
                                R.string.brink_ui2_google_sync_changed)
                            val backup = requireNotNull(prepared)
                            val localFiles = if (expectedRevision == null) null else BrinkLocalAudioRestore.capture(getApplication(), backup)
                            val document = localFiles?.apply(backup.metadata) ?: backup.metadata
                            if (saveRecovery) BrinkStorage.saveRecoveryPoint(getApplication())
                            backup.replaceCatalog(getApplication())
                            // Restored files and Drive versions carry a trimmed catalog, so every feed must be read in
                            // full again. A Google sync document carries every row and replaceCatalog keeps this phone's
                            // saved notes, so its validators stay valid and the next refresh stays conditional.
                            if (refillFeeds) repository.clearFullFeedValidators()
                            progressStore.restore(document.getJSONObject("progress"))
                            fun ids(key: String): Set<String> = document.getJSONArray(key).let { rows -> List(rows.length()) { rows.getString(it) }.toSet() }
                            val bookmarkRows = bookmarkFolderStore.replace(document)
                            check(preferences.commitChanges { putStringSet("liked", ids("liked")).putStringSet("followed", ids("followed"))
                                .putString("bookmarks", bookmarkRows.toString()).putLong("bookmarksRevision", bookmarksStore.revision() + 1).putString("playlists", document.getJSONArray("playlists").toString())
                                .putBoolean("haptics", document.optBoolean("haptics", true)).putBoolean("dynamicColor", document.optBoolean("dynamicColor", false))
                                .putBoolean("skipSilence", document.optBoolean("skipSilence", false)).putBoolean("volumeBoost", document.optBoolean("volumeBoost", false))
                                .putFloat("speed", document.optDouble("speed", 1.0).toFloat()).remove("sleepUntil").remove("sleepTimer") })
                            archiveStore.restore(document.optJSONObject("archive") ?: JSONObject())
                            BrinkDownloadAutomation.saveSettings(getApplication(), document.optJSONObject("downloadAutomation")?.let(BrinkDownloadAutomationCodec::decode) ?: BrinkDownloadAutomationSettings())
                            playbackSettingsStore.save(BrinkPlaybackSettingsBackupCodec.fromDocument(document))
                            librarySettingsStore.save(document.optJSONObject("librarySettings")?.let { settings ->
                                BrinkLibrarySettingsCodec.decode(settings) { id -> BrinkCatalogStore.containsShow(getApplication(), id) }
                            } ?: BrinkLibrarySettings())
                            if (expectedRevision == null) BrinkQueueHistoryStore.clearForReplacement(getApplication())
                            document.optJSONObject("sleepSettings")?.let { BrinkSleepStore.saveSettings(getApplication(), BrinkSleepStore.decodeSettings(it)) }
                            document.optJSONObject("listeningStats")?.let { BrinkListeningStatsStore.write(getApplication(), BrinkListeningStatsCodec.decode(it)) }
                            BrinkShowDisplayStore.restore(getApplication(), document.optJSONObject("showDisplay"))
                            BrinkAutoQueueStore.restoreRules(getApplication(), document.optJSONObject("autoQueue") ?: BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules()))
                            showPreferencesStore.restore(document.optJSONObject("showPreferences") ?: JSONObject())
                            collectionsStore.save(BrinkCollectionsStore.decode(document))
                            downloadStore.setMetered(document.optBoolean("meteredDownloads", true))
                            // A sync version keeps each field's newest edit time; restoring a file or an older Drive
                            // version on purpose is an edit made now.
                            if (expectedRevision != null) BrinkStorage.replaceSyncEditTimes(getApplication(), document.optJSONObject(BrinkSyncEditTimes.FIELD))
                            BrinkExtrasBackup.restore(getApplication(), document.optJSONObject("extras") ?: JSONObject())
                            val queue = document.getJSONArray("queue").let { rows -> List(rows.length()) { rows.getString(it) } }
                            val playback = document.optJSONObject("playback")?.let(PlaybackSnapshot::decode) ?: run {
                                val progress = progressStore.snapshot()
                                val current = progress.history.firstOrNull { it.episodeId !in progress.completed && BrinkCatalogStore.containsEpisode(getApplication(), it.episodeId, excludeLocalFiles = false) }
                                PlaybackSnapshot(current?.episodeId, queue.filter { it != current?.episodeId }, current?.positionMs ?: 0)
                            }
                            playbackStore.save(playback)
                            // Replaced, never merged, so a restored played row can't appear twice in Earlier.
                            BrinkKeptPlayed.restore(getApplication(), document.optJSONArray(BrinkKeptPlayed.FIELD), replace = expectedRevision == null) {
                                BrinkCatalogStore.containsEpisode(getApplication(), it, excludeLocalFiles = false)
                            }
                            onCommit?.invoke()
                        }
                    }
                    message(when {
                        onCommit != null -> BrinkNotice.text(R.string.brink_msg_google_library_restored_4c75c3)
                        iphone != null -> iphone.preview.let {
                            BrinkNotice.text(R.string.brink_msg_iphone_library_imported_and_c4c60b, BrinkNotice.Plural(R.plurals.brink_msg_shows_6d8dbb, it.shows),
                                BrinkNotice.Plural(R.plurals.brink_msg_playlists_35311e, it.playlists), BrinkNotice.Plural(R.plurals.brink_msg_bookmarks_03c6f2, it.bookmarks))
                        }
                        recovery -> BrinkNotice.text(R.string.brink_msg_previous_library_recovered_7004fb)
                        else -> BrinkNotice.text(R.string.brink_msg_backup_restored_your_previous_library_ca_1a3bbd)
                    })
                    refreshFeeds = refillFeeds
                    if (refreshFeeds) withContext(Dispatchers.IO) { check(preferences.commitChanges { putBoolean(REFILL_FEEDS_KEY, true) }) }
                } finally {
                    // Both commit and rollback rebuild a paused timeline from the committed generation.
                    // This also runs if the screen disappears while a restore is in progress.
                    withContext(NonCancellable) {
                        try {
                            val (shows, catalogVersion) = withContext(Dispatchers.IO) { readCatalogHeaders() }
                            val hasRecovery = withContext(Dispatchers.IO) { BrinkStorage.hasRecoveryPoint(getApplication()) }
                            librarySettingsEdits++; readLibrarySettings()
                            mutableState.update { it.copy(shows = shows, catalogVersion = catalogVersion, loaded = true, loadFailed = false, current = null,
                                transcript = emptyList(), transcriptEpisodeId = null, chapters = emptyList(), chaptersEpisodeId = null,
                                transcriptLoading = false, chaptersLoading = false, refreshing = false, loadingShows = emptySet(), showLoadErrors = emptyMap(), playbackError = null,
                                searchResults = emptyList(), searchShows = emptyList(), searchQuery = "", searchError = null, discoveries = emptyList(), discoveryShows = emptyList(), discoveryError = null, searching = false, discovering = false,
                                hasRecovery = hasRecovery) }
                            readPreferences(force = true); lastProgressRevision = -1; pendingProgressWrites.clear(); ++progressIntentGeneration; readProgress(force = true); lastArchiveRevision = -1; pollDownloads()
                            controller?.setPlaybackSpeed(preferences.getFloat("speed", 1f))
                            playerRestored = false; restorePlayer()
                        } catch (_: Exception) {
                            mutableState.update { it.copy(loadFailed = true, notice = BrinkNotice.text(R.string.brink_ui2_library_kept)) }
                        } finally {
                            BrinkStorage.restoring = false
                            BrinkShowPreferencesEvents.restoreCompleted(); BrinkLauncherShortcuts.refresh(getApplication()); BrinkPlayerWidgets.restoring(getApplication(), false)
                            mutableState.update { it.copy(restoring = false) }
                        }
                        syncPlayer()
                    }
                }
            }
        } finally {
            if (!BrinkStorage.restoring) mutableState.update { it.copy(restoring = false) }
        }
        if (refreshFeeds) refreshLibrary(announce = false)
        // A merged sync version can follow a feed twice again: another phone followed it under a new spelling, or the
        // zero-followed guard kept both phones' copies. Fold it now rather than at the next launch. It can also carry
        // another phone's merge, which leaves this phone's own state on the copy it dropped.
        mergeDuplicateFollows(followedBefore.takeIf { expectedRevision != null })
    }
    fun importDocument(uri: Uri) {
        val ticket = ++backupPreviewGeneration
        work {
            val coroutine = currentCoroutineContext()
            var incomingFile: File? = null
            try {
            val incoming = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                    BrinkImportFiles.copy(getApplication(), it) { coroutine.ensureActive() }
                } ?: brinkFail(R.string.brink_ui2_file_unopened)
            }.also { incomingFile = it }
                if (withContext(Dispatchers.IO) { BrinkImportFiles.isJson(incoming) }) {
                    var prepared: BrinkPreparedBackup? = null
                    try {
                        val ready = withContext(Dispatchers.IO) {
                            incoming.inputStream().use { BrinkPreparedBackup.fromInput(getApplication(), it) { coroutine.ensureActive() } }.also { prepared = it }
                        }
                        if (ticket != backupPreviewGeneration) { withContext(Dispatchers.IO) { ready.close() }; return@work }
                        previewBackup(ready)
                        prepared = null // ownership moved to the confirmation preview
                    } finally { withContext(Dispatchers.IO + NonCancellable) { prepared?.close() } }
                } else {
                    val feeds = withContext(Dispatchers.IO) { BrinkImportFiles.readOpml(incoming, checkActive = { coroutine.ensureActive() }) }
                    brinkRequire(feeds.urls.isNotEmpty() || feeds.skipped.total > 0, R.string.brink_ui2_opml_no_feeds)
                    followFeeds(feeds.urls, feeds.skipped)
                }
            } finally { withContext(Dispatchers.IO + NonCancellable) { incomingFile?.delete() } }
        }
    }
    private var subscriptionImportJob: Job? = null
    private var onboardingImportJob: Job? = null
    private val mutableOnboardingImport = MutableStateFlow<BrinkOnboardingImport>(BrinkOnboardingImport.Idle)
    internal val onboardingImport = mutableOnboardingImport.asStateFlow()

    internal fun readOnboardingOpml(uri: Uri) = startOnboardingImport(BrinkOnboardingImport.Reading) {
        val context = getApplication<Application>()
        val titles = mutableMapOf<String, String>()
        val feeds = withContext(Dispatchers.IO) {
            val coroutine = currentCoroutineContext()
            val file = context.contentResolver.openInputStream(uri)?.use { input ->
                BrinkImportFiles.copy(context, input) { coroutine.ensureActive() }
            } ?: brinkFail(R.string.brink_ui2_file_unopened)
            try {
                BrinkImportFiles.readOpml(file, checkActive = { coroutine.ensureActive() }) { url, title ->
                    if (title.isNotEmpty()) titles[url] = title
                }
            } finally { file.delete() }
        }
        brinkRequire(feeds.urls.isNotEmpty() || feeds.skipped.total > 0, R.string.brink_ui2_opml_no_feeds)
        BrinkOnboardingImport.Review(feeds.urls, titles, feeds.skipped)
    }

    internal fun readOnboardingScreenshots(images: List<Uri>, language: BrinkOnboardingLanguage) = startOnboardingImport(BrinkOnboardingImport.ReadingScreenshots) {
        val context = getApplication<Application>()
        val result = BrinkOnboardingScreenshots.scan(context, images) { title ->
            // Only contact publishers for plausible title matches, not every OCR search hit.
            val hits = repository.search(title, emptyList(), language.storefront)
            val matches = BrinkOnboardingScreenshots.matches(title, hits).map { it.show }
            verifiedOnboardingShows(matches, language, BrinkOnboardingPolicy.ExpandedShelfSize)
        }
        if (result.matches.isEmpty()) brinkFail(
            if (result.unreadableImages == images.size) R.string.brink_onboarding_screenshot_read_failed
            else R.string.brink_onboarding_screenshot_no_matches,
        )
        BrinkOnboardingImport.ReviewScreenshots(result)
    }

    internal fun saveOnboardingFollows(urls: List<String>, kind: BrinkOnboardingImportKind) {
        val skipped = (mutableOnboardingImport.value as? BrinkOnboardingImport.Review)?.skipped
            ?.takeIf { kind == BrinkOnboardingImportKind.Opml } ?: BrinkOpmlSkips()
        startOnboardingImport(BrinkOnboardingImport.Applying(kind)) {
            val current = mutableState.value
            brinkCheck(current.loaded && !current.restoring && !current.loadFailed, R.string.brink_ui2_library_not_ready)
            BrinkOnboardingImport.Done(kind, followFeeds(urls, skipped))
        }
    }

    private fun startOnboardingImport(stage: BrinkOnboardingImport, action: suspend () -> BrinkOnboardingImport) {
        if (onboardingImportJob?.isCompleted == false) return
        mutableOnboardingImport.value = stage
        onboardingImportJob = work {
            mutableOnboardingImport.value = try {
                action()
            } catch (cancelled: CancellationException) {
                mutableOnboardingImport.value = BrinkOnboardingImport.Idle
                throw cancelled
            } catch (failure: Exception) {
                BrinkOnboardingImport.Failed(null, failure.brinkNotice())
            }
        }
    }

    internal fun cancelOnboardingImport() {
        if (onboardingImportJob?.isCompleted == false) onboardingImportJob?.cancel()
        else mutableOnboardingImport.value = BrinkOnboardingImport.Idle
    }

    internal suspend fun onboardingTopicShows(topic: BrinkOnboardingTopic, language: BrinkOnboardingLanguage,
        expanded: Boolean = false, preview: Boolean = false): List<Show> {
        val limit = when {
            preview -> 3
            expanded -> BrinkOnboardingPolicy.ExpandedShelfSize
            else -> BrinkOnboardingPolicy.ShelfSize
        }
        return verifiedOnboardingShows(repository.onboardingChart(topic, language, expanded), language, limit)
    }

    internal suspend fun onboardingWelcomeShows(language: BrinkOnboardingLanguage): List<Show> {
        val shows = if (language.code == "en") repository.podcastChart(language.storefront, null).map(BrinkRankedShow::show)
            else repository.search("${language.searchName} podcasts", emptyList(), language.storefront)
        return verifiedOnboardingShows(shows, language, BrinkWelcomeCollagePolicy.coverCount(false))
    }

    internal suspend fun searchOnboardingShows(query: String, language: BrinkOnboardingLanguage): List<Show> =
        verifiedOnboardingShows(repository.search(query, emptyList(), language.storefront), language, BrinkOnboardingPolicy.ExpandedShelfSize)

    private suspend fun verifiedOnboardingShows(shows: List<Show>, language: BrinkOnboardingLanguage, limit: Int): List<Show> =
        withContext(Dispatchers.Default) {
            val candidates = BrinkOnboardingPolicy.candidates(shows.asSequence().mapNotNull { show ->
                runCatching { show.copy(feedUrl = repository.normalizedFeedUrl(show.feedUrl)) }.getOrNull()
            }, limit + 4)
            repository.verifiedOnboardingShows(candidates, language.code, limit)
        }

    internal suspend fun onboardingFollowedFeeds(): Set<String> = withContext(Dispatchers.Default) {
        val snapshot = mutableState.value
        snapshot.shows.asSequence().filter { it.id in snapshot.followed }.mapNotNull { show ->
            runCatching { repository.normalizedFeedUrl(show.feedUrl) }.getOrNull()
        }.toSet()
    }

    fun cancelSubscriptionImport() { subscriptionImportJob?.cancel() }
    private suspend fun followFeeds(urls: List<String>, skipped: BrinkOpmlSkips = BrinkOpmlSkips()): BrinkSubscriptionImportProgress {
        val total = urls.size + skipped.total
        require(total in 1..10_000)
        val task = currentCoroutineContext()[Job]
        brinkCheck(subscriptionImportJob?.isActive != true, R.string.brink_ui2_import_running)
        subscriptionImportJob = task
        val epoch = BrinkStorage.restoreEpoch()
        var progress = BrinkSubscriptionImportProgress(total = total, processed = skipped.total, running = true,
            duplicates = skipped.duplicates, invalid = skipped.invalid)
        mutableState.update { it.copy(subscriptionImport = progress) }
        try {
            // URL → ID only. Do not scan/normalize every saved show on the main thread per feed. Keyed by feed
            // identity with a followed copy winning: the exact-URL map kept whichever copy came last, so a feed saved
            // twice could be followed again under its unfollowed ID.
            val knownByFeed = withContext(Dispatchers.Default) {
                BrinkFeedIdentity.ids(mutableState.value.shows, mutableState.value.followed)
            }
            // Feeds are fetched several at a time and follows are saved in small batches, in the file's order. One
            // feed at a time, each follow rewriting the whole follow list, a 500-show file took over 20 minutes.
            // A batch commits before more than ~2 s of fetched shows can be lost to process death, and
            // reimporting skips feeds already followed.
            val pending = LinkedHashSet<String>()
            var savedAt = android.os.SystemClock.elapsedRealtime()
            suspend fun savePending() {
                if (pending.isEmpty()) return
                val ids = pending.toList(); pending.clear()
                withContext(NonCancellable) {
                    readBackgroundCatalogUpdates()
                    val newFollows = ids.filterNot(mutableState.value.followed::contains)
                    if (newFollows.isNotEmpty()) check(followMany(newFollows).awaitDurably() != null)
                    progress = progress.copy(added = progress.added + newFollows.size,
                        alreadyFollowed = progress.alreadyFollowed + ids.size - newFollows.size)
                    mutableState.update { it.copy(subscriptionImport = progress) }
                }
                savedAt = android.os.SystemClock.elapsedRealtime()
            }
            val claimed = HashSet<String>()
            try {
                forEachOrderedBounded(urls, brinkFeedParallelism(getApplication()), map = { url ->
                    currentCoroutineContext().ensureActive()
                    try {
                        val feed = repository.normalizedFeedUrl(url)
                        val oldId = BrinkFeedIdentity.key(feed)?.let(knownByFeed::get)
                        when {
                            !claimed.add(BrinkFeedIdentity.key(feed) ?: feed) -> BrinkFeedImport.Duplicate
                            oldId != null && oldId in mutableState.value.followed -> BrinkFeedImport.AlreadyFollowed
                            else -> BrinkFeedImport.Fetched((oldId?.let { id -> mutableState.value.shows.firstOrNull { it.id == id } }
                                ?: repository.addFeed(feed, refreshExisting = false)).id)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { BrinkFeedImport.Unavailable }
                }) { result ->
                    brinkCheck(epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring, R.string.brink_ui2_import_library_changed)
                    progress = when (result) {
                        BrinkFeedImport.AlreadyFollowed -> progress.copy(processed = progress.processed + 1, alreadyFollowed = progress.alreadyFollowed + 1)
                        BrinkFeedImport.Unavailable -> progress.copy(processed = progress.processed + 1, failed = progress.failed + 1)
                        BrinkFeedImport.Duplicate -> progress.copy(processed = progress.processed + 1, duplicates = progress.duplicates + 1)
                        is BrinkFeedImport.Fetched -> if (pending.add(result.showId)) progress.copy(processed = progress.processed + 1)
                            else progress.copy(processed = progress.processed + 1, duplicates = progress.duplicates + 1)
                    }
                    mutableState.update { it.copy(subscriptionImport = progress) }
                    if (pending.size >= 16 || android.os.SystemClock.elapsedRealtime() - savedAt >= 2_000) savePending()
                }
            } finally {
                // A cancelled import keeps the shows it already fetched.
                if (epoch == BrinkStorage.restoreEpoch() && !mutableState.value.restoring) savePending()
            }
            message(BrinkNotice.plural(R.plurals.brink_msg_followed_podcasts_f6c5a5, progress.added) + BrinkNotice.plural(R.plurals.brink_msg_already_followed_96bea3, progress.alreadyFollowed) +
                BrinkNotice.plural(R.plurals.brink_msg_unavailable_4680f3, progress.failed).takeIf { progress.failed > 0 } +
                BrinkNotice.text(R.string.brink_opml_duplicates_skipped, progress.duplicates).takeIf { progress.duplicates > 0 } +
                BrinkNotice.text(R.string.brink_opml_invalid_skipped, progress.invalid).takeIf { progress.invalid > 0 })
        } finally {
            if (subscriptionImportJob === task) subscriptionImportJob = null
            if (epoch == BrinkStorage.restoreEpoch()) mutableState.update { it.copy(subscriptionImport = progress.copy(running = false)) }
        }
        return progress.copy(running = false)
    }
    internal fun importSubscriptionList(urls: List<String>, skipped: BrinkOpmlSkips = BrinkOpmlSkips()) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        require(urls.size in 1..10_000 && urls.distinct().size == urls.size)
        work { followFeeds(urls, skipped) }
    }
    /**
     * Follow All from a "Share shows" link: the batch import path, then optionally a new folder of the link's shows
     * that are followed now (a folder of unfollowed shows would render empty).
     */
    internal fun followSharedShowList(feeds: List<String>, folderName: String?, members: List<String>) {
        if (!mutableState.value.loaded || mutableState.value.restoring || mutableState.value.loadFailed) return
        work {
            val distinct = feeds.distinct().take(BrinkShowListLink.MAX_SHOWS)
            if (distinct.isNotEmpty()) followFeeds(distinct)
            if (folderName == null) return@work
            val snapshot = mutableState.value
            val ids = members.mapNotNull { feed ->
                BrinkFeedIdentity.find(snapshot.shows, feed, snapshot.followed)?.id?.takeIf { it in snapshot.followed }
            }.distinct()
            if (ids.isEmpty() || !saveFolder(null, folderName.take(BrinkShowListLink.MAX_TITLE_LENGTH), ids))
                message(R.string.brink_p15_list_folder_failed)
        }
    }
    fun importOpmlUrl(url: String) { work {
        val feeds = repository.opmlFeeds(url)
        brinkRequire(feeds.urls.isNotEmpty() || feeds.skipped.total > 0, R.string.brink_ui2_link_no_feeds)
        followFeeds(feeds.urls, feeds.skipped)
    } }
    /** Replace the imported-files show; removes it when the last file goes. Same lock and save path as mergeShows. */
    private suspend fun replaceLocalFiles(onCommitted: () -> Unit = {}, transform: (List<Episode>) -> List<Episode>) {
        catalogMutex.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                brinkCheck(!mutableState.value.loadFailed && !mutableState.value.restoring, R.string.brink_ui2_recover_before_files)
                val app = getApplication<Application>()
                val current = BrinkCatalogStore.show(app, "local-files") ?: return@withContext
                val before = current.episodes.associateBy { it.id }
                val episodes = transform(current.episodes).map { row ->
                    if (row == before[row.id]) row else BrinkCatalogStore.episode(app, row.id)?.copy(
                        title = row.title, artworkUrl = row.artworkUrl) ?: row
                }
                BrinkCatalogStore.upsertShow(app, current.copy(episodes = episodes), retainOlder = false)
                onCommitted()
                publishCatalogHeaders()
            }
        }
    }
    fun renameFile(id: String, title: String) { val name = title.trim().take(200); if (name.isEmpty()) return
        work { replaceLocalFiles { episodes -> episodes.map { if (it.id == id) it.copy(title = name) else it } }; message(R.string.brink_msg_file_renamed_1610cf) } }
    /** Custom file artwork is copied into Brink's private storage (≤ 5 MB) and never read from the picker again. */
    fun setFileArtwork(id: String, uri: Uri) { work {
        val context = getApplication<Application>()
        val folder = File(context.filesDir, "artwork")
        val epoch = BrinkStorage.restoreEpoch()
        var staged: File? = null
        var committed = false
        try {
            val target = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BrinkLocalArtwork.stage(folder, input) { ensureActive() }.also { staged = it }
                } ?: brinkFail(R.string.brink_ui2_image_unopened)
            }
            val art = Uri.fromFile(target).toString()
            var previous: File? = null
            replaceLocalFiles(onCommitted = {
                committed = true
                previous?.delete()
            }) { episodes ->
                brinkCheck(epoch == BrinkStorage.restoreEpoch(), R.string.brink_ui2_image_library_changed)
                val row = episodes.firstOrNull { it.id == id } ?: brinkFail(R.string.brink_ui2_file_unavailable)
                if (episodes.none { it.id != id && it.artworkUrl == row.artworkUrl }) {
                    previous = BrinkLocalFileCleanup.ownedFile(folder, row.artworkUrl)
                }
                episodes.map { if (it.id == id) it.copy(artworkUrl = art) else it }
            }
            brinkCheck(committed, R.string.brink_ui2_file_unavailable)
            message(R.string.brink_msg_artwork_updated_42b4cb)
        } finally {
            if (!committed) withContext(Dispatchers.IO + NonCancellable) { staged?.delete() }
        }
    } }
    /** Deletes imported files that are not playing; queued copies leave Up Next first. Only Brink's private audio is removed. */
    fun deleteFiles(ids: List<String>, quiet: Boolean = false) {
        val player = controller
        val current = player?.currentMediaItem?.mediaId
        val chosen = ids.filter { it != current }.toSet()
        if (chosen.isEmpty()) return
        chosen.forEach { if (it in mutableState.value.queue) removeQueued(it) }
        work {
            val context = getApplication<Application>()
            val private = File(context.filesDir, "audio").canonicalFile
            val episodes = readEpisodePreviews(chosen).filter { it.showId == "local-files" }
            withContext(Dispatchers.IO) { episodes.forEach { episode ->
                runCatching { episode.audio.toUri().path?.let(::File)?.canonicalFile?.takeIf { it.parentFile == private }?.delete() }
                runCatching { episode.artworkUrl.toUri().path?.let(::File)?.canonicalFile?.takeIf { it.parentFile == File(context.filesDir, "artwork").canonicalFile }?.delete() }
            } }
            replaceLocalFiles { all -> all.filterNot { it.id in chosen } }
            forgetDeletedFiles(episodes.mapTo(HashSet()) { it.id })
            if (!quiet) message(if (chosen.size == 1) BrinkNotice.text(R.string.brink_msg_file_deleted_80bb63) else BrinkNotice.plural(R.plurals.brink_msg_files_deleted_7011d7, chosen.size))
        }
    }
    /**
     * A deleted imported file stayed in playlists ("5 episodes" over four rows, and the missing one could not be
     * removed), likes, bookmarks and History, inflating their counts.
     */
    private suspend fun forgetDeletedFiles(ids: Set<String>) {
        if (ids.isEmpty()) return
        val state = mutableState.value
        if (state.liked.any(ids::contains)) updateLiked(ids, liked = false)
        if (state.playlists.any { playlist -> playlist.episodeIds.any(ids::contains) }) {
            mutableState.update { it.copy(playlists = it.playlists.map { playlist -> playlist.copy(episodeIds = playlist.episodeIds - ids) }) }
            persistPlaylists()
        }
        enqueueMutation { bookmarksStore.removeEpisodes(ids) }.awaitDurably()
        enqueueProgress { progressStore.forget(ids) }.awaitDurably()
        readBookmarks(); readProgress()
    }
    fun importAudio(uri: Uri) { work {
        val context = getApplication<Application>()
        val id = java.util.UUID.randomUUID().toString()
        val target = File(context.filesDir, "audio/$id.audio")
        var committed = false
        try {
            val episode = withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val title = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: context.getString(R.string.brink_ui2_imported_audio_title)
                target.parentFile?.mkdirs()
                resolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: brinkFail(R.string.brink_ui2_audio_unopened)
                ensureActive()
                // Imported files have no publisher: their show and episode text is written once, in the language in use.
                Episode("file-$id", "local-files", title, context.getString(R.string.brink_ui2_files_show_title),
                    context.getString(R.string.brink_ui2_files_episode_description),
                    Uri.fromFile(target).toString(), BrinkDownloadDuration.seconds(target), context.getString(R.string.brink_ui2_files_episode_date),
                    R.drawable.brink_podcast_placeholder,
                    publishedAt = System.currentTimeMillis(), mimeType = BrinkMediaTypePolicy.normalize(resolver.getType(uri).orEmpty()))
            }
            val old = mutableState.value.shows.find { it.id == "local-files" }
            val show = old?.copy(episodes = listOf(episode)) ?: Show("local-files", context.getString(R.string.brink_ui2_files_show_title),
                context.getString(R.string.brink_ui2_files_show_publisher), context.getString(R.string.brink_ui_files_6ce6c5),
                context.getString(R.string.brink_ui2_files_show_description), R.drawable.brink_podcast_placeholder, listOf(episode))
            mergeShows(listOf(show), onCommitted = { committed = true })
            if (mutableState.value.librarySettings.addImportedFilesToQueue) enqueue(episode)
            message(R.string.brink_msg_audio_imported_d1d5e5)
        } finally {
            if (!committed) withContext(Dispatchers.IO + NonCancellable) { target.delete() }
        }
    } }

    override fun onCleared() { holdSpeed.onPlayerChanged(false); synchronized(autoQueueListenerLock) { autoQueueEventsClosed = true; autoQueueEvents?.unregisterOnSharedPreferenceChangeListener(autoQueueListener) }; releaseBackupPreviews(); clipPreview?.stop(); controller?.removeListener(listener); controllerFuture?.let(MediaController::releaseFuture) }
}

internal suspend fun com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult>.awaitPlayerMenu(): androidx.media3.session.SessionResult =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        addListener({
            if (continuation.isActive) {
                try { continuation.resumeWith(Result.success(get())) }
                catch (failure: Exception) { continuation.resumeWith(Result.failure(failure)) }
            }
        }, { it.run() })
        continuation.invokeOnCancellation { cancel(false) }
    }

internal data class BrinkStorageUsage(val downloads: Int, val downloadBytes: Long, val streamBytes: Long, val artworkBytes: Long, val freeBytes: Long)

data class BrinkYouTubePlayback(val episode: Episode, val videoId: String, val startMs: Long, val speed: Float)

data class BrinkStreamWarning(val episode: Episode, val positionMs: Long?, val source: BrinkAutoPlaySource?,
    internal val batchIds: List<String>? = null)

internal object BrinkStreamingPolicy {
    /** Only remote publisher audio streams; local files and downloads never warn. */
    fun warn(audio: String, metered: Boolean): Boolean = metered && (audio.startsWith("https://", true) || audio.startsWith("http://", true))
    fun metered(context: android.content.Context): Boolean = runCatching {
        context.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(false)
}

private const val DUPLICATE_TAG = "BrinkDuplicateFollow"
