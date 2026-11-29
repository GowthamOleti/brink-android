@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException

internal fun LazyListScope.brinkYouTubeDirectory(channels: List<BrinkYouTubeDirectory.Channel>, expanded: Boolean,
    toggleExpanded: () -> Unit, open: (BrinkYouTubeDirectory.Channel) -> Unit) {
    if (channels.isEmpty()) return
    item(key = "youtube-heading") {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brink_youtube_podcasts), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (channels.size > 4) TextButton(onClick = toggleExpanded) {
                Text(stringResource(if (expanded) R.string.brink_youtube_show_less else R.string.brink_youtube_see_all))
            }
        }
    }
    items(if (expanded) channels else channels.take(4), key = { "youtube:${it.sourceId}" }) { channel ->
        ListItem(onClick = { open(channel) }, content = { Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(Icons.Default.PlayCircleOutline, null) })
    }
}

@Composable
internal fun BrinkYouTubeLinkDialog(initialLink: String, onOpen: (BrinkYouTubeCatalog.Source) -> Unit, onDismiss: () -> Unit) {
    var link by rememberSaveable(initialLink) { mutableStateOf(initialLink) }
    val source = remember(link) { BrinkYouTubeCatalog.source(link) }
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_youtube_open_link)) },
        text = { OutlinedTextField(link, { link = it.take(2_048) }, singleLine = true,
            label = { Text(stringResource(R.string.brink_youtube_link_label)) }) },
        confirmButton = { TextButton(onClick = { source?.let(onOpen) }, enabled = source != null) { Text(stringResource(R.string.brink_youtube_lookup)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun BrinkYouTubeUploadsSheet(title: String, source: BrinkYouTubeCatalog.Source, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    var retry by remember(source) { mutableIntStateOf(0) }
    var videos by remember(source) { mutableStateOf<List<BrinkYouTubeCatalog.Video>?>(null) }
    var failed by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source, retry, offline) {
        if (offline) return@LaunchedEffect
        failed = false
        try { videos = BrinkYouTubeCatalog.uploads(source) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = videos == null }
    }
    BrinkPlaybackModalSheet(title, onDismiss) {
        item(key = "open-youtube") {
            FilledTonalButton(onClick = { openBrinkLink(context, source.url) }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.brink_youtube_open))
            }
        }
        val rows = videos
        when {
            offline && rows == null -> item(key = "offline") {
                BrinkOfflineState(stringResource(R.string.brink_empty_offline_youtube), compact = true)
            }
            failed -> item(key = "unavailable") {
                EmptyCollection(stringResource(R.string.brink_empty_youtube_unavailable),
                    stringResource(R.string.brink_youtube_unavailable), Icons.Default.PlayCircleOutline, compact = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { retry++ }
                }
            }
            rows == null -> item(key = "loading") { BrinkRowSkeletons(artworkSize = 0.dp, rowHeight = 64.dp, trailing = true) }
            rows.isEmpty() -> item(key = "empty") {
                EmptyCollection(stringResource(R.string.brink_youtube_empty), "", Icons.Default.PlayCircleOutline, compact = true)
            }
            else -> items(rows, key = BrinkYouTubeCatalog.Video::id) { video ->
                ListItem(onClick = { openBrinkLink(context, video.url) },
                    content = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = if (video.durationMs > 0) ({ Text(brinkDuration(video.durationMs)) }) else null,
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) })
            }
        }
    }
}
