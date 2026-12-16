package club.cred.brink.wear

import android.net.Uri
import club.cred.brink.BrinkDevices
import club.cred.brink.displayTime
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BrinkWatchActivity : ComponentActivity() {
    private lateinit var phone: BrinkPhoneRemote
    private lateinit var local: BrinkLocalPlayer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phone = BrinkPhoneRemote(this)
        local = BrinkLocalPlayer(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                BrinkWatchCloud.listen(applicationContext)
            }
        }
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
        BrinkWatchCloud.syncNow(this)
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
    val queue = (context.applicationContext as BrinkWatchApplication).queue
    val replicas by queue.replicas.collectAsStateWithLifecycle()
    val remote by phone.state.collectAsStateWithLifecycle()
    val saved by library.entries.collectAsStateWithLifecycle()
    val pending = BrinkWatchQueue.resolve(replicas, saved)
    val localState by local.state.collectAsStateWithLifecycle()
    val browse by phone.browseState.collectAsStateWithLifecycle()
    val currentEntry by nav.currentBackStackEntryFlow.collectAsStateWithLifecycle(initialValue = nav.currentBackStackEntry)
    fun openBrowse(node: String, title: String) = nav.navigate("browse/${Uri.encode(node)}/${Uri.encode(title)}")
    fun openPodcast(podcast: WatchPodcast) =
        nav.navigate("show/${Uri.encode(podcast.feed)}/${Uri.encode(podcast.title)}?art=${Uri.encode(podcast.artwork)}")
    fun openEpisode(episode: WatchPodcastEpisode) {
        coroutine.launch {
            try {
                withContext(Dispatchers.IO) { catalog.remember(episode) }
                nav.navigate("standalone/${Uri.encode(episode.id)}")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { android.widget.Toast.makeText(context, R.string.brink_watch_episode_missing, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    fun playDownload(episode: BrinkWatchEpisode) {
        coroutine.launch {
            val position = if (episode.id.startsWith("resume:")) withContext(Dispatchers.IO) {
                catalog.position(episode.id).resumeMs
            } else episode.resumeMs
            if (library.find(episode.id)?.replica != episode.replica) return@launch
            local.play(episode.id, position, episode.replica)
            nav.navigate(Routes.PLAYER)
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
                val revision by catalog.revision.collectAsStateWithLifecycle()
                val currentId = localState?.id
                val recent by androidx.compose.runtime.produceState<WatchContinue?>(null, revision, currentId) {
                    value = withContext(Dispatchers.IO) {
                        try { catalog.recentUnfinished(currentId) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }
                HomeScreen(remote, saved, localState, recent, pending.size, onResume = { id, position, replica ->
                    local.play(id, position, replica)
                    nav.navigate(Routes.PLAYER)
                }, onDevices = { nav.navigate("devices") }, onPhone = { nav.navigate(Routes.PHONE) },
                    onUpNext = { nav.navigate(Routes.UP_NEXT) }, onWatch = { nav.navigate(Routes.WATCH) },
                    onBrowse = { openBrowse(BrinkWearProtocol.BROWSE_ROOT, libraryTitle) }, onSearch = search,
                    onDiscover = { nav.navigate(Routes.DISCOVER) }, onFollows = { nav.navigate(Routes.FOLLOWS) },
                    onListening = { nav.navigate(Routes.LISTENING) },
                    onLocal = { nav.navigate(Routes.PLAYER) }, onSettings = { nav.navigate(Routes.SETTINGS) })
            }
            composable("devices") {
                val devices by BrinkDevices.state.collectAsStateWithLifecycle()
                ListScreen {
                    watchNote("Devices", emphasis = true)
                    if (devices.message.isNotBlank()) watchNote(devices.message)
                    if (devices.peers.size < 2) watchNote("Open Brink on another device with the same account.")
                    devices.peers.forEach { peer ->
                        val name = if (devices.self == peer.id) "This watch" else peer.name
                        item(key = peer.id) { WatchNoteText("$name · ${peer.status(peer.displayTime())}") }
                        if (peer.title.isNotEmpty()) watchNote(peer.title, emphasis = true)
                        devices.actions(peer).forEach { action ->
                            item { WatchCatalogRow(action.label, scope = this, primary = action.to == devices.self,
                                onClick = { BrinkDevices.control(action) }) }
                        }
                    }
                }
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
            composable("show/{feed}/{title}?art={art}",
                arguments = listOf(androidx.navigation.navArgument("art") { defaultValue = "" })) { entry ->
                val feed = entry.arguments?.getString("feed")?.let(::watchHttps)
                val art = entry.arguments?.getString("art")?.let(::watchHttps).orEmpty()
                if (feed != null) BrinkWatchFeed(WatchPodcast(feed, entry.arguments?.getString("title") ?: feed, artwork = art), catalog, ::openEpisode)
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
                PhoneScreen(remote, phone::send, saved, onTakeOver = { copy ->
                    phone.takeOver(copy.id, ready = {
                        withContext(Dispatchers.IO) {
                            library.find(copy.id)?.let { it.replica == copy.replica && BrinkWatchQueue.eligible(it) } == true &&
                                library.audioFile(copy.id).length() > 0
                        }
                    }) { position, upcoming ->
                        queue.continueFromPhone(copy, upcoming)
                        local.play(copy.id, position, copy.replica, exact = true)
                        nav.navigate(Routes.PLAYER)
                    }
                }, onSave = { episode, position -> BrinkWatchDownloads.save(context, episode, position, phoneTransfer = remote.peerSupported) })
            }
            composable(Routes.UP_NEXT) {
                val context = androidx.compose.ui.platform.LocalContext.current
                UpNextScreen(remote, saved, pending, ::openDownload, ::playDownload, phone::queueAction, catalog, ::openEpisode) { episode ->
                    val existing = saved.firstOrNull { it.id == episode.id }
                    if (existing != null && BrinkWatchQueue.eligible(existing)) playDownload(existing)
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
                val tones = rememberWatchTones(rememberWatchShow(catalog, id))
                if (episode == null) LaunchedEffect(Unit) { nav.popBackStack() }
                else BrinkWatchArtworkTheme(tones) { EpisodeScreen(episode,
                    queue = queue, queueIndex = pending.indexOfFirst { it.replica == episode.replica },
                    onQueueEdit = { action ->
                        if (standalone && BrinkWatchCloud.connected(context)) {
                            (context.applicationContext as BrinkWatchApplication).checkpoints.launch {
                                val entry = catalog.episode(episode.id) ?: return@launch
                                if (catalog.editQueue(entry, action)) BrinkWatchCloud.syncNow(context)
                            }
                        }
                    },
                    current = localState?.id == episode.id,
                    message = remote.message.takeUnless { standalone },
                    onPlay = { playDownload(episode) },
                    onRetry = { BrinkWatchDownloads.retry(context, episode.id) },
                    onPlayed = {
                        if (episode.completed) library.markUnplayed(episode.id)
                        else { queue.remove(episode.replica); local.forget(episode.id); library.markCompleted(episode.id) }
                        if (standalone) coroutine.launch(Dispatchers.IO) {
                            catalog.record(episode.id, 0, !episode.completed, System.currentTimeMillis())
                            BrinkWatchCloud.changed(context)
                        }
                    },
                    onPhone = if (!standalone && remote.link == BrinkPhoneLink.Connected && remote.actionsSupported) ({
                        val position = localState?.takeIf { it.id == episode.id }?.positionMs ?: episode.resumeMs
                        phone.handoff(episode.id, local.pauseForHandoff(episode.id, position))
                    }) else null,
                    onKeepWatch = { local.resolveConflict(episode, true) }, onUsePhone = { local.resolveConflict(episode, false) },
                    onDelete = {
                        queue.remove(episode.replica); local.forget(episode.id); library.remove(episode.id)
                        if (standalone) coroutine.launch(Dispatchers.IO) { catalog.unpin(episode.id) }
                        nav.popBackStack()
                    }) }
            }
            composable(Routes.PLAYER) {
                // The player and its settings take the playing show's artwork colours.
                BrinkWatchArtworkTheme(rememberWatchTones(rememberWatchShow(catalog, localState?.id))) { LocalPlayerScreen(localState, local, options = { nav.navigate(Routes.OPTIONS) }) }
            }
            composable(Routes.SETTINGS) {
                BrinkWatchSettingsScreen(remote, saved.any { !it.id.startsWith("resume:") }) { nav.navigate(Routes.CLOUD) }
            }
            composable(Routes.CLOUD) { BrinkWatchCloudScreen() }
            composable(Routes.OPTIONS) {
                val companion = localState?.id?.startsWith("resume:") != true
                BrinkWatchArtworkTheme(rememberWatchTones(rememberWatchShow(catalog, localState?.id))) { PlayerOptionsScreen(localState, local, remote.message.takeIf { companion },
                    nextTitle = pending.firstOrNull()?.title, onQueue = { nav.navigate(Routes.UP_NEXT) },
                    canHandoff = companion && remote.link == BrinkPhoneLink.Connected && remote.actionsSupported,
                    onPhone = { id, position -> phone.handoff(id, local.pauseForHandoff(id, position)) },
                    onTimerSet = { nav.popBackStack() }) }
            }
        }
    }
}

/** The watch-catalog show behind an episode id. Phone library episodes carry no feed, so they stay monochrome. */
@Composable
private fun rememberWatchShow(catalog: BrinkWatchCatalogStore, id: String?): WatchPodcast? {
    val show by androidx.compose.runtime.produceState<WatchPodcast?>(null, id) {
        value = id?.takeIf { it.startsWith("resume:") }?.let { withContext(Dispatchers.IO) { runCatching { catalog.episode(it)?.podcast }.getOrNull() } }
    }
    return show
}

@Composable
internal fun WatchIcon(id: Int, modifier: Modifier = Modifier, description: String? = null) =
    Icon(painter = painterResource(id), contentDescription = description, modifier = modifier)

@Composable
private fun HomeScreen(remote: BrinkPhoneUi, saved: List<BrinkWatchEpisode>, local: BrinkLocalState?,
    recent: WatchContinue?, queued: Int, onResume: (String, Long, String?) -> Unit,
    onDevices: () -> Unit, onPhone: () -> Unit, onUpNext: () -> Unit, onWatch: () -> Unit, onBrowse: () -> Unit, onSearch: () -> Unit,
    onDiscover: () -> Unit, onFollows: () -> Unit, onListening: () -> Unit, onLocal: () -> Unit, onSettings: () -> Unit) {
    ListScreen {
        WatchHeader(R.string.app_name)
        // Most relevant first: whatever is playing now is the one filled row on the screen.
        if (local != null) item {
            WatchCatalogRow(local.title.ifBlank { "On this watch" }, if (local.playing) "Playing on watch" else "Paused on watch",
                R.drawable.ic_watch, this, primary = true, onClick = onLocal)
        }
        item { WatchCatalogRow("Devices", "Control or transfer", R.drawable.ic_phone, this, onClick = onDevices) }
        val resume = watchResume(recent, saved, local?.id)
        if (resume != null) item(key = "resume-${resume.id}") {
            WatchCatalogRow(resume.title,
                stringResource(R.string.brink_watch_resume) + " · " + BrinkWatchFormat.clock(resume.position),
                if (resume.replica != null) R.drawable.ic_download else R.drawable.ic_play, this) {
                onResume(resume.id, resume.position, resume.replica)
            }
        }
        item {
            val phone = remote.state?.upNextTotal ?: 0
            WatchCatalogRow(stringResource(R.string.watch_up_next), stringResource(R.string.watch_queue_count, queued, phone),
                R.drawable.ic_up_next, this, onClick = onUpNext)
        }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_discover), icon = R.drawable.ic_search, scope = this, onClick = onDiscover) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_follows), icon = R.drawable.ic_library, scope = this, onClick = onFollows) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_listening), icon = R.drawable.ic_play, scope = this, onClick = onListening) }
        item {
            WatchCatalogRow(stringResource(R.string.brink_watch_downloads),
                stringResource(R.string.brink_watch_saved_count, saved.size, BrinkWatchStoragePolicy.MAX_EPISODES),
                R.drawable.ic_download, this, onClick = onWatch)
        }
        item {
            WatchCatalogRow(remote.state?.current?.title ?: "Phone", phoneLine(remote), R.drawable.ic_phone, this,
                primary = local == null && remote.state?.phase?.pauses == true, onClick = onPhone)
        }
        if (remote.browseSupported) item {
            WatchCatalogRow(stringResource(R.string.brink_watch_phone_library), icon = R.drawable.ic_library, scope = this, onClick = onBrowse)
        }
        if (remote.searchSupported) item {
            WatchCatalogRow(stringResource(R.string.brink_watch_search_library), icon = R.drawable.ic_search, scope = this, onClick = onSearch)
        }
        item { BrinkWatchSettingsLink(this, onSettings) }
    }
}

