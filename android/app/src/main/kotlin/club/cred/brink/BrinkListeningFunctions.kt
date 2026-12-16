package club.cred.brink

import android.content.ComponentName
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.CoroutineContext

/** A podcast episode from this device's Brink library. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BrinkFunctionEpisode(
    /** Brink's episode ID. Pass this to an episode action exactly as returned. */
    val episodeId: String,
    /** The episode title. */
    val title: String,
    /** The podcast title. */
    val podcast: String,
    /** Publication date as displayed in Brink, or empty when unknown. */
    val date: String,
    /** Episode length in seconds, or zero when unknown. */
    val durationSeconds: Long,
)

/** A page of matching podcast episodes from Brink. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BrinkFunctionSearchPage(
    /** Matching episodes. An empty window can still have a next offset. */
    val episodes: List<BrinkFunctionEpisode>,
    /** Pass this offset with the same query to continue. Zero means the end of the library. */
    val nextOffset: Int,
)

@RequiresApi(36)
@AppFunctionServiceEntryPoint(serviceName = "BrinkAppFunctionService", appFunctionXmlFileName = "brink_app_functions")
abstract class BrinkListeningFunctions : AppFunctionService() {
    /**
     * Find podcast episodes already in the Brink library by episode title or podcast name.
     * @param query A full or partial episode title or podcast name, up to 200 characters.
     * @param offset Omit or use zero to start. For another page use the previous nextOffset.
     * @return Up to ten matching episodes and the offset of the next window.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchEpisodes(query: String, offset: Int = 0): BrinkFunctionSearchPage {
        val term = searchTerm(query, offset)
        return readLibrary { task ->
            val matches = ArrayList<BrinkFunctionEpisode>(PAGE_SIZE)
            var next = offset
            repeat(4) {
                task.ensureActive()
                val page = BrinkCatalogStore.previewPage(this, next, 64)
                for ((index, episode) in page.episodes.withIndex()) {
                    if (episode.title.contains(term, true) || episode.showTitle.contains(term, true)) {
                        episode.asFunctionEpisode()?.let(matches::add)
                    }
                    if (matches.size == PAGE_SIZE) {
                        val following = next + index + 1
                        return@readLibrary BrinkFunctionSearchPage(matches, if (following < page.total) following else 0)
                    }
                }
                if (page.nextOffset >= page.total) return@readLibrary BrinkFunctionSearchPage(matches, 0)
                next = page.nextOffset
            }
            BrinkFunctionSearchPage(matches, next)
        }
    }

    private fun searchTerm(query: String, offset: Int): String {
        val term = query.trim()
        if (term.isEmpty() || term.length > 200 || term.any(Char::isISOControl) || offset < 0) {
            throw AppFunctionInvalidArgumentException("Enter a podcast or episode title and a valid search offset.")
        }
        return term
    }

    /**
     * Find the latest dated release for each matching podcast in the local library. Excludes future releases.
     * @param query Full or partial podcast name, up to 200 characters.
     * @param offset Start at zero. Continue with nextOffset even if a page is empty.
     * @return Up to ten latest episodes, one per matching show. Ask which show if ambiguous.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchLatestEpisodes(query: String, offset: Int = 0): BrinkFunctionSearchPage {
        val term = searchTerm(query, offset)
        return readLibrary { task ->
            if (!BrinkCatalogStore.isPresent(this)) return@readLibrary BrinkFunctionSearchPage(emptyList(), 0)
            val now = System.currentTimeMillis()
            assistantLatestPage(BrinkCatalogStore.showIds(this), offset, PAGE_SIZE) { id ->
                task.ensureActive()
                val title = BrinkCatalogStore.header(this, id).getString("title")
                if (!title.contains(term, ignoreCase = true)) null
                else BrinkCatalogStore.latestEligiblePreview(this, id, now, { task.ensureActive() },
                    BrinkEpisodeLaunchIntents::validId)?.asFunctionEpisode()
            }
        }
    }

    /** Read the current episode, playing state, position, length and speed from the Brink player. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getPlaybackStatus(): BrinkFunctionPlayback = withController { controller ->
        val id = currentPodcastId(controller)
        val episode = requireEpisode(id)
        if (currentPodcastId(controller) != id) throw AppFunctionAppUnknownException("The episode changed. Try again.")
        BrinkFunctionPlayback(episode, controller.isPlaying, controller.currentPosition.coerceAtLeast(0) / 1000,
            controller.duration.takeIf { it > 0 }?.div(1000) ?: episode.durationSeconds,
            controller.playbackParameters.speed.toDouble())
    }

    /**
     * Find the podcast episode selected in the Brink player, including when playback is paused.
     * @return The current episode. Reports an error if no podcast episode is selected.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getCurrentEpisode(): BrinkFunctionEpisode = readLibrary {
        BrinkPlaybackStore(this).existingSnapshot()?.currentId?.let(::findEpisode)
            ?: throw AppFunctionElementNotFoundException("No podcast episode is selected in Brink.")
    }

    /**
     * Read the first ten podcast episodes waiting in Brink's Up Next queue, in playback order.
     * @return Pending episodes. The current episode is excluded.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getUpNext(): List<BrinkFunctionEpisode> = readLibrary {
        BrinkPlaybackStore(this).existingSnapshot()?.queue.orEmpty().asSequence().take(32)
            .mapNotNull(::findEpisode).take(PAGE_SIZE).toList()
    }

    /**
     * Move a podcast episode to the front of Brink's Up Next queue, after the current episode.
     * @param episodeId An exact ID returned by Brink's episode search or Up Next action.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun playEpisodeNext(episodeId: String) = queueEpisode(episodeId, BrinkEpisodeCommand.PlayNext)

    /**
     * Add a podcast episode to the end of Brink's Up Next queue.
     * @param episodeId An exact ID returned by Brink's episode search or Up Next action.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun addEpisodeToUpNext(episodeId: String) = queueEpisode(episodeId, BrinkEpisodeCommand.PlayLast)

    /**
     * Remove one waiting episode from Up Next without stopping playback or deleting downloads.
     * @param episodeId Exact ID of the requested waiting episode from getUpNext.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun removeEpisodeFromUpNext(episodeId: String) = queueEpisode(episodeId, BrinkEpisodeCommand.RemoveQueued)

    /**
     * Queue a podcast episode for offline listening using Brink's download and network preferences.
     * @param episodeId An exact ID returned by Brink's episode search or Up Next action.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun downloadEpisode(episodeId: String) {
        val epoch = BrinkStorage.restoreEpoch()
        requireEpisode(episodeId)
        mutateLibrary(epoch) {
            val episode = BrinkCatalogStore.preview(this, episodeId)
                ?: throw AppFunctionElementNotFoundException("That podcast episode is unavailable in Brink.")
            if (!BrinkPublisherVideo.canDownload(episode) || !episode.audio.startsWith("https://", ignoreCase = true)) {
                throw AppFunctionInvalidArgumentException("This episode is available for streaming only.")
            }
            // As the app's Download does, so an archived episode doesn't stay hidden once downloaded.
            BrinkArchiveStore(this).unarchive(listOf(episode.id))
            BrinkDownloads(this).request(episode)
        }
    }

    /**
     * Put a notification on this device to open the requested episode in Brink for playback.
     * @param episodeId An exact ID returned by Brink's episode search, current episode, or Up Next action.
     * @return A message asking the user to tap the notification and play the episode in Brink.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun openEpisodeForPlayback(episodeId: String): String {
        val episode = requireEpisode(episodeId)
        return appFunction {
            if (!BrinkPlaybackPrompt.post(this, episode.episodeId, episode.title)) {
                throw AppFunctionAppUnknownException("Open Brink to play the episode. Brink could not show a playback notification.")
            }
            getString(R.string.brink_assistant_playback_message)
        }
    }

    /** Pause the active Brink media session. Playback can be resumed from Brink or Android media controls. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun pausePlayback() = withController { controller ->
        requirePlayerCommand(controller, Player.COMMAND_PLAY_PAUSE)
        controller.pause()
    }

    /** Jump forward by the skip duration configured in Brink. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun skipForward() = withController { controller ->
        requirePlayerCommand(controller, Player.COMMAND_SEEK_FORWARD)
        controller.seekForward()
    }

    /** Jump back by the skip duration configured in Brink. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun skipBack() = withController { controller ->
        requirePlayerCommand(controller, Player.COMMAND_SEEK_BACK)
        controller.seekBack()
    }

    /**
     * Seek within the selected episode without starting playback. Use zero to rewind to the beginning.
     * @param seconds Absolute position in whole seconds, from 0 to 360000.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun seekToPosition(seconds: Int) {
        if (seconds !in 0..360_000) throw AppFunctionInvalidArgumentException("Choose a position between 0 and 360000 seconds.")
        withController { controller ->
            val epoch = BrinkStorage.restoreEpoch()
            val id = currentPodcastId(controller)
            requireEpisode(id)
            sendEpisodeCommand(controller, BrinkEpisodeCommand.Seek, id, epoch, seconds * 1000L)
        }
    }

    /**
     * Temporarily change the current playback speed without changing saved show or app preferences.
     * @param speed Playback multiplier between 0.5 and 5. Use 1 for normal speed.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun setPlaybackSpeed(speed: Double) {
        if (speed !in 0.5..5.0) throw AppFunctionInvalidArgumentException("Choose a speed between 0.5 and 5.")
        withController { controller ->
            requirePlayerCommand(controller, Player.COMMAND_SET_SPEED_AND_PITCH)
            controller.setPlaybackSpeed(speed.toFloat())
        }
    }

    private fun currentPodcastId(controller: MediaController) = controller.currentMediaItem?.mediaId
        ?: throw AppFunctionElementNotFoundException("No podcast episode is selected in Brink.")

    /** Save a Brink bookmark at the current playback position in the selected podcast episode. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun bookmarkCurrentPosition() = withController { controller ->
        val id = currentPodcastId(controller)
        val epoch = BrinkStorage.restoreEpoch()
        requireEpisode(id)
        sendEpisodeCommand(controller, BrinkEpisodeCommand.Bookmark, id, epoch)
    }

    /**
     * Set a sleep timer to stop Brink playback after a number of minutes.
     * @param minutes Whole minutes from 1 to 240.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun setSleepTimer(minutes: Int) {
        startTimer(minutes, BrinkSleepStore::startMinutes)
    }

    /**
     * Stop playback at an episode boundary, counting the current episode as one.
     * @param episodes Number of episodes from 1 to 240. Use 1 for the end of this episode.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun stopAfterEpisodes(episodes: Int = 1) = startTimer(episodes, BrinkSleepStore::startEpisodes)

    /**
     * Stop playback at a chapter boundary in a chaptered podcast.
     * @param chapters Number of chapters from 1 to 240, including the current chapter.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun stopAfterChapters(chapters: Int = 1) = startTimer(chapters, BrinkSleepStore::startChapters)

    private suspend fun startTimer(count: Int, start: (android.content.Context, Int) -> Unit) {
        if (count !in 1..240) throw AppFunctionInvalidArgumentException("Choose a value between 1 and 240.")
        mutateLibrary(BrinkStorage.restoreEpoch()) {
            if (BrinkPlaybackStore(this).existingSnapshot()?.currentId == null) {
                throw AppFunctionElementNotFoundException("Select an episode in Brink before setting a sleep timer.")
            }
            start(this, count)
        }
    }

    /** Check whether a sleep timer is set and how much time or how many episodes or chapters remain. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getSleepTimer(): BrinkFunctionTimer = readLibrary {
        BrinkSleepStore.snapshot(this).functionTimer(System.currentTimeMillis())
    }

    /** Cancel Brink's sleep timer and keep the current playback state. */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun cancelSleepTimer() = mutateLibrary(BrinkStorage.restoreEpoch()) { BrinkSleepStore.cancel(this) }

