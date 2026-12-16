package club.cred.brink.wear

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.material3.CircularProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface WatchLoad<out T> {
    data object Loading : WatchLoad<Nothing>
    data object Failed : WatchLoad<Nothing>
    data class Ready<T>(val value: T) : WatchLoad<T>
}

@Composable
private fun <T> watchLoad(vararg keys: Any?, read: suspend () -> T): WatchLoad<T> {
    val state by produceState<WatchLoad<T>>(WatchLoad.Loading, *keys) {
        value = WatchLoad.Loading
        value = try { WatchLoad.Ready(read()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { WatchLoad.Failed }
    }
    return state
}

private fun TransformingLazyColumnScope.watchPageControls(offset: Int, more: Boolean, change: (Int) -> Unit) {
    if (offset > 0) item {
        WatchCatalogRow(stringResource(R.string.brink_watch_previous_page), scope = this) { change((offset - BrinkWatchCatalog.PAGE_SIZE).coerceAtLeast(0)) }
    }
    if (more) item {
        WatchCatalogRow(stringResource(R.string.brink_watch_next_page), scope = this) { change(offset + BrinkWatchCatalog.PAGE_SIZE) }
    }
}

@Composable
internal fun BrinkWatchDiscover(query: String?, onQuery: (String) -> Unit, onPodcast: (WatchPodcast) -> Unit) {
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val openInput = rememberBrinkWatchSearch(R.string.brink_watch_discover_search) {
        onQuery(if (watchHttps(it) != null) it else it.take(160))
    }
    val result = watchLoad(query, retry) { if (query == null) BrinkWatchCatalog.discover() else BrinkWatchCatalog.search(query) }
    var topics by rememberSaveable { mutableStateOf(false) }
    val choices = androidx.compose.ui.res.stringArrayResource(R.array.watch_topic_names)
    val title = query ?: stringResource(R.string.brink_watch_discover)
    ListScreen {
        WatchHeader(title)
        item { WatchCatalogRow(stringResource(R.string.brink_watch_discover_search), icon = R.drawable.ic_search, scope = this, onClick = openInput) }
        if (query == null) {
            item { WatchCatalogRow(stringResource(if (topics) R.string.watch_top_shows else R.string.watch_topics),
                icon = R.drawable.ic_library, scope = this) { topics = !topics } }
            if (topics) {
                choices.forEach { topic -> item(key = "topic-$topic") {
                    WatchCatalogRow(topic, scope = this) { onQuery(topic) }
                } }
                return@ListScreen
            }
        }
        when (result) {
            WatchLoad.Loading -> item { CircularProgressIndicator() }
            WatchLoad.Failed -> item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                stringResource(R.string.brink_watch_catalog_error), scope = this) { retry++ } }
            is WatchLoad.Ready -> {
                if (result.value.isEmpty()) watchNote(R.string.brink_watch_no_podcasts)
                result.value.forEach { podcast -> item(key = podcast.key) {
                    WatchCatalogRow(podcast.title, podcast.author, R.drawable.ic_library, this) { onPodcast(podcast) }
                } }
            }
        }
    }
}

@Composable
internal fun BrinkWatchFollows(store: BrinkWatchCatalogStore, onDiscover: () -> Unit, onPodcast: (WatchPodcast) -> Unit) {
    val revision by store.revision.collectAsStateWithLifecycle()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val rows by produceState(emptyList<WatchPodcast>(), revision, offset) {
        value = withContext(Dispatchers.IO) { store.follows(offset) }
    }
    val title = stringResource(R.string.brink_watch_follows)
    key(offset) {
        ListScreen(edgeButton = { WatchEdgeButton(stringResource(R.string.brink_watch_discover), R.drawable.ic_search, onClick = onDiscover) }) {
            WatchHeader(title)
            if (rows.isEmpty() && offset == 0) watchNote(R.string.brink_watch_follow_empty)
            rows.take(BrinkWatchCatalog.PAGE_SIZE).forEach { podcast -> item(key = podcast.key) {
                WatchCatalogRow(podcast.title, podcast.author, R.drawable.ic_library, this) { onPodcast(podcast) }
            } }
            watchPageControls(offset, rows.size > BrinkWatchCatalog.PAGE_SIZE) { offset = it }
        }
    }
}