@Composable
private fun UpNextScreen(remote: BrinkPhoneUi, saved: List<BrinkWatchEpisode>, pending: List<BrinkWatchEpisode>,
    open: (BrinkWatchEpisode) -> Unit, play: (BrinkWatchEpisode) -> Unit, onPhone: (String, String) -> Unit,
    catalog: BrinkWatchCatalogStore, openShared: (WatchPodcastEpisode) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val state = remote.state
    val full = saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES
    val canControl = remote.link == BrinkPhoneLink.Connected && remote.actionsSupported &&
        (state?.current != null || remote.queueSupported)
    var selected by rememberSaveable(state?.current?.id) { mutableStateOf<String?>(null) }
    var phoneTarget by rememberSaveable { mutableStateOf(false) }
    val connected = BrinkWatchCloud.connected(androidx.compose.ui.platform.LocalContext.current)
    val revision by catalog.queueRevision.collectAsStateWithLifecycle()
    var offset by rememberSaveable { mutableStateOf(0) }
    val shared by androidx.compose.runtime.produceState<List<WatchPodcastEpisode>?>(null, connected, revision, offset) {
        if (connected) value = withContext(Dispatchers.IO) { catalog.sharedQueue(offset) }
    }
    ListScreen {
        WatchHeader(R.string.watch_up_next)
        if (connected) {
            WatchHeader(R.string.watch_shared_queue)
            val size = BrinkWatchCatalog.PAGE_SIZE
            if (offset > 0) item {
                WatchCatalogRow(stringResource(R.string.brink_watch_previous_page), icon = R.drawable.ic_up_next,
                    scope = this) { offset = (offset - size).coerceAtLeast(0) }
            }
            if (shared?.isEmpty() == true) watchNote(R.string.watch_shared_empty)
            shared.orEmpty().take(size).forEach { episode -> item(key = "shared-${episode.id}") {
                WatchCatalogRow(episode.title, episode.podcast.title, R.drawable.ic_up_next, this) { openShared(episode) }
            } }
            if (shared.orEmpty().size > size) item {
                WatchCatalogRow(stringResource(R.string.brink_watch_next_page), icon = R.drawable.ic_up_next,
                    scope = this) { offset += size }
            }
        }
        WatchHeader(R.string.watch_local_queue)
        if (pending.isEmpty()) watchNote(R.string.watch_queue_empty)
        pending.firstOrNull()?.let { first -> item {
            WatchCatalogRow(stringResource(R.string.brink_watch_play), first.title, R.drawable.ic_play,
                this, primary = true, detailLines = 2) { play(first) }
        } }
        pending.forEach { entry -> item(key = "local-${entry.replica}") {
            WatchCatalogRow(entry.title, BrinkWatchFormat.saved(entry), R.drawable.ic_watch, this) { open(entry) }
        } }
        WatchHeader(R.string.watch_phone_queue)
        remote.message?.let { watchNote(it) }
        val upNext = state?.upNext.orEmpty()
        if (upNext.isEmpty()) watchNote(if (remote.link == BrinkPhoneLink.Connected) "Up Next on your phone is empty" else phoneLine(remote))
        if (canControl && upNext.isNotEmpty()) item {
            WatchCatalogRow(stringResource(if (phoneTarget) R.string.brink_watch_play_on_phone else R.string.watch_save_play),
                stringResource(R.string.watch_switch_target), if (phoneTarget) R.drawable.ic_phone else R.drawable.ic_watch,
                this, detailLines = 2) { selected = null; phoneTarget = !phoneTarget }
        }
        upNext.forEach { episode ->
            if (canControl && phoneTarget) {
                fun act(path: String) { selected = null; onPhone(episode.id, path) }
                item(key = "phone-${episode.id}") {
                    WatchCatalogRow(episode.title, episode.showTitle, R.drawable.ic_phone, this) {
                        if (!remote.queueSupported) act(BrinkWearProtocol.PLAY_EPISODE_PATH)
                        else selected = episode.id.takeUnless { it == selected }
                    }
                }
                if (selected == episode.id && remote.queueSupported) {
                    item { WatchCatalogRow(stringResource(R.string.brink_watch_play_on_phone), icon = R.drawable.ic_play,
                        scope = this, primary = true) { act(BrinkWearProtocol.PLAY_EPISODE_PATH) } }
                    if (state?.current != null && episode != upNext.first()) item {
                        WatchCatalogRow(stringResource(R.string.watch_play_next), icon = R.drawable.ic_up_next,
                            scope = this) { act(BrinkWearProtocol.NEXT_PATH) }
                    }
                    item { WatchCatalogRow(stringResource(R.string.watch_queue_remove), icon = R.drawable.ic_up_next,
                        scope = this) { act(BrinkWearProtocol.REMOVE_PATH) } }
                }
            } else item(key = episode.id) {
                val existing = saved.firstOrNull { it.id == episode.id }
                val canSave = existing != null || ((episode.downloadable || remote.peerSupported) && !full)
                WatchCatalogRow(episode.title,
                    if (existing == null && (episode.downloadable || remote.peerSupported) && full) "Watch is full"
                    else if (existing == null && !episode.downloadable && remote.peerSupported) "Copy phone download"
                    else BrinkWatchFormat.queued(episode, existing),
                    if (existing?.state == BrinkWatchDownloadState.Ready) R.drawable.ic_play else R.drawable.ic_download,
                    this, enabled = canSave) { onEpisode(episode) }
            }
        }
        val more = (state?.upNextTotal ?: 0) - upNext.size
        if (more > 0) watchNote("+$more more on your phone")
    }
}