    private suspend fun requireEpisode(id: String): BrinkFunctionEpisode {
        if (!BrinkEpisodeLaunchIntents.validId(id)) throw AppFunctionInvalidArgumentException("Use an episode ID returned by Brink.")
        return readLibrary { findEpisode(id) } ?: throw AppFunctionElementNotFoundException("That podcast episode is unavailable in Brink.")
    }

    private fun findEpisode(id: String) = BrinkCatalogStore.preview(this, id)?.asFunctionEpisode()

    private fun Episode.asFunctionEpisode(): BrinkFunctionEpisode? =
        if (showId != "local-files" && BrinkEpisodeLaunchIntents.validId(id)) BrinkFunctionEpisode(id, title.take(200), showTitle.take(160), date.take(64), durationSeconds.coerceAtLeast(0)) else null

    private suspend fun queueEpisode(id: String, command: BrinkEpisodeCommand) {
        val epoch = BrinkStorage.restoreEpoch()
        requireEpisode(id)
        withController { controller ->
            sendEpisodeCommand(controller, command, id, epoch)
        }
    }

    private suspend fun sendEpisodeCommand(controller: MediaController, command: BrinkEpisodeCommand, id: String, epoch: Long, positionMs: Long? = null) {
        val result = controller.sendCustomCommand(BrinkEpisodeCommands.command,
            BrinkEpisodeCommands.args(command, id, epoch, positionMs)).awaitFunction()
        if (result.resultCode != SessionResult.RESULT_SUCCESS) {
            throw AppFunctionAppUnknownException("Brink could not complete this episode action. Check the app and try again.")
        }
    }

