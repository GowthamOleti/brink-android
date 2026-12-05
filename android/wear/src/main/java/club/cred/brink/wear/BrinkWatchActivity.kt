package club.cred.brink.wear

import android.net.Uri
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
                val tones = rememberWatchTones(rememberWatchShow(catalog, id))
                if (episode == null) LaunchedEffect(Unit) { nav.popBackStack() }
                else BrinkWatchArtworkTheme(tones) { EpisodeScreen(episode,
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
                    canHandoff = companion && remote.link == BrinkPhoneLink.Connected && remote.actionsSupported,
                    onPhone = { id, position -> local.pauseIfPlaying(id); phone.handoff(id, position) },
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
internal fun WatchIcon(id: Int, description: String? = null, modifier: Modifier = Modifier) =
    Icon(painter = painterResource(id), contentDescription = description, modifier = modifier)

@Composable
private fun HomeScreen(remote: BrinkPhoneUi, savedCount: Int, local: BrinkLocalState?,
    onPhone: () -> Unit, onUpNext: () -> Unit, onWatch: () -> Unit, onBrowse: () -> Unit, onSearch: () -> Unit,
    onDiscover: () -> Unit, onFollows: () -> Unit, onListening: () -> Unit, onLocal: () -> Unit, onSettings: () -> Unit) {
    ListScreen {
        WatchHeader(R.string.app_name)
        // Most relevant first: whatever is playing now is the one filled row on the screen.
        if (local != null) item {
            WatchCatalogRow(local.title.ifBlank { "On this watch" }, if (local.playing) "Playing on watch" else "Paused on watch",
                R.drawable.ic_watch, this, primary = true, onClick = onLocal)
        }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_discover), icon = R.drawable.ic_search, scope = this, onClick = onDiscover) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_follows), icon = R.drawable.ic_library, scope = this, onClick = onFollows) }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_listening), icon = R.drawable.ic_play, scope = this, onClick = onListening) }
        item {
            WatchCatalogRow(stringResource(R.string.brink_watch_downloads),
                stringResource(R.string.brink_watch_saved_count, savedCount, BrinkWatchStoragePolicy.MAX_EPISODES),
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
        item {
            val count = remote.state?.upNextTotal ?: 0
            WatchCatalogRow("Up Next", if (count == 1) "1 episode" else "$count episodes", R.drawable.ic_up_next, this, onClick = onUpNext)
        }
        item { BrinkWatchSettingsLink(this, onSettings) }
    }
}

@Composable
private fun UpNextScreen(remote: BrinkPhoneUi, saved: List<BrinkWatchEpisode>, onPhone: (String) -> Unit, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val state = remote.state
    val full = saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES
    ListScreen {
        WatchHeader("Up Next")
        remote.message?.let { watchNote(it) }
        val upNext = state?.upNext.orEmpty()
        if (upNext.isEmpty()) watchNote(if (remote.link == BrinkPhoneLink.Connected) "Up Next on your phone is empty" else phoneLine(remote))
        upNext.forEach { episode ->
            item(key = episode.id) {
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
        if (remote.link == BrinkPhoneLink.Connected && remote.actionsSupported && upNext.isNotEmpty()) {
            WatchHeader(R.string.brink_watch_play_on_phone)
            upNext.forEach { episode -> item(key = "phone-${episode.id}") {
                WatchCatalogRow(episode.title, icon = R.drawable.ic_phone, scope = this) { onPhone(episode.id) }
            } }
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
private fun EpisodeScreen(episode: BrinkWatchEpisode, message: String?, onPlay: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit,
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