@Composable
internal fun BrinkWatchFeed(podcast: WatchPodcast, store: BrinkWatchCatalogStore, onEpisode: (WatchPodcastEpisode) -> Unit) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val revision by store.revision.collectAsStateWithLifecycle()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var refresh by rememberSaveable { mutableIntStateOf(0) }
    var message by rememberSaveable { mutableStateOf<Int?>(null) }
    val followed by produceState(false, podcast.key, revision) {
        value = withContext(Dispatchers.IO) { store.followed(podcast) }
    }
    val result = watchLoad(podcast, offset, refresh) {
        try {
            val page = BrinkWatchCatalog.page(podcast, offset)
            withContext(Dispatchers.IO) { store.rememberPage(page, offset) }
            page to false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            val cached = withContext(Dispatchers.IO) { store.cachedPage(podcast, offset) }
            if (cached.isEmpty()) throw error
            WatchFeedPage(podcast, cached, false) to true
        }
    }
    val loaded = (result as? WatchLoad.Ready)?.value
    val header = loaded?.first?.podcast ?: podcast
    var hideFinished by rememberSaveable(podcast.key) { mutableStateOf(false) }
    val positions by produceState(emptyMap<String, WatchPosition>(), loaded, revision) {
        value = withContext(Dispatchers.IO) {
            loaded?.first?.episodes.orEmpty().associate { it.id to store.position(it.id) }
        }
    }
    val tones = rememberWatchTones(header.takeIf { loaded != null })
    BrinkWatchArtworkTheme(tones) { key(offset) {
        ListScreen {
            WatchHeader(header.title)
            item {
                WatchCatalogRow(stringResource(if (followed) R.string.brink_watch_unfollow else R.string.brink_watch_follow),
                    icon = if (followed) R.drawable.ic_check else R.drawable.ic_library,
                    scope = this, enabled = header.key.length <= 512, primary = !followed) {
                    coroutine.launch {
                        try {
                            withContext(Dispatchers.IO) { store.follow(header, !followed) }
                            BrinkWatchCloud.changed(context)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = R.string.brink_watch_catalog_error }
                    }
                }
            }
            message?.let { watchNote(it) }
            when (result) {
                WatchLoad.Loading -> item { CircularProgressIndicator() }
                WatchLoad.Failed -> item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                    stringResource(R.string.brink_watch_catalog_error), scope = this) { refresh++ } }
                is WatchLoad.Ready -> {
                    val (page, offline) = result.value
                    if (offline) item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                        stringResource(R.string.brink_watch_offline_episodes), scope = this) { refresh++ } }
                    if (hideFinished || positions.values.any { it.completed }) item {
                        WatchCatalogRow(stringResource(if (hideFinished) R.string.watch_all else R.string.watch_unplayed),
                            scope = this) { hideFinished = !hideFinished }
                    }
                    val visible = page.episodes.filterNot { hideFinished && positions[it.id]?.completed == true }
                    if (visible.isEmpty()) watchNote(R.string.brink_watch_no_episodes)
                    visible.forEach { episode -> item(key = episode.id) {
                        val position = positions[episode.id] ?: WatchPosition()
                        val detail = when {
                            position.completed -> stringResource(R.string.brink_watch_finished)
                            position.resumeMs > 0 -> stringResource(R.string.brink_watch_resume) + " · " + BrinkWatchFormat.clock(position.resumeMs)
                            else -> episode.durationMs.takeIf { it > 0 }?.let(BrinkWatchFormat::clock)
                        }
                        WatchCatalogRow(episode.title, detail,
                            R.drawable.ic_play, this) { onEpisode(episode) }
                    } }
                }
            }
            watchPageControls(offset, loaded?.first?.more == true) { offset = it }
        }
    } }
}

@Composable
internal fun BrinkWatchListening(store: BrinkWatchCatalogStore, onEpisode: (WatchPodcastEpisode) -> Unit) {
    val revision by store.revision.collectAsStateWithLifecycle()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val rows by produceState(emptyList<WatchContinue>(), revision, offset) {
        value = withContext(Dispatchers.IO) { store.listening(offset) }
    }
    val title = stringResource(R.string.brink_watch_listening)
    key(offset) {
        ListScreen {
            WatchHeader(title)
            if (rows.isEmpty() && offset == 0) watchNote(R.string.brink_watch_listening_empty)
            rows.take(BrinkWatchCatalog.PAGE_SIZE).forEach { item -> item(key = item.episode.id) {
                WatchCatalogRow(item.episode.title,
                    if (item.position.completed) stringResource(R.string.brink_watch_finished) else BrinkWatchFormat.clock(item.position.resumeMs),
                    R.drawable.ic_play, this) { onEpisode(item.episode) }
            } }
            watchPageControls(offset, rows.size > BrinkWatchCatalog.PAGE_SIZE) { offset = it }
        }
    }
}

