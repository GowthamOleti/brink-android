package club.cred.brink.wear

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.ScrollIndicator
import androidx.wear.compose.material3.Slider
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkWearProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BrinkWatchActivity : ComponentActivity() {
    private lateinit var phone: BrinkPhoneRemote
    private lateinit var local: BrinkLocalPlayer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phone = BrinkPhoneRemote(this)
        local = BrinkLocalPlayer(this)
        val library = BrinkWatchApplication.library(this)
        // Resume transfers interrupted by a reboot or process death.
        if (library.pending().isNotEmpty()) BrinkWatchDownloads.schedule(this)
        setContent { BrinkWatchTheme { BrinkWatchApp(phone, local, library, intent.getStringExtra("brink.watch.route")?.takeIf { it in setOf("watch", "phone", "player", "upnext") } ?: "home") } }
    }

    override fun onStart() {
        super.onStart()
        phone.start(lifecycleScope)
        local.connect(lifecycleScope)
        BrinkWatchSync.schedule(this, fresh = true)
        BrinkWatchCloud.changed(this)
    }

    override fun onStop() {
        phone.stop()
        local.release()
        super.onStop()
    }
}

private object Routes {
    const val HOME = "home"
    const val PHONE = "phone"
    const val UP_NEXT = "upnext"
    const val WATCH = "watch"
    const val PLAYER = "player"
    const val EPISODE = "episode"
    const val OPTIONS = "options"
    const val SETTINGS = "settings"
    const val DISCOVER = "discover"
    const val FOLLOWS = "follows"
    const val LISTENING = "listening"
    const val CLOUD = "cloud"
}

