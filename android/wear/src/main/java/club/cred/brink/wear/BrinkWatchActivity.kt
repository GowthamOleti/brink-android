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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkWearProtocol
import kotlinx.coroutines.delay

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
}

@Composable
private fun BrinkWatchApp(phone: BrinkPhoneRemote, local: BrinkLocalPlayer, library: BrinkWatchLibrary, initialRoute: String) {
    val nav = rememberSwipeDismissableNavController()
    val remote by phone.state.collectAsStateWithLifecycle()
    val saved by library.entries.collectAsStateWithLifecycle()
    val localState by local.state.collectAsStateWithLifecycle()
    val browse by phone.browseState.collectAsStateWithLifecycle()
    val currentEntry by nav.currentBackStackEntryFlow.collectAsStateWithLifecycle(initialValue = nav.currentBackStackEntry)
    AppScaffold {
        SwipeDismissableNavHost(navController = nav, startDestination = initialRoute) {
            composable(Routes.HOME) {
                HomeScreen(remote, saved.size, localState, onPhone = { nav.navigate(Routes.PHONE) },
                    onUpNext = { nav.navigate(Routes.UP_NEXT) }, onWatch = { nav.navigate(Routes.WATCH) },
                    onBrowse = { nav.navigate("browse/${Uri.encode(BrinkWearProtocol.BROWSE_ROOT)}") },
                    onLocal = { nav.navigate(Routes.PLAYER) })
            }
            composable("browse/{node}") { entry ->
                val node = entry.arguments?.getString("node")?.let(Uri::decode) ?: BrinkWearProtocol.BROWSE_ROOT
                val context = androidx.compose.ui.platform.LocalContext.current
                LaunchedEffect(node, currentEntry) { if (currentEntry == entry) phone.browse(node) }
                BrinkWatchBrowseScreen(browse.takeIf { it.request?.parentId == node }, saved, remote.peerSupported,
                    onFolder = { nav.navigate("browse/${Uri.encode(it)}") },
                    onPage = { phone.browse(node, it) }, onEpisode = { episode ->
                        val existing = saved.firstOrNull { it.id == episode.id }
                        if (existing != null) nav.navigate("${Routes.EPISODE}/${Uri.encode(existing.id)}")
                        else BrinkWatchDownloads.save(context, episode, phoneTransfer = remote.peerSupported)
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
                WatchScreen(saved) { nav.navigate("${Routes.EPISODE}/${Uri.encode(it.id)}") }
            }
            composable("${Routes.EPISODE}/{id}") { entry ->
                val id = entry.arguments?.getString("id")?.let(Uri::decode)
                val episode = saved.firstOrNull { it.id == id }
                val context = androidx.compose.ui.platform.LocalContext.current
                if (episode == null) LaunchedEffect(Unit) { nav.popBackStack() }
                else EpisodeScreen(episode,
                    message = remote.message,
                    onPlay = { local.play(episode); nav.navigate(Routes.PLAYER) { popUpTo(Routes.WATCH) } },
                    onRetry = { BrinkWatchDownloads.retry(context, episode.id) },
                    onPlayed = {
                        if (episode.completed) library.markUnplayed(episode.id)
                        else { local.forget(episode.id); library.markCompleted(episode.id) }
                    },
                    onPhone = if (remote.link == BrinkPhoneLink.Connected && remote.actionsSupported) ({
                        val position = localState?.takeIf { it.id == episode.id }?.positionMs ?: episode.resumeMs
                        local.pauseIfPlaying(episode.id); phone.handoff(episode.id, position)
                    }) else null,
                    onKeepWatch = { local.resolveConflict(episode, true) }, onUsePhone = { local.resolveConflict(episode, false) },
                    onDelete = { local.forget(episode.id); library.remove(episode.id); nav.popBackStack() })
            }
            composable(Routes.PLAYER) {
                LocalPlayerScreen(localState, local, remote.message, remote.link == BrinkPhoneLink.Connected && remote.actionsSupported,
                    onPhone = { id, position -> local.pauseIfPlaying(id); phone.handoff(id, position) },
                    options = { nav.navigate(Routes.OPTIONS) })
            }
            composable(Routes.OPTIONS) {
                val context = androidx.compose.ui.platform.LocalContext.current
                var syncEnabled by remember { androidx.compose.runtime.mutableStateOf(BrinkWatchSync.enabled(context)) }
                ListScreen {
                    item { ListHeader { Text("Watch playback") } }
                    item { FilledTonalButton(onClick = { syncEnabled = !syncEnabled; BrinkWatchSync.setEnabled(context, syncEnabled) },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Automatic phone sync") }, secondaryLabel = { Text(if (syncEnabled) "On" else "Off") }) }
                    item { FilledTonalButton(onClick = { BrinkWatchSync.syncNow(context) }, modifier = Modifier.fillMaxWidth(), label = { Text("Sync now") }) }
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
internal fun ListScreen(content: ScalingLazyListScope.() -> Unit) {
    val state = rememberScalingLazyListState()
    ScreenScaffold(scrollState = state) { padding ->
        ScalingLazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun Icon(id: Int, description: String?, modifier: Modifier = Modifier) =
    Icon(painter = painterResource(id), contentDescription = description, modifier = modifier)

@Composable
private fun HomeScreen(remote: BrinkPhoneUi, savedCount: Int, local: BrinkLocalState?,
    onPhone: () -> Unit, onUpNext: () -> Unit, onWatch: () -> Unit, onBrowse: () -> Unit, onLocal: () -> Unit) {
    ListScreen {
        item { ListHeader { Text("Brink") } }
        if (local != null) item {
            Button(onClick = onLocal, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_watch, null) },
                label = { Text(local.title.ifBlank { "On this watch" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                secondaryLabel = { Text(if (local.playing) "Playing on watch" else "Paused on watch") })
        }
        item {
            val state = remote.state
            Button(onClick = onPhone, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_phone, null) },
                label = { Text(state?.current?.title ?: "Phone", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                secondaryLabel = { Text(phoneLine(remote), maxLines = 1) })
        }
        item {
            val count = remote.state?.upNextTotal ?: 0
            FilledTonalButton(onClick = onUpNext, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_up_next, null) },
                label = { Text("Up Next") }, secondaryLabel = { Text(if (count == 1) "1 episode" else "$count episodes") })
        }
        item {
            FilledTonalButton(onClick = onWatch, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_watch, null) },
                label = { Text("On watch") }, secondaryLabel = { Text("$savedCount of ${BrinkWatchStoragePolicy.MAX_EPISODES} saved") })
        }
        if (remote.browseSupported) item {
            FilledTonalButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_phone, null) },
                label = { Text("Phone library") }, secondaryLabel = { Text("Podcasts, playlists and liked episodes") })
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
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(running) {
        while (running) { delay(1_000); now = SystemClock.elapsedRealtime() }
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
                val current = requireNotNull(state.current)
                val exists = saved.any { it.id == current.id }
                FilledTonalButton(onClick = { onSave(current, remote.position(SystemClock.elapsedRealtime())) },
                    enabled = !exists && (current.downloadable || remote.peerSupported) && saved.size < BrinkWatchStoragePolicy.MAX_EPISODES,
                    modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_download, null) },
                    label = { Text(if (exists) "Saved on watch" else "Save current episode") },
                    secondaryLabel = { Text("Uses your phone’s saved copy when available") })
            }
            item {
                val position = remote.position(now)
                val progress = if (state.durationMs > 0) position.toFloat() / state.durationMs else 0f
                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }
            item {
                Text("${BrinkWatchFormat.clock(remote.position(now))} / ${BrinkWatchFormat.clock(state.durationMs)}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                TransportRow(pauses = state.phase.pauses, enabled = remote.link == BrinkPhoneLink.Connected,
                    onBack = { send(BrinkRemoteCommand.SkipBack) }, onForward = { send(BrinkRemoteCommand.SkipForward) },
                    onToggle = { send(if (state.phase.pauses) BrinkRemoteCommand.Pause else BrinkRemoteCommand.Play) })
            }
        }
    }
}

@Composable
private fun TransportRow(pauses: Boolean, enabled: Boolean, onBack: () -> Unit, onToggle: () -> Unit, onForward: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = onBack, enabled = enabled) { Icon(R.drawable.ic_skip_back, "Skip back") }
        FilledIconButton(onClick = onToggle, enabled = enabled, modifier = Modifier.size(IconButtonDefaults.LargeButtonSize)) {
            Icon(if (pauses) R.drawable.ic_pause else R.drawable.ic_play, if (pauses) "Pause" else "Play",
                modifier = Modifier.size(IconButtonDefaults.LargeIconSize))
        }
        IconButton(onClick = onForward, enabled = enabled) { Icon(R.drawable.ic_skip_forward, "Skip forward") }
    }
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
                    icon = { Icon(if (existing?.state == BrinkWatchDownloadState.Ready) R.drawable.ic_play else R.drawable.ic_download, null) },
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
                    icon = { Icon(R.drawable.ic_phone, null) }, label = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) })
            } }
        }
        val more = (state?.upNextTotal ?: 0) - upNext.size
        if (more > 0) item {
            Text("+$more more on your phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WatchScreen(saved: List<BrinkWatchEpisode>, onEpisode: (BrinkWatchEpisode) -> Unit) {
    ListScreen {
        item { ListHeader { Text("On watch") } }
        if (saved.isEmpty()) item {
            Text("Save episodes from Up Next to listen without your phone. Connect Bluetooth headphones to play.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
        }
        saved.forEach { entry ->
            item(key = entry.id) {
                FilledTonalButton(onClick = { onEpisode(entry) }, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(if (entry.state == BrinkWatchDownloadState.Ready) R.drawable.ic_check else R.drawable.ic_download, null) },
                    label = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(BrinkWatchFormat.saved(entry), maxLines = 1) })
            }
        }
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
            Button(onClick = onPlay, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_play, null) },
                label = { Text(if (episode.positionMs > 0 && !episode.completed) "Resume" else "Play") })
        }
        if (onPhone != null) item {
            FilledTonalButton(onClick = onPhone, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_phone, null) },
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
            FilledTonalButton(onClick = onRetry, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_download, null) },
                label = { Text("Try again") })
        }
        item { FilledTonalButton(onClick = onPlayed, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (episode.completed) "Mark unplayed on watch" else "Mark played on watch") }) }
        item {
            FilledTonalButton(onClick = onDelete, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_delete, null) },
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
                val progress = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f
                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }
            item {
                Text("${BrinkWatchFormat.clock(state.positionMs)} / ${BrinkWatchFormat.clock(state.durationMs)}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item { TransportRow(state.playing, true, local::back, local::toggle, local::forward) }
            message?.let { item { Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) } }
            if (canHandoff) item {
                FilledTonalButton(onClick = { onPhone(state.id, state.positionMs) }, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(R.drawable.ic_phone, null) }, label = { Text("Continue on phone") })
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