@Composable
internal fun BrinkWatchStandaloneEpisode(id: String, store: BrinkWatchCatalogStore, saved: BrinkWatchEpisode?,
    onPlay: (Long) -> Unit, onDownload: (BrinkWatchEpisode) -> Unit) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val revision by store.revision.collectAsStateWithLifecycle()
    var message by rememberSaveable { mutableStateOf<Int?>(null) }
    val loaded = watchLoad(id, revision) { withContext(Dispatchers.IO) { store.episode(id)?.let { it to store.position(id) } } }
    val details = (loaded as? WatchLoad.Ready)?.value
    val queued by androidx.compose.runtime.produceState(false, id, revision) {
        value = withContext(Dispatchers.IO) { store.queued(id) }
    }
    val tones = rememberWatchTones(details?.first?.podcast)
    val play: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = details?.let { (_, position) ->
        { WatchEdgeButton(stringResource(if (position.resumeMs > 0) R.string.brink_watch_resume else R.string.brink_watch_play),
            R.drawable.ic_play) { onPlay(position.resumeMs) } }
    }
    BrinkWatchArtworkTheme(tones) { ListScreen(edgeButton = play) {
        if (details == null) {
            if (loaded == WatchLoad.Loading) item { CircularProgressIndicator() } else watchNote(R.string.brink_watch_episode_missing)
        } else {
            val (episode, position) = details
            WatchHeader(episode.title)
            watchNote(episode.podcast.title)
            if (BrinkWatchCloud.connected(context) && club.cred.brink.BrinkLinkedPrivacy.canShareFeed(episode.podcast.feed) &&
                club.cred.brink.BrinkLinkedPrivacy.canShareMedia(episode.audio)) {
                fun editQueue(after: String) {
                    coroutine.launch(Dispatchers.IO) {
                        if (store.editQueue(episode, after)) BrinkWatchCloud.syncNow(context)
                    }
                }
                item { WatchCatalogRow(stringResource(R.string.watch_play_next), icon = R.drawable.ic_up_next,
                    scope = this) { editQueue("first") } }
                item { WatchCatalogRow(stringResource(if (queued) R.string.watch_queue_remove else R.string.watch_play_last),
                    icon = R.drawable.ic_up_next, scope = this) { editQueue(if (queued) "remove" else "last") } }
            }
            if (episode.canDownload || saved != null) item {
                WatchCatalogRow(stringResource(if (saved == null) R.string.brink_watch_download else R.string.brink_watch_manage_download),
                    saved?.let(BrinkWatchFormat::saved), R.drawable.ic_download, this) {
                    if (saved != null) onDownload(saved) else coroutine.launch {
                        try {
                            val entry = withContext(Dispatchers.IO) {
                                BrinkWatchDownloads.save(context, episode.remote(), position.resumeMs)
                                BrinkWatchApplication.library(context).find(id)?.also { store.pin(episode) }
                            }
                            if (entry != null) onDownload(entry) else message = R.string.brink_watch_download_full
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = R.string.brink_watch_catalog_error }
                    }
                }
            }
            message?.let { watchNote(it) }
        }
    } }
}

@Composable
internal fun BrinkWatchCloudScreen() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val coroutine = rememberCoroutineScope()
    val status by BrinkWatchCloud.status.collectAsStateWithLifecycle()
    var connected by rememberSaveable { mutableStateOf(BrinkWatchCloud.connected(context)) }
    var busy by androidx.compose.runtime.remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.brink_watch_cloud)
    ListScreen {
        WatchHeader(title)
        when {
            !BrinkWatchCloud.available -> watchNote(R.string.brink_watch_cloud_unavailable)
            !connected || status == WatchCloudStatus.Reconnect -> item {
                WatchCatalogRow(stringResource(R.string.brink_watch_google_sign_in), scope = this, enabled = !busy && activity != null, pastel = BrinkWatchPastels.LAVENDER) {
                    val host = activity ?: return@WatchCatalogRow
                    coroutine.launch {
                        busy = true
                        failed = false
                        try { BrinkWatchCloud.signIn(host); connected = true }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: androidx.credentials.exceptions.GetCredentialCancellationException) { /* User dismissed sign-in. */ }
                        catch (_: Exception) { failed = true }
                        finally { busy = false }
                    }
                }
            }
            else -> item {
                val statusLabel = when (status) {
                    WatchCloudStatus.Syncing -> R.string.brink_watch_cloud_syncing
                    WatchCloudStatus.Synced -> R.string.brink_watch_cloud_synced
                    WatchCloudStatus.Failed -> R.string.brink_watch_cloud_failed
                    else -> R.string.brink_watch_cloud_waiting
                }
                WatchCatalogRow(stringResource(R.string.brink_watch_cloud_now), stringResource(statusLabel), pastel = BrinkWatchPastels.SKY,
                    scope = this, enabled = status != WatchCloudStatus.Syncing) { BrinkWatchCloud.syncNow(context) }
            }
        }
        if (connected) item {
            WatchCatalogRow(stringResource(R.string.brink_watch_cloud_disconnect), scope = this, enabled = !busy, pastel = BrinkWatchPastels.BLUSH) {
                coroutine.launch {
                    busy = true
                    try { BrinkWatchCloud.disconnect(context); connected = false }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }
        }
        if (failed) watchNote(R.string.brink_watch_cloud_sign_in_error)
    }
}