@Composable
private fun BrinkWatchApp(phone: BrinkPhoneRemote, local: BrinkLocalPlayer, library: BrinkWatchLibrary, initialRoute: String) {
    val nav = rememberSwipeDismissableNavController()
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutine = rememberCoroutineScope()
    val catalog = BrinkWatchApplication.catalog(context)
    val remote by phone.state.collectAsStateWithLifecycle()
    val saved by library.entries.collectAsStateWithLifecycle()
    val localState by local.state.collectAsStateWithLifecycle()
    val browse by phone.browseState.collectAsStateWithLifecycle()
    val currentEntry by nav.currentBackStackEntryFlow.collectAsStateWithLifecycle(initialValue = nav.currentBackStackEntry)
    fun openBrowse(node: String, title: String) = nav.navigate("browse/${Uri.encode(node)}/${Uri.encode(title)}")
    fun openPodcast(podcast: WatchPodcast) = nav.navigate("show/${Uri.encode(podcast.feed)}/${Uri.encode(podcast.title)}")
    fun openEpisode(episode: WatchPodcastEpisode) {
        coroutine.launch {
            try {
                withContext(Dispatchers.IO) { catalog.remember(episode) }
                nav.navigate("standalone/${Uri.encode(episode.id)}")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { android.widget.Toast.makeText(context, R.string.brink_watch_episode_missing, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    fun openDownload(episode: BrinkWatchEpisode) = nav.navigate("${Routes.EPISODE}/${Uri.encode(episode.id)}")
    val searchTitle = stringResource(R.string.brink_watch_search_results)
    val search = rememberBrinkWatchSearch(R.string.brink_watch_search_library) { query ->
        BrinkWearProtocol.searchNode(query)?.let { openBrowse(it, searchTitle) }
    }
    val libraryTitle = stringResource(R.string.brink_watch_phone_library)
    AppScaffold {
        SwipeDismissableNavHost(navController = nav, startDestination = initialRoute) {
            composable(Routes.HOME) {
                HomeScreen(remote, saved.size, localState, onPhone = { nav.navigate(Routes.PHONE) },
                    onUpNext = { nav.navigate(Routes.UP_NEXT) }, onWatch = { nav.navigate(Routes.WATCH) },
                    onBrowse = { openBrowse(BrinkWearProtocol.BROWSE_ROOT, libraryTitle) }, onSearch = search,
                    onDiscover = { nav.navigate(Routes.DISCOVER) }, onFollows = { nav.navigate(Routes.FOLLOWS) },
                    onListening = { nav.navigate(Routes.LISTENING) },
                    onLocal = { nav.navigate(Routes.PLAYER) }, onSettings = { nav.navigate(Routes.SETTINGS) })
            }
            composable(Routes.DISCOVER) {
                BrinkWatchDiscover(null, { nav.navigate("directory/${Uri.encode(it)}") }, ::openPodcast)
            }
            composable("directory/{query}") { entry ->
                BrinkWatchDiscover(entry.arguments?.getString("query"), { query ->
                    nav.navigate("directory/${Uri.encode(query)}") { popUpTo(Routes.DISCOVER) }
                }, ::openPodcast)
            }
            composable(Routes.FOLLOWS) { BrinkWatchFollows(catalog, { nav.navigate(Routes.DISCOVER) }, ::openPodcast) }
            composable(Routes.LISTENING) { BrinkWatchListening(catalog, ::openEpisode) }
            composable("show/{feed}/{title}") { entry ->
                val feed = entry.arguments?.getString("feed")?.let(::watchHttps)
                if (feed != null) BrinkWatchFeed(WatchPodcast(feed, entry.arguments?.getString("title") ?: feed), catalog, ::openEpisode)
            }
            composable("standalone/{id}") { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val download = saved.firstOrNull { it.id == id }
                BrinkWatchStandaloneEpisode(id, catalog, download, onPlay = { position ->
                    local.play(id, position, download?.takeIf { it.state == BrinkWatchDownloadState.Ready }?.replica)
                    nav.navigate(Routes.PLAYER)
                }, onDownload = ::openDownload)
            }
            composable("browse/{node}/{title}") { entry ->
                val node = entry.arguments?.getString("node") ?: BrinkWearProtocol.BROWSE_ROOT
                val title = entry.arguments?.getString("title") ?: libraryTitle
                val context = androidx.compose.ui.platform.LocalContext.current
                LaunchedEffect(node, currentEntry) { if (currentEntry == entry) phone.browse(node) }
                BrinkWatchBrowseScreen(title, browse.takeIf { it.request?.parentId == node }, saved, remote.peerSupported,
                    onFolder = ::openBrowse,
                    onPage = { phone.browse(node, it) }, onEpisode = { episode ->
                        val admission = BrinkWatchDownloads.save(context, episode, phoneTransfer = remote.peerSupported)
                        if (admission == BrinkWatchStoragePolicy.Admission.Added || admission == BrinkWatchStoragePolicy.Admission.AlreadySaved) {
                            nav.navigate("${Routes.EPISODE}/${Uri.encode(episode.id)}")
                        }
                    })
            }
            composable(Routes.PHONE) {
                val context = androidx.compose.ui.platform.LocalContext.current
                PhoneScreen(remote, phone::send, saved, onSave = { episode, position -> BrinkWatchDownloads.save(context, episode, position, phoneTransfer = remote.peerSupported) })
            }
            composable(Routes.UP_NEXT) {
                val context = androidx.compose.ui.platform.LocalContext.current
                UpNextScreen(remote, saved, phone::playQueued) { episode ->
                    val existing = saved.firstOrNull { it.id == episode.id }
                    if (existing?.state == BrinkWatchDownloadState.Ready) { local.play(existing); nav.navigate(Routes.PLAYER) }
                    else if (existing != null) nav.navigate("${Routes.EPISODE}/${Uri.encode(existing.id)}")
                    else BrinkWatchDownloads.save(context, episode, phoneTransfer = remote.peerSupported)
                }
            }
            composable(Routes.WATCH) {
                WatchScreen(saved, onSettings = { nav.navigate(Routes.SETTINGS) }, onEpisode = ::openDownload)
            }
            composable("${Routes.EPISODE}/{id}") { entry ->
                val id = entry.arguments?.getString("id")
                val episode = saved.firstOrNull { it.id == id } ?: id?.let(library::find)
                val context = androidx.compose.ui.platform.LocalContext.current
                val standalone = id?.startsWith("resume:") == true
                if (episode == null) LaunchedEffect(Unit) { nav.popBackStack() }
                else EpisodeScreen(episode,
                    message = remote.message.takeUnless { standalone },
                    onPlay = {
                        coroutine.launch {
                            val position = if (standalone) withContext(Dispatchers.IO) { catalog.position(episode.id).resumeMs } else episode.resumeMs
                            local.play(episode.id, position, episode.replica)
                            nav.navigate(Routes.PLAYER)
                        }
                    },
                    onRetry = { BrinkWatchDownloads.retry(context, episode.id) },
                    onPlayed = {
                        if (episode.completed) library.markUnplayed(episode.id)
                        else { local.forget(episode.id); library.markCompleted(episode.id) }
                        if (standalone) coroutine.launch(Dispatchers.IO) {
                            catalog.record(episode.id, 0, !episode.completed, System.currentTimeMillis())
                            BrinkWatchCloud.changed(context)
                        }
                    },
                    onPhone = if (!standalone && remote.link == BrinkPhoneLink.Connected && remote.actionsSupported) ({
                        val position = localState?.takeIf { it.id == episode.id }?.positionMs ?: episode.resumeMs
                        local.pauseIfPlaying(episode.id); phone.handoff(episode.id, position)
                    }) else null,
                    onKeepWatch = { local.resolveConflict(episode, true) }, onUsePhone = { local.resolveConflict(episode, false) },
                    onDelete = {
                        local.forget(episode.id); library.remove(episode.id)
                        if (standalone) coroutine.launch(Dispatchers.IO) { catalog.unpin(episode.id) }
                        nav.popBackStack()
                    })
            }
            composable(Routes.PLAYER) {
                val companion = localState?.id?.startsWith("resume:") != true
                LocalPlayerScreen(localState, local, remote.message.takeIf { companion },
                    companion && remote.link == BrinkPhoneLink.Connected && remote.actionsSupported,
                    onPhone = { id, position -> local.pauseIfPlaying(id); phone.handoff(id, position) },
                    options = { nav.navigate(Routes.OPTIONS) })
            }
            composable(Routes.SETTINGS) {
                BrinkWatchSettingsScreen(remote, saved.any { !it.id.startsWith("resume:") }) { nav.navigate(Routes.CLOUD) }
            }
            composable(Routes.CLOUD) { BrinkWatchCloudScreen() }
            composable(Routes.OPTIONS) {
                ListScreen {
                    item { ListHeader { Text("Watch playback") } }
                    item { Text("Speed", style = MaterialTheme.typography.titleSmall) }
                    item { Text("${localState?.speed ?: 1f}×", style = MaterialTheme.typography.titleMedium) }
                    item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalButton(onClick = { local.speed(BrinkWatchControlPolicy.adjustSpeed(localState?.speed ?: 1f, -1)) },
                            modifier = Modifier.weight(1f), label = { Text("−0.1×") })
                        FilledTonalButton(onClick = { local.speed(BrinkWatchControlPolicy.adjustSpeed(localState?.speed ?: 1f, 1)) },
                            modifier = Modifier.weight(1f), label = { Text("+0.1×") })
                    } }
                    BrinkWatchControlPolicy.speeds.forEach { speed -> item {
                        FilledTonalButton(onClick = { local.speed(speed) }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("${speed}×" + if (localState?.speed == speed) " · selected" else "") })
                    } }
                    item { ListHeader { Text("Audio effects") } }
                    item { FilledTonalButton(onClick = { local.effects(localState?.trimSilence != true, localState?.volumeBoost == true) },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Trim silence") },
                        secondaryLabel = { Text(if (localState?.trimSilence == true) "On" else "Off") }) }
                    item { FilledTonalButton(onClick = { local.effects(localState?.trimSilence == true, localState?.volumeBoost != true) },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Volume boost") },
                        secondaryLabel = { Text(if (localState?.volumeBoost == true) "On · where supported" else "Off") }) }
                    item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalButton(onClick = { local.volume(false) }, modifier = Modifier.weight(1f), label = { Text("Volume −") })
                        FilledTonalButton(onClick = { local.volume(true) }, modifier = Modifier.weight(1f), label = { Text("Volume +") })
                    } }
                    item { Text("Sleep timer", style = MaterialTheme.typography.titleSmall) }
                    listOf(-1, 10, 15, 30, 45, 60, 90, 0).forEach { minutes -> item {
                        FilledTonalButton(onClick = { local.sleep(minutes); nav.popBackStack() }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(when (minutes) { -1 -> "End of episode"; 0 -> "Cancel timer"; else -> "$minutes minutes" }) })
                    } }
                }
            }
        }
    }
}