    private fun requirePlayerCommand(controller: MediaController, command: Int) {
        if (BrinkStorage.restoring || controller.currentMediaItem == null || !controller.isCommandAvailable(command)) {
            throw AppFunctionElementNotFoundException("This control is unavailable. Check the current episode in Brink.")
        }
    }

    private suspend fun <T> readLibrary(read: (CoroutineContext) -> T): T = appFunction {
        withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            BrinkStorage.transaction(this@BrinkListeningFunctions) {
                task.ensureActive()
                if (BrinkStorage.restoring) throw AppFunctionAppUnknownException("Brink is restoring its library. Try again shortly.")
                read(task)
            }
        }
    }

    private suspend fun mutateLibrary(epoch: Long, change: () -> Unit) = appFunction {
        val task = currentCoroutineContext()
        val result = BrinkPersistenceExecutor.mutate(this, epoch) {
            task.ensureActive()
            change()
        }.let { future -> withContext(Dispatchers.IO) { kotlinx.coroutines.runInterruptible { future.get() } } }
        if (result == null) throw AppFunctionAppUnknownException("Brink is restoring its library. Try again shortly.")
    }

    private suspend fun <T> withController(command: suspend (MediaController) -> T): T = appFunction {
        val lease = connections.acquire() ?: throw AppFunctionAppUnknownException("Brink is handling another media control. Try again shortly.")
        try {
            withContext(Dispatchers.Main.immediate) {
                val future = MediaController.Builder(this@BrinkListeningFunctions,
                    SessionToken(this@BrinkListeningFunctions, ComponentName(this@BrinkListeningFunctions, BrinkPlaybackService::class.java)))
                    .buildAsync()
                try { command(future.awaitFunction()) }
                finally { MediaController.releaseFuture(future) }
            }
        } finally { lease.close() }
    }

    private suspend fun <T> appFunction(action: suspend () -> T): T = try {
        withTimeout(8_000) { action() }
    } catch (_: TimeoutCancellationException) {
        throw AppFunctionAppUnknownException("Brink is busy. Check the app before retrying.")
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: AppFunctionException) {
        throw failure
    } catch (failure: java.util.concurrent.ExecutionException) {
        throw (failure.cause as? AppFunctionException ?: AppFunctionAppUnknownException("Brink could not complete this action."))
    } catch (_: Exception) {
        throw AppFunctionAppUnknownException("Brink could not complete this action.")
    }

    private suspend fun <T> ListenableFuture<T>.awaitFunction(): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel(false) }
        addListener({
            try { continuation.resume(get()) }
            catch (failure: Exception) { continuation.resumeWithException(failure) }
        }, { it.run() })
    }

    private companion object {
        const val PAGE_SIZE = 10
        val connections = BrinkWidgetCommandGate()
    }
}
