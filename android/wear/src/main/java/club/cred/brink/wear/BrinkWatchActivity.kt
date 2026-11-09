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
        setContent { BrinkWatchTheme { BrinkWatchApp(phone, local, library) } }
    }

    override fun onStart() {
        super.onStart()
        phone.start(lifecycleScope)
        local.connect(lifecycleScope)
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
}

@Composable
private fun BrinkWatchApp(phone: BrinkPhoneRemote, local: BrinkLocalPlayer, library: BrinkWatchLibrary) {
    val nav = rememberSwipeDismissableNavController()
    val remote by phone.state.collectAsStateWithLifecycle()
    val saved by library.entries.collectAsStateWithLifecycle()
    val localState by local.state.collectAsStateWithLifecycle()
    AppScaffold {
        SwipeDismissableNavHost(navController = nav, startDestination = Routes.HOME) {
            composable(Routes.HOME) {
                HomeScreen(remote, saved.size, localState, onPhone = { nav.navigate(Routes.PHONE) },
                    onUpNext = { nav.navigate(Routes.UP_NEXT) }, onWatch = { nav.navigate(Routes.WATCH) },
                    onLocal = { nav.navigate(Routes.PLAYER) })
            }
            composable(Routes.PHONE) { PhoneScreen(remote, phone::send) }
            composable(Routes.UP_NEXT) {
                val context = androidx.compose.ui.platform.LocalContext.current
                UpNextScreen(remote, saved) { episode ->
                    val existing = saved.firstOrNull { it.id == episode.id }
                    if (existing?.state == BrinkWatchDownloadState.Ready) { local.play(existing); nav.navigate(Routes.PLAYER) }
                    else if (existing != null) nav.navigate("${Routes.EPISODE}/${Uri.encode(existing.id)}")
                    else BrinkWatchDownloads.save(context, episode)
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
                    onPlay = { local.play(episode); nav.navigate(Routes.PLAYER) { popUpTo(Routes.WATCH) } },
                    onRetry = { BrinkWatchDownloads.retry(context, episode.id) },
                    onDelete = { local.forget(episode.id); library.remove(episode.id); nav.popBackStack() })
            }
            composable(Routes.PLAYER) { LocalPlayerScreen(localState, local) }
        }
    }
}

@Composable
private fun ListScreen(content: ScalingLazyListScope.() -> Unit) {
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
    onPhone: () -> Unit, onUpNext: () -> Unit, onWatch: () -> Unit, onLocal: () -> Unit) {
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
private fun PhoneScreen(remote: BrinkPhoneUi, send: (BrinkRemoteCommand) -> Unit) {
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
        if (state?.current != null) {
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
private fun UpNextScreen(remote: BrinkPhoneUi, saved: List<BrinkWatchEpisode>, onEpisode: (BrinkRemoteEpisode) -> Unit) {
    val state = remote.state
    val full = saved.size >= BrinkWatchStoragePolicy.MAX_EPISODES
    ListScreen {
        item { ListHeader { Text("Up Next") } }
        val upNext = state?.upNext.orEmpty()
        if (upNext.isEmpty()) item {
            Text(if (remote.link == BrinkPhoneLink.Connected) "Up Next on your phone is empty" else phoneLine(remote),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
        }
        upNext.forEach { episode ->
            item(key = episode.id) {
                val existing = saved.firstOrNull { it.id == episode.id }
                val canSave = existing != null || (episode.downloadable && !full)
                FilledTonalButton(onClick = { onEpisode(episode) }, enabled = canSave, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(if (existing?.state == BrinkWatchDownloadState.Ready) R.drawable.ic_play else R.drawable.ic_download, null) },
                    label = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(if (existing == null && episode.downloadable && full) "Watch is full" else BrinkWatchFormat.queued(episode, existing), maxLines = 1)
                    })
            }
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
private fun EpisodeScreen(episode: BrinkWatchEpisode, onPlay: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit) {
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
        if (episode.state == BrinkWatchDownloadState.Failed) item {
            FilledTonalButton(onClick = onRetry, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_download, null) },
                label = { Text("Try again") })
        }
        item {
            FilledTonalButton(onClick = onDelete, modifier = Modifier.fillMaxWidth(), icon = { Icon(R.drawable.ic_delete, null) },
                label = { Text(if (episode.state.pending) "Cancel" else "Remove from watch") },
                colors = ButtonDefaults.filledTonalButtonColors())
        }
    }
}

@Composable
private fun LocalPlayerScreen(state: BrinkLocalState?, local: BrinkLocalPlayer) {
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
        }
    }
}