@Composable
internal fun ListScreen(content: TransformingLazyColumnScope.() -> Unit) {
    val state = rememberTransformingLazyColumnState()
    val capturingScroll = androidx.compose.ui.platform.LocalScrollCaptureInProgress.current
    ScreenScaffold(scrollState = state, scrollIndicator = { if (!capturingScroll) ScrollIndicator(state) }) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun WatchIcon(id: Int, description: String? = null, modifier: Modifier = Modifier) =
    Icon(painter = painterResource(id), contentDescription = description, modifier = modifier)

@Composable
private fun HomeScreen(remote: BrinkPhoneUi, savedCount: Int, local: BrinkLocalState?,
    onPhone: () -> Unit, onUpNext: () -> Unit, onWatch: () -> Unit, onBrowse: () -> Unit, onSearch: () -> Unit,
    onDiscover: () -> Unit, onFollows: () -> Unit, onListening: () -> Unit, onLocal: () -> Unit, onSettings: () -> Unit) {
    val motion = rememberTransformationSpec()
    ListScreen {
        item {
            ListHeader(modifier = Modifier.transformedHeight(this, motion), transformation = SurfaceTransformation(motion)) {
                Text(stringResource(R.string.app_name))
            }
        }
        if (local != null) item {
            Button(onClick = onLocal, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion),
                transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_watch) },
                label = { Text(local.title.ifBlank { "On this watch" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                secondaryLabel = { Text(if (local.playing) "Playing on watch" else "Paused on watch") })
        }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_discover), icon = R.drawable.ic_search, scope = this, onClick = onDiscover) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_follows), icon = R.drawable.ic_library, scope = this, onClick = onFollows) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_listening), icon = R.drawable.ic_play, scope = this, onClick = onListening) }
        item {
            WatchCatalogRow(stringResource(R.string.brink_watch_downloads),
                stringResource(R.string.brink_watch_saved_count, savedCount, BrinkWatchStoragePolicy.MAX_EPISODES),
                R.drawable.ic_download, this, onClick = onWatch)
        }
        item { BrinkWatchSettingsLink(onSettings) }
        item {
            val state = remote.state
            Button(onClick = onPhone, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion),
                transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_phone) },
                label = { Text(state?.current?.title ?: "Phone", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                secondaryLabel = { Text(phoneLine(remote), maxLines = 1) })
        }
        if (remote.browseSupported) item {
            FilledTonalButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion),
                transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_library) },
                label = { Text(stringResource(R.string.brink_watch_phone_library)) })
        }
        if (remote.searchSupported) item {
            FilledTonalButton(onClick = onSearch, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion),
                transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_search) },
                label = { Text(stringResource(R.string.brink_watch_search_library)) })
        }
        item {
            val count = remote.state?.upNextTotal ?: 0
            FilledTonalButton(onClick = onUpNext, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion),
                transformation = SurfaceTransformation(motion), icon = { WatchIcon(R.drawable.ic_up_next) },
                label = { Text("Up Next") }, secondaryLabel = { Text(if (count == 1) "1 episode" else "$count episodes") })
        }
    }
}