@Composable
private fun WatchScreen(saved: List<BrinkWatchEpisode>, onSettings: () -> Unit, onEpisode: (BrinkWatchEpisode) -> Unit) {
    ListScreen {
        WatchHeader(R.string.brink_watch_downloads)
        if (saved.isEmpty()) watchNote("Save episodes from Up Next to listen without your phone. Connect Bluetooth headphones to play.")
        saved.forEach { entry ->
            item(key = entry.id) {
                WatchCatalogRow(entry.title, BrinkWatchFormat.saved(entry),
                    if (entry.state == BrinkWatchDownloadState.Ready) R.drawable.ic_check else R.drawable.ic_download, this) { onEpisode(entry) }
            }
        }
        item { BrinkWatchSettingsLink(this, onSettings) }
    }
}

@Composable
private fun EpisodeScreen(episode: BrinkWatchEpisode, queue: BrinkWatchQueue, queueIndex: Int, current: Boolean,
    onQueueEdit: (String) -> Unit,
    message: String?, onPlay: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit,
    onPlayed: () -> Unit, onKeepWatch: () -> Unit, onUsePhone: () -> Unit, onPhone: (() -> Unit)? = null) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val ready = episode.state == BrinkWatchDownloadState.Ready
    val failed = episode.state == BrinkWatchDownloadState.Failed
    val edge: (@Composable BoxScope.() -> Unit)? = when {
        ready -> ({ WatchEdgeButton(stringResource(if (episode.positionMs > 0 && !episode.completed) R.string.brink_watch_resume else R.string.brink_watch_play),
            R.drawable.ic_play, onClick = onPlay) })
        failed -> ({ WatchEdgeButton(stringResource(R.string.brink_watch_try_again), R.drawable.ic_download, onClick = onRetry) })
        else -> null
    }
    ListScreen(edgeButton = edge) {
        WatchHeader(episode.title)
        watchNote(BrinkWatchFormat.saved(episode))
        if (episode.state == BrinkWatchDownloadState.Downloading && episode.totalBytes > 0) item {
            LinearProgressIndicator(progress = { episode.progress }, modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkWatchScreen.textMargin()))
        }
        if (!current && BrinkWatchQueue.eligible(episode)) {
            if (queueIndex != 0) item {
                WatchCatalogRow(stringResource(R.string.watch_play_next), icon = R.drawable.ic_up_next, scope = this) {
                    queue.add(episode, first = true)
                    onQueueEdit("first")
                }
            }
            item {
                WatchCatalogRow(stringResource(if (queueIndex >= 0) R.string.watch_queue_remove else R.string.watch_play_last),
                    icon = R.drawable.ic_up_next, scope = this) {
                    if (queueIndex >= 0) queue.remove(episode.replica) else queue.add(episode, first = false)
                    onQueueEdit(if (queueIndex >= 0) "remove" else "last")
                }
            }
        }
        if (onPhone != null) item {
            WatchCatalogRow(stringResource(if (episode.resumeMs > 0) R.string.brink_watch_continue_on_phone else R.string.brink_watch_play_on_phone),
                icon = R.drawable.ic_phone, scope = this, onClick = onPhone)
        }
        message?.let { watchNote(it) }
        when (episode.syncStatus) {
            club.cred.brink.wear.protocol.BrinkPeerStatus.Conflict -> {
                watchNote("This episode changed on both devices. Choose the position to keep.")
                item { WatchCatalogRow("Keep watch position", icon = R.drawable.ic_watch, scope = this, onClick = onKeepWatch) }
                item { WatchCatalogRow("Use phone position", icon = R.drawable.ic_phone, scope = this, onClick = onUsePhone) }
            }
            club.cred.brink.wear.protocol.BrinkPeerStatus.Busy -> watchNote("Sync will continue after phone playback pauses.")
            club.cred.brink.wear.protocol.BrinkPeerStatus.Missing -> watchNote("This episode is no longer in the phone library. Your watch copy is kept.")
            else -> Unit
        }
        item { WatchCatalogRow(stringResource(if (episode.completed) R.string.brink_watch_mark_unplayed else R.string.brink_watch_mark_played),
            icon = R.drawable.ic_check, scope = this, onClick = onPlayed) }
        item {
            WatchCatalogRow(stringResource(if (episode.state.pending) R.string.brink_watch_cancel_download else R.string.brink_watch_remove),
                icon = R.drawable.ic_delete, scope = this) {
                // Cancelling an unfinished download loses nothing; deleting a finished one asks first.
                if (episode.state.pending) onDelete() else confirmRemove = true
            }
        }
    }
    AlertDialog(
        visible = confirmRemove,
        onDismissRequest = { confirmRemove = false },
        icon = { WatchIcon(R.drawable.ic_delete) },
        title = { Text(stringResource(R.string.brink_watch_remove_title), textAlign = TextAlign.Center) },
        text = { Text(stringResource(R.string.brink_watch_remove_body), textAlign = TextAlign.Center) },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            confirmRemove = false
            onDelete()
        }) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmRemove = false }) },
    )
}
