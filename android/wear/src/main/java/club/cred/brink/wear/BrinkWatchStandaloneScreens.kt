package club.cred.brink.wear

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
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

@Composable
internal fun WatchCatalogRow(title: String, detail: String? = null, icon: Int? = null,
    scope: TransformingLazyColumnItemScope, enabled: Boolean = true, onClick: () -> Unit) {
    val motion = rememberTransformationSpec()
    FilledTonalButton(onClick = onClick, enabled = enabled, transformation = with(scope) { SurfaceTransformation(motion) },
        modifier = Modifier.fillMaxWidth().transformedHeight(scope, motion),
        icon = icon?.let { { WatchIcon(it) } },
        label = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = detail?.takeIf(String::isNotBlank)?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } })
}

internal fun TransformingLazyColumnScope.WatchHeader(title: String) {
    item {
        val motion = rememberTransformationSpec()
        ListHeader(modifier = Modifier.transformedHeight(this, motion), transformation = SurfaceTransformation(motion)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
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
    val title = query ?: stringResource(R.string.brink_watch_discover)
    ListScreen {
        WatchHeader(title)
        item { WatchCatalogRow(stringResource(R.string.brink_watch_discover_search), icon = R.drawable.ic_search, scope = this, onClick = openInput) }
        when (result) {
            WatchLoad.Loading -> item { CircularProgressIndicator() }
            WatchLoad.Failed -> item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                stringResource(R.string.brink_watch_catalog_error), scope = this) { retry++ } }
            is WatchLoad.Ready -> {
                if (result.value.isEmpty()) item { Text(stringResource(R.string.brink_watch_no_podcasts)) }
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
        ListScreen {
            WatchHeader(title)
            if (rows.isEmpty() && offset == 0) item { WatchCatalogRow(stringResource(R.string.brink_watch_discover),
                stringResource(R.string.brink_watch_follow_empty), R.drawable.ic_search, this, onClick = onDiscover) }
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
    key(offset) {
        ListScreen {
            WatchHeader(header.title)
            item {
                WatchCatalogRow(stringResource(if (followed) R.string.brink_watch_unfollow else R.string.brink_watch_follow),
                    scope = this, enabled = header.key.length <= 512) {
                    coroutine.launch {
                        try {
                            withContext(Dispatchers.IO) { store.follow(header, !followed) }
                            BrinkWatchCloud.changed(context)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = R.string.brink_watch_catalog_error }
                    }
                }
            }
            message?.let { item { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) } }
            when (result) {
                WatchLoad.Loading -> item { CircularProgressIndicator() }
                WatchLoad.Failed -> item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                    stringResource(R.string.brink_watch_catalog_error), scope = this) { refresh++ } }
                is WatchLoad.Ready -> {
                    val (page, offline) = result.value
                    if (offline) item { WatchCatalogRow(stringResource(R.string.brink_watch_try_again),
                        stringResource(R.string.brink_watch_offline_episodes), scope = this) { refresh++ } }
                    if (page.episodes.isEmpty()) item { Text(stringResource(R.string.brink_watch_no_episodes)) }
                    page.episodes.forEach { episode -> item(key = episode.id) {
                        WatchCatalogRow(episode.title, episode.durationMs.takeIf { it > 0 }?.let(BrinkWatchFormat::clock),
                            R.drawable.ic_play, this) { onEpisode(episode) }
                    } }
                }
            }
            watchPageControls(offset, loaded?.first?.more == true) { offset = it }
        }
    }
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
            if (rows.isEmpty() && offset == 0) item { Text(stringResource(R.string.brink_watch_listening_empty)) }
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
    ListScreen {
        if (details == null) {
            item { Text(stringResource(if (loaded == WatchLoad.Loading) R.string.brink_watch_episode_loading else R.string.brink_watch_episode_missing)) }
        } else {
            val (episode, position) = details
            WatchHeader(episode.title)
            item { Text(episode.podcast.title, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
            item {
                Button(onClick = { onPlay(position.resumeMs) }, modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_play) },
                    label = { Text(stringResource(if (position.resumeMs > 0) R.string.brink_watch_resume else R.string.brink_watch_play)) })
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
            message?.let { item { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) } }
        }
    }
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
            !BrinkWatchCloud.available -> item { Text(stringResource(R.string.brink_watch_cloud_unavailable)) }
            !connected || status == WatchCloudStatus.Reconnect -> item {
                WatchCatalogRow(stringResource(R.string.brink_watch_google_sign_in), scope = this, enabled = !busy && activity != null) {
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
                WatchCatalogRow(stringResource(R.string.brink_watch_cloud_now), stringResource(statusLabel),
                    scope = this, enabled = status != WatchCloudStatus.Syncing) { BrinkWatchCloud.syncNow(context) }
            }
        }
        if (connected) item {
            WatchCatalogRow(stringResource(R.string.brink_watch_cloud_disconnect), scope = this, enabled = !busy) {
                coroutine.launch {
                    busy = true
                    try { BrinkWatchCloud.disconnect(context); connected = false }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }
        }
        if (failed) item { Text(stringResource(R.string.brink_watch_cloud_sign_in_error)) }
    }
}