private fun phoneLine(remote: BrinkPhoneUi): String = when (remote.link) {
    BrinkPhoneLink.Searching -> "Looking for your phone…"
    BrinkPhoneLink.NoPhone -> "Open Brink on your phone"
    BrinkPhoneLink.Unreachable -> "Phone not reachable"
    BrinkPhoneLink.Connected -> remote.state?.phase?.let(BrinkWatchFormat::phase) ?: "Connected"
}

@Composable
private fun rememberNow(running: Boolean): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(running, lifecycle) {
        if (running) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { now = SystemClock.elapsedRealtime(); delay(1_000) }
        }
    }
    return if (running) now else SystemClock.elapsedRealtime()
}

@Composable
private fun PhoneScreen(remote: BrinkPhoneUi, send: (BrinkRemoteCommand) -> Unit,
    saved: List<BrinkWatchEpisode>, onSave: (BrinkRemoteEpisode, Long) -> Unit) {
    val state = remote.state
    val now = rememberNow(state?.phase == BrinkRemotePhase.Playing)
    ListScreen {
        item {
            Text(state?.current?.title ?: phoneLine(remote), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
        item {
            val line = if (remote.stale(now)) "Reconnecting…" else state?.current?.showTitle ?: phoneLine(remote)
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
        }
        remote.message?.let { message -> item { Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) } }
        if (state?.current != null) {
            item {
                BrinkWatchTransport(pauses = state.phase.pauses, enabled = remote.link == BrinkPhoneLink.Connected && !remote.stale(now),
                    positionMs = remote.position(now), durationMs = state.durationMs,
                    onBack = { send(BrinkRemoteCommand.SkipBack) }, onForward = { send(BrinkRemoteCommand.SkipForward) },
                    onToggle = { send(if (state.phase.pauses) BrinkRemoteCommand.Pause else BrinkRemoteCommand.Play) })
            }
            item { PlaybackTime(remote.position(now), state.durationMs) }
            item {
                val current = requireNotNull(state.current)
                val exists = saved.any { it.id == current.id }
                FilledTonalButton(onClick = { onSave(current, remote.position(SystemClock.elapsedRealtime())) },
                    enabled = !exists && (current.downloadable || remote.peerSupported) && saved.size < BrinkWatchStoragePolicy.MAX_EPISODES,
                    modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_download) },
                    label = { Text(if (exists) "Saved on watch" else "Save current episode") })
            }
        }
    }
}

