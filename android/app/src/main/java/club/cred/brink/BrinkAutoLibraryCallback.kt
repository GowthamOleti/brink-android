package club.cred.brink

import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.*
import club.cred.brink.thirdparty.PocketCastsAutoBrowsePolicy as Policy
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One adapter for car/voice/widget cold starts; all player access and future publication is main. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class BrinkAutoLibraryCallback(
    private val context: Context,
    private val scope: CoroutineScope,
    private val restorePlan: (allowVideo: Boolean) -> CompletableFuture<PlaybackRestorePlan?>,
    private val intentVersion: () -> Long,
    private val closing: () -> Boolean,
    private val restoreQueueHistory: ((Bundle) -> ListenableFuture<SessionResult>)? = null,
    private val sortQueue: ((Bundle) -> ListenableFuture<SessionResult>)? = null,
    private val playerMenu: ((SessionCommand, Bundle) -> ListenableFuture<SessionResult>)? = null,
    private val mediaAction: ((BrinkMediaAction) -> ListenableFuture<SessionResult>)? = null,
    private val episodeCommand: ((Bundle) -> ListenableFuture<SessionResult>)? = null,
    private val wearSync: ((Bundle) -> ListenableFuture<SessionResult>)? = null,
    private val publisherAd: ((Bundle) -> ListenableFuture<SessionResult>)? = null,
) : MediaLibraryService.MediaLibrarySession.Callback {
    private val repository by lazy { BrinkAutoBrowseRepository(context) }
    @Volatile var generation: Long = 0
        private set
    private val subscriptions = linkedMapOf<MediaSession.ControllerInfo, MutableSet<String>>()
    private fun <T> background(action: () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val job = scope.launch {
            try { result.set(BrinkPersistenceExecutor.submit(action).awaitAuto()) }
            catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (failure: Exception) { result.setException(failure) }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }
    override fun onConnectAsync(session: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.ConnectionResult> =
        connectController(controller)

    // The Media3 legacy browser bridge can synchronously wait on main for
    // this future. Admit by identity/capability only, never through storage
    // or a coroutine that has to resume on that same looper.
    internal fun connectController(controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.ConnectionResult> {
        val own = controller.uid == android.os.Process.myUid()
        if (own) return Futures.immediateFuture(acceptedConnection(own = true))
        fun admission(): MediaSession.ConnectionResult =
            if (BrinkAutoControllerPolicy.allowed(context, controller)) acceptedConnection(own = false)
            else MediaSession.ConnectionResult.reject()
        if (controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION) {
            return Futures.immediateFuture(runCatching { admission() }.getOrElse { MediaSession.ConnectionResult.reject() })
        }
        return background { admission() }
    }
    private fun acceptedConnection(own: Boolean): MediaSession.ConnectionResult = MediaSession.ConnectionResult.accept(
            MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().apply {
                // Current-episode media actions for every accepted controller (notification, system UI, car).
                if (mediaAction != null) BrinkMediaActionCommands.all.forEach(::add)
                if (own) {
                    if (episodeCommand != null) add(BrinkEpisodeCommands.command)
                    if (wearSync != null) add(BrinkWearSyncCommands.command)
                    if (publisherAd != null) add(BrinkPublisherAdCommands.command)
                    if (restoreQueueHistory != null) add(BrinkQueueHistoryCommands.restore)
                    if (sortQueue != null) add(BrinkQueueSortCommands.sort)
                    if (playerMenu != null) { add(BrinkPlayerMenuCommands.open); add(BrinkPlayerMenuCommands.execute) }
                }
            }.build(), MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
    override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
        BrinkMediaActionCommands.parse(customCommand.customAction)?.let { action ->
            return mediaAction?.invoke(action) ?: Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        if (controller.uid != android.os.Process.myUid())
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
        return when (customCommand.customAction) {
            BrinkQueueHistoryCommands.RESTORE -> restoreQueueHistory?.invoke(args)
            BrinkQueueSortCommands.ACTION -> sortQueue?.invoke(args)
            BrinkPlayerMenuCommands.OPEN, BrinkPlayerMenuCommands.EXECUTE -> playerMenu?.invoke(customCommand, args)
            BrinkEpisodeCommands.ACTION -> episodeCommand?.invoke(args)
            BrinkWearSyncCommands.ACTION -> wearSync?.invoke(args)
            BrinkPublisherAdCommands.ACTION -> publisherAd?.invoke(args)
            else -> null
        } ?: Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
    }
    override fun onGetLibraryRoot(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
        val extras = Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 2)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
        }
        return Futures.immediateFuture(LibraryResult.ofItem(BrinkAutoBrowseRepository.rootItem(params?.isRecent == true),
            MediaLibraryService.LibraryParams.Builder().setExtras(extras).build()))
    }
    private fun <T : Any> library(action: () -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> = background {
        BrinkStorage.transaction(context) {
            if (BrinkStorage.restoring) LibraryResult.ofError<T>(SessionError.ERROR_INVALID_STATE)
            else try { action() } catch (_: IllegalArgumentException) { LibraryResult.ofError<T>(SessionError.ERROR_BAD_VALUE) }
            catch (_: Exception) { LibraryResult.ofError<T>(SessionError.ERROR_IO) }
        }
    }
    override fun onGetChildren(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        parentId: String, page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        library {
            val setup = if (parentId == BrinkAutoBrowseRepository.ROOT) BrinkCarSetup.error(context) else null
            if (setup != null) LibraryResult.ofError(setup)
            else LibraryResult.ofItemList(brinkBrowserPage(repository.children(parentId), page, pageSize), params)
        }
    override fun onGetItem(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = library {
        repository.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }
    override fun onSubscribe(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        parentId: String, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<Void>> {
        val parents = subscriptions.getOrPut(browser) { linkedSetOf() }
        if (parents.size >= 32 && parentId !in parents) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        parents.add(parentId)
        session.notifyChildrenChanged(browser, parentId, Int.MAX_VALUE, params)
        return Futures.immediateFuture(LibraryResult.ofVoid(params))
    }
    override fun onUnsubscribe(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        parentId: String): ListenableFuture<LibraryResult<Void>> {
        subscriptions[browser]?.let { parents ->
            parents.remove(parentId)
            if (parents.isEmpty()) subscriptions.remove(browser)
        }
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }
    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
        subscriptions.remove(controller)
    }
    fun notifyChanged(session: MediaLibraryService.MediaLibrarySession) {
        subscriptions.values.flatten().distinct().forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
    }
    override fun onSearch(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        query: String, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<Void>> {
        val result = SettableFuture.create<LibraryResult<Void>>()
        scope.launch {
            try {
                val rows = BrinkPersistenceExecutor.submit { repository.search(query) }.awaitAuto()
                session.notifySearchResultChanged(browser, query, rows.size, params)
                result.set(LibraryResult.ofVoid(params))
            } catch (_: Exception) { result.set(LibraryResult.ofError(SessionError.ERROR_IO)) }
        }
        return result
    }
    override fun onGetSearchResult(session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo,
        query: String, page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        library { LibraryResult.ofItemList(brinkBrowserPage(repository.search(query), page, pageSize), params) }
    private fun valid(epoch: Long, intent: Long, request: Long): Boolean = request == generation &&
        Policy.canApply(epoch, BrinkStorage.restoreEpoch(), intent, intentVersion(), BrinkStorage.restoring, closing())
    private suspend fun resolved(items: List<MediaItem>, own: Boolean, stillCurrent: () -> Boolean): List<MediaItem> {
        val query = items.firstOrNull()?.requestMetadata?.searchQuery
        if (!query.isNullOrBlank()) return BrinkPersistenceExecutor.submit {
            repository.voice(query, allowVideo = own)
        }.awaitAuto()
        require(own || items.size <= 100)
        require(items.isNotEmpty())
        val result = ArrayList<MediaItem>(items.size)
        // Existing app queues may exceed one external batch. Yield the shared writer between
        // chunks rather than truncating user data or monopolizing service checkpoints.
        for (chunk in items.chunked(100)) {
            check(stillCurrent()) { "Playback request superseded" }
            result.addAll(BrinkPersistenceExecutor.submit { repository.resolve(chunk.map { it.mediaId }, allowVideo = own) }.awaitAuto())
            yield()
        }
        require(result.map { it.mediaId }.distinct().size == result.size)
        return result
    }
    private fun <T> reported(session: MediaSession, controller: MediaSession.ControllerInfo, future: ListenableFuture<T>, search: Boolean): ListenableFuture<T> {
        future.addListener({ scope.launch {
            try { future.get() }
            catch (failure: Exception) {
                if (failure.cause is IllegalArgumentException) session.sendError(controller, SessionError(SessionError.ERROR_BAD_VALUE,
                    if (search) "No matching local podcast or episode. Try a followed show's name." else "This episode is unavailable. Choose another item."))
            }
        } }, { it.run() })
        return future
    }
    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> = reported(mediaSession, controller,
        addItems(mediaItems, controller.uid == android.os.Process.myUid()), !mediaItems.firstOrNull()?.requestMetadata?.searchQuery.isNullOrBlank())
    internal fun addItems(mediaItems: List<MediaItem>, own: Boolean = false): ListenableFuture<List<MediaItem>> {
        val epoch = BrinkStorage.restoreEpoch(); val request = generation
        fun current(): Boolean = epoch == BrinkStorage.restoreEpoch() && request == generation && !BrinkStorage.restoring && !closing()
        val result = SettableFuture.create<List<MediaItem>>()
        scope.launch {
            try {
                val items = resolved(mediaItems, own, ::current)
                check(current()) { "Queue request superseded" }
                result.set(items)
            } catch (failure: Exception) { result.setException(failure) }
        }
        return result
    }
    override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        reported(mediaSession, controller, setItems(mediaItems, startIndex, startPositionMs, controller.uid == android.os.Process.myUid()),
            !mediaItems.firstOrNull()?.requestMetadata?.searchQuery.isNullOrBlank())
    internal fun setItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long, own: Boolean = false): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val request = ++generation
        val epoch = BrinkStorage.restoreEpoch(); val intent = intentVersion()
        val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        scope.launch {
            try {
                val items = resolved(mediaItems, own) { valid(epoch, intent, request) }
                require(startIndex == C.INDEX_UNSET || startIndex in items.indices)
                val index = if (startIndex == C.INDEX_UNSET) 0 else startIndex
                val position = if (startPositionMs == C.TIME_UNSET) BrinkPersistenceExecutor.submit {
                    val saved = BrinkProgress(context).position(items[index].mediaId)
                    val showId = items[index].mediaMetadata.extras?.getString("brink.showId")
                    val intro = BrinkShowPreferencesStore(context).get(showId.orEmpty()).skipIntroSeconds
                    BrinkShowPlaybackPolicy.initialPosition(saved, intro)
                }.awaitAuto() else startPositionMs.coerceAtLeast(0)
                check(valid(epoch, intent, request)) { "Playback request superseded" }
                result.set(MediaSession.MediaItemsWithStartPosition(items, index, position))
            } catch (failure: Exception) { result.setException(failure) }
        }
        return result
    }
    override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
        playbackHasBeenResumed: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        resume(allowVideo = !mediaSession.isAutomotiveController(controller) && !mediaSession.isAutoCompanionController(controller))
    internal fun resume(allowVideo: Boolean = true): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val request = ++generation
        val epoch = BrinkStorage.restoreEpoch(); val intent = intentVersion()
        val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val job = scope.launch {
            try {
                val plan = requireNotNull(restorePlan(allowVideo).awaitAuto()) { "Nothing to resume" }
                check(valid(epoch, intent, request) && plan.restoreEpoch == epoch &&
                    plan.revision.playback == BrinkStorage.playbackRevision().playback &&
                    plan.revision.progress == BrinkStorage.playbackRevision().progress) { "Resume request superseded" }
                val items = BrinkPersistenceExecutor.submit {
                    val archived = BrinkArchiveStore(context).isArchived(plan.items.first().mediaId)
                    plan.items.mapIndexed { index, item -> if (index != 0) item else item.buildUpon()
                        .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(Bundle(item.mediaMetadata.extras).apply {
                            putBoolean("brink.archived", archived)
                        }).build()).build() }
                }.awaitAuto()
                check(valid(epoch, intent, request) && plan.revision.playback == BrinkStorage.playbackRevision().playback &&
                    plan.revision.progress == BrinkStorage.playbackRevision().progress) { "Resume request superseded" }
                result.set(MediaSession.MediaItemsWithStartPosition(items, 0, plan.positionMs))
            } catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (failure: Exception) { result.setException(failure) }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
        return result
    }
}

/** The car's explicit More nodes remain children and are covered by Media3 pagination too. */
internal fun <T> brinkBrowserPage(rows: List<T>, page: Int, pageSize: Int): List<T> {
    require(page >= 0 && pageSize > 0)
    val start = page.toLong() * pageSize
    if (start >= rows.size) return emptyList()
    return rows.subList(start.toInt(), minOf(start + pageSize, rows.size.toLong()).toInt())
}
private suspend fun <T> CompletableFuture<T>.awaitAuto(): T = suspendCancellableCoroutine { continuation ->
    whenComplete { value, failure -> if (continuation.isActive) {
        if (failure == null) continuation.resume(value) else continuation.resumeWithException(failure)
    } }
}