@Composable
private fun PlaybackTime(positionMs: Long, durationMs: Long) {
    val position = BrinkWatchFormat.clock(positionMs)
    val time = if (durationMs > 0) stringResource(R.string.brink_watch_playback_position, position, BrinkWatchFormat.clock(durationMs)) else position
    Text(time, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun UpNextScreen(remote: BrinkPhoneUi, saved: List<BrinkWatchEpisode>, onPhone: (String) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val state = remote.state
    val full = saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES
    ListScreen {
        item { ListHeader { Text("Up Next") } }
        remote.message?.let { message -> item { Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) } }
        val upNext = state?.upNext.orEmpty()
        if (upNext.isEmpty()) item {
            Text(if (remote.link == BrinkPhoneLink.Connected) "Up Next on your phone is empty" else phoneLine(remote),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
        }
        upNext.forEach { episode ->
            item(key = episode.id) {
                val existing = saved.firstOrNull { it.id == episode.id }
                val canSave = existing != null || ((episode.downloadable || remote.peerSupported) && !full)
                FilledTonalButton(onClick = { onEpisode(episode) }, enabled = canSave, modifier = Modifier.fillMaxWidth(),
                    icon = { WatchIcon(if (existing?.state == BrinkWatchDownloadState.Ready) R.drawable.ic_play else R.drawable.ic_download, null) },
                    label = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(if (existing == null && (episode.downloadable || remote.peerSupported) && full) "Watch is full"
                            else if (existing == null && !episode.downloadable && remote.peerSupported) "Copy phone download"
                            else BrinkWatchFormat.queued(episode, existing), maxLines = 1)
                    })
            }
        }
        if (remote.link == BrinkPhoneLink.Connected && remote.actionsSupported && upNext.isNotEmpty()) {
            item { ListHeader { Text("Play on phone") } }
            upNext.forEach { episode -> item(key = "phone-${episode.id}") {
                FilledTonalButton(onClick = { onPhone(episode.id) }, modifier = Modifier.fillMaxWidth(),
                    icon = { WatchIcon(R.drawable.ic_phone, null) }, label = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) })
            } }
        }
        val more = (state?.upNextTotal ?: 0) - upNext.size
        if (more > 0) item {
            Text("+$more more on your phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WatchScreen(saved: List<BrinkWatchEpisode>, onSettings: () -> Unit, onEpisode: (BrinkWatchEpisode) -> Unit) {
    ListScreen {
        item { ListHeader { Text("On watch") } }
        if (saved.isEmpty()) item {
            Text("Save episodes from Up Next to listen without your phone. Connect Bluetooth headphones to play.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
        }
        saved.forEach { entry ->
            item(key = entry.id) {
                FilledTonalButton(onClick = { onEpisode(entry) }, modifier = Modifier.fillMaxWidth(),
                    icon = { WatchIcon(if (entry.state == BrinkWatchDownloadState.Ready) R.drawable.ic_check else R.drawable.ic_download, null) },
                    label = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(BrinkWatchFormat.saved(entry), maxLines = 1) })
            }
        }
        item { BrinkWatchSettingsLink(onSettings) }
    }
}

@Composable
private fun EpisodeScreen(episode: BrinkWatchEpisode, message: String?, onPlay: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit,
    onPlayed: () -> Unit, onKeepWatch: () -> Unit, onUsePhone: () -> Unit, onPhone: (() -> Unit)? = null) {
    ListScreen {
        item {
            Text(episode.title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 3,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
        item {
            Text(BrinkWatchFormat.saved(episode), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        if (episode.state == BrinkWatchDownloadState.Downloading && episode.totalBytes > 0) item {
            LinearProgressIndicator(progress = { episode.progress }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        if (episode.state == BrinkWatchDownloadState.Ready) item {
            Button(onClick = onPlay, modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_play, null) },
                label = { Text(if (episode.positionMs > 0 && !episode.completed) "Resume" else "Play") })
        }
        if (onPhone != null) item {
            FilledTonalButton(onClick = onPhone, modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_phone, null) },
                label = { Text(if (episode.resumeMs > 0) "Continue on phone" else "Play on phone") })
        }
        message?.let { item { Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) } }
        when (episode.syncStatus) {
            club.cred.brink.wear.protocol.BrinkPeerStatus.Conflict -> {
                item { Text("This episode changed on both devices. Choose the position to keep.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                item { FilledTonalButton(onClick = onKeepWatch, modifier = Modifier.fillMaxWidth(), label = { Text("Keep watch position") }) }
                item { FilledTonalButton(onClick = onUsePhone, modifier = Modifier.fillMaxWidth(), label = { Text("Use phone position") }) }
            }
            club.cred.brink.wear.protocol.BrinkPeerStatus.Busy -> item { Text("Sync will continue after phone playback pauses.", style = MaterialTheme.typography.bodySmall) }
            club.cred.brink.wear.protocol.BrinkPeerStatus.Missing -> item { Text("This episode is no longer in the phone library. Your watch copy is kept.", style = MaterialTheme.typography.bodySmall) }
            else -> Unit
        }
        if (episode.state == BrinkWatchDownloadState.Failed) item {
            FilledTonalButton(onClick = onRetry, modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_download, null) },
                label = { Text("Try again") })
        }
        item { FilledTonalButton(onClick = onPlayed, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (episode.completed) "Mark unplayed on watch" else "Mark played on watch") }) }
        item {
            FilledTonalButton(onClick = onDelete, modifier = Modifier.fillMaxWidth(), icon = { WatchIcon(R.drawable.ic_delete, null) },
                label = { Text(if (episode.state.pending) "Cancel" else "Remove from watch") },
                colors = ButtonDefaults.filledTonalButtonColors())
        }
    }
}

@Composable
private fun LocalPlayerScreen(state: BrinkLocalState?, local: BrinkLocalPlayer, message: String?, canHandoff: Boolean,
    onPhone: (String, Long) -> Unit, options: () -> Unit) {
    ListScreen {
        item {
            Text(state?.title?.ifBlank { null } ?: "Nothing playing on the watch", style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
        if (state != null) {
            item {
                Text(state.showTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            }
            item {
                BrinkWatchTransport(state.playing, true, state.positionMs, state.durationMs, local::back, local::toggle, local::forward)
            }
            item { PlaybackTime(state.positionMs, state.durationMs) }
            if (state.playbackError) item { Text(stringResource(R.string.brink_watch_stream_error), style = MaterialTheme.typography.bodySmall) }
            if (state.seekable && state.durationMs > 0) item {
                val fraction = (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
                val label = stringResource(R.string.brink_watch_seek)
                Slider(value = fraction, onValueChange = { local.seekTo(state.id, (it.toDouble() * state.durationMs).toLong()) },
                    steps = 19, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
            }
            message?.let { item { Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) } }
            if (canHandoff) item {
                FilledTonalButton(onClick = { onPhone(state.id, state.positionMs) }, modifier = Modifier.fillMaxWidth(),
                    icon = { WatchIcon(R.drawable.ic_phone, null) }, label = { Text("Continue on phone") })
            }
            item { FilledTonalButton(onClick = options, modifier = Modifier.fillMaxWidth(),
                label = { Text("${state.speed}× · Sleep timer") }, secondaryLabel = { Text(when {
                    state.sleepUntil == -1L -> "At end of episode"
                    state.sleepUntil > 0 -> "${((state.sleepUntil - System.currentTimeMillis()).coerceAtLeast(0) + 59_999) / 60_000} minutes left"
                    else -> "Timer off"
                }) }) }
        }
    }
}
