@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.MaterialShapes

/**
 * iPhone "Share shows": every show starts selected, private subscriber feeds are listed but locked out, and the
 * selection travels as one trybrink.app/list link ([BrinkShowListLink]). The link is rebuilt off the main thread
 * as the selection or name changes. An OPML file stays available for other podcast apps.
 */
@Composable
internal fun BrinkPodcastListShareSheet(shows: List<Show>, initialTitle: String, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    val feedback = LocalBrinkFeedback.current
    val candidates = remember(shows) { shows.filter { it.id != "local-files" } }
    var title by rememberSaveable(initialTitle) { mutableStateOf(initialTitle.take(BrinkShowListLink.MAX_TITLE_LENGTH)) }
    var query by rememberSaveable { mutableStateOf("") }
    var deselected by remember(candidates) { mutableStateOf(emptySet<String>()) }
    var limit by remember(query) { mutableIntStateOf(80) }
    // Each check can read the signed-in feed store, so classify once, off the main thread.
    val privateIds by produceState<Set<String>?>(null, candidates) {
        value = withContext(Dispatchers.IO) {
            candidates.filter { show -> BrinkShowListLink.blocksSharing(show.feedUrl) { BrinkFeedCredentials.has(app, it) } }
                .mapTo(HashSet()) { it.id }
        }
    }
    val selection = remember(candidates, deselected, privateIds) {
        privateIds?.let { blocked -> candidates.filter { it.id !in deselected && it.id !in blocked } }.orEmpty()
    }
    val build by produceState<BrinkShowListLink.BuildResult?>(null, selection, title, privateIds) {
        value = null
        if (privateIds == null || selection.isEmpty()) return@produceState
        delay(250) // Typing in the name field should not rebuild on every keystroke.
        val rows = selection.map { BrinkSharedShowList.Show(it.feedUrl, it.title, it.artworkUrl.ifBlank { null }) }
        value = withContext(Dispatchers.Default) { BrinkShowListLink.make(title, rows) { BrinkFeedCredentials.has(app, it) } }
    }
    val matches = remember(candidates, query) {
        val needle = query.trim()
        if (needle.isEmpty()) candidates else candidates.filter { it.title.contains(needle, true) || it.publisher.contains(needle, true) }
    }
    val allSelected = privateIds?.let { blocked -> candidates.none { it.id in deselected && it.id !in blocked } } ?: true
    BrinkPlaybackModalSheet(stringResource(R.string.brink_library_share_shows), onDismiss, headerIcon = BrinkSymbols.Share,
        itemSpacing = ListItemDefaults.SegmentedGap, fullHeight = candidates.size > 8,
        floatingActions = { _ ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val privateCount = privateIds?.size ?: 0
                buildList {
                    if (privateCount > 0) add(pluralStringResource(R.plurals.brink_p15_list_private_left_out, privateCount, privateCount))
                    build?.let { result ->
                        if (result.unsupportedExcludedCount > 0) add(pluralStringResource(R.plurals.brink_p15_list_unsupported_left_out,
                            result.unsupportedExcludedCount, result.unsupportedExcludedCount))
                        if (result.truncatedCount > 0) add(pluralStringResource(R.plurals.brink_p15_list_truncated,
                            result.truncatedCount, result.truncatedCount))
                    }
                }.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                val ready = build
                Button(onClick = {
                    val result = ready ?: return@Button
                    feedback(BrinkHaptic.Press)
                    val label = title.trim().ifEmpty { resources.getString(R.string.brink_p15_shared_shows) }
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, result.url).putExtra(Intent.EXTRA_TITLE, label)
                    context.startActivity(Intent.createChooser(send, label))
                }, enabled = ready != null, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) {
                    if (ready == null && selection.isNotEmpty()) LoadingIndicator(Modifier.size(24.dp))
                    else {
                        Icon(BrinkSymbols.Share, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(if (ready == null) stringResource(R.string.brink_p15_list_choose_shows)
                            else pluralStringResource(R.plurals.brink_p15_list_share_count, ready.includedCount, ready.includedCount))
                    }
                }
                // Other podcast apps read OPML; it keeps the 100-feed bound of the file export.
                if (selection.size in 1..100) TextButton(onClick = {
                    model.sharePodcastList(selection.map { it.id }, title.trim().ifEmpty { resources.getString(R.string.brink_p15_shared_shows) }.take(80))
                }, enabled = state.loaded && !state.restoring && !state.sharing, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_p15_list_share_opml))
                }
            }
        }) { _ ->
        item(key = "name") {
            OutlinedTextField(title, { title = it.take(BrinkShowListLink.MAX_TITLE_LENGTH) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.brink_ui_list_name_6c1247)) }, singleLine = true, shape = brinkInputShape())
        }
        item(key = "privacy") {
            Text(stringResource(R.string.brink_p15_list_privacy), Modifier.padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space100),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (candidates.size > 8) item(key = "find") {
            OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.brink_ui_find_podcasts_6701cc)) }, singleLine = true, shape = brinkInputShape())
        }
        item(key = "heading") {
            Row(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.brink_p15_list_shows), Modifier.weight(1f).padding(start = BrinkSpacing.space100),
                    style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = {
                    feedback(BrinkHaptic.Selection)
                    deselected = if (allSelected) candidates.mapTo(HashSet()) { it.id } else emptySet()
                }, enabled = privateIds != null, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(if (allSelected) R.string.brink_p15_list_deselect_all else R.string.brink_p15_list_select_all))
                }
            }
        }
        val visible = minOf(matches.size, limit)
        items(visible, key = { matches[it].id }) { index ->
            val show = matches[index]
            val locked = privateIds?.contains(show.id) == true
            val selected = !locked && show.id !in deselected
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, visible),
                checked = selected, onCheckedChange = {
                    feedback(BrinkHaptic.Selection)
                    deselected = if (selected) deselected + show.id else deselected - show.id
                }, enabled = privateIds != null && !locked,
                content = { Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    if (locked) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        Icon(BrinkSymbols.Lock, null, Modifier.size(16.dp))
                        Text(stringResource(R.string.brink_p15_list_private_feed))
                    } else if (show.publisher.isNotBlank()) Text(show.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingContent = { Cover(show.artwork, size = 44.dp, artworkUrl = show.artworkUrl, decodeSizePx = 132) },
                trailingContent = { if (!locked) Checkbox(selected, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        if (matches.size > limit) item(key = "more") {
            TextButton(onClick = { limit += 80 }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_load_more_podcasts_1e4816)) }
        }
    }
}

/** What MainActivity holds for an opened show-list link: the decoded list, or why it can't be opened. */
internal object BrinkIncomingShowLists {
    fun parse(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        return intent.dataString?.takeIf { it.length <= BrinkShowListLink.MAX_ACCEPTED_FRAGMENT_LENGTH + 64 && BrinkShowListLink.isShowListLink(it) }
    }
}

/**
 * The shows in someone's "Share shows" link: Follow per row, Follow all, and optionally a new folder holding them.
 * Opening the link follows nothing on its own.
 */
@Composable
internal fun BrinkSharedShowListSheet(link: String, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val decoded = remember(link) { BrinkShowListLink.decode(link) }
    val list = (decoded as? BrinkShowListLink.Decoded.Success)?.list
    val followedKeys = remember(state.shows, state.followed) {
        state.shows.asSequence().filter { it.id in state.followed }.mapNotNullTo(HashSet()) { BrinkFeedIdentity.key(it.feedUrl) }
    }
    fun followed(feed: String) = BrinkFeedIdentity.key(feed)?.let { it in followedKeys } == true
    var pending by remember(link) { mutableStateOf(emptySet<String>()) }
    var addsFolder by rememberSaveable(link) { mutableStateOf(false) }
    val ready = state.loaded && !state.restoring && !state.loadFailed
    val importing = state.subscriptionImport?.running == true
    val title = list?.title ?: stringResource(R.string.brink_p15_shared_shows)
    val folderName = title
    BrinkPlaybackModalSheet(title, onDismiss, headerIcon = BrinkSymbols.Podcasts,
        itemSpacing = ListItemDefaults.SegmentedGap, fullHeight = (list?.shows?.size ?: 0) > 8,
        floatingActions = if (list == null) null else ({ dismiss ->
            val remaining = list.shows.count { !followed(it.feedUrl) }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                if (list.shows.size > 1) Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space100),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brink_p15_list_new_folder), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(addsFolder, { addsFolder = it; feedback(BrinkHaptic.Selection) }, enabled = !importing)
                }
                Button(onClick = {
                    feedback(BrinkHaptic.Confirm)
                    val feeds = list.shows.map { it.feedUrl }
                    model.followSharedShowList(feeds.filterNot(::followed), if (addsFolder) folderName else null, feeds)
                    dismiss()
                }, enabled = ready && !importing && (remaining > 0 || addsFolder),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(if (remaining == 0 && !addsFolder) R.string.brink_p15_list_following else R.string.brink_p15_list_follow_all))
                }
            }
        })) { dismiss ->
        when (decoded) {
            is BrinkShowListLink.Decoded.Failure -> item(key = "failure") {
                Column(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    BrinkShapedIcon(BrinkSymbols.Link, MaterialShapes.Cookie9Sided, MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer, size = 64.dp)
                    Text(stringResource(R.string.brink_p15_list_cant_open), style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Text(stringResource(when (decoded.reason) {
                        BrinkShowListLink.DecodeFailure.UnsupportedVersion -> R.string.brink_p15_list_newer_version
                        BrinkShowListLink.DecodeFailure.TooLarge -> R.string.brink_p15_list_too_large
                        BrinkShowListLink.DecodeFailure.Empty -> R.string.brink_p15_list_empty
                        else -> R.string.brink_p15_list_cut_off
                    }), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    FilledTonalButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_done_11a676)) }
                }
            }
            is BrinkShowListLink.Decoded.Success -> {
                item(key = "count") {
                    Text(pluralStringResource(R.plurals.brink_p15_list_show_count, decoded.list.shows.size, decoded.list.shows.size),
                        Modifier.padding(start = BrinkSpacing.space100, bottom = BrinkSpacing.space100), style = MaterialTheme.typography.titleSmall)
                }
                itemsIndexed(decoded.list.shows, key = { _, show -> show.feedUrl }) { index, show ->
                    val isFollowed = followed(show.feedUrl)
                    val host = remember(show.feedUrl) {
                        runCatching { java.net.URI(show.feedUrl).host }.getOrNull()?.removePrefix("www.")
                    }
                    SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, decoded.list.shows.size),
                        content = { Text(show.title.ifEmpty { host ?: show.feedUrl }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = host?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                        leadingContent = { Cover(0, size = 44.dp, artworkUrl = show.artworkUrl.orEmpty(), decodeSizePx = 132, showPlaceholder = true) },
                        trailingContent = {
                            when {
                                isFollowed -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                    Icon(BrinkSymbols.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(stringResource(R.string.brink_p15_list_following), style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                show.feedUrl in pending -> LoadingIndicator(Modifier.size(32.dp))
                                else -> FilledTonalButton(onClick = {
                                    feedback(BrinkHaptic.Press); pending = pending + show.feedUrl; model.addFeed(show.feedUrl)
                                }, enabled = ready && !importing, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.brink_p15_list_follow))
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            }
        }
    }
}

internal object BrinkIncomingPodcastLists {
    private val types = setOf("text/x-opml", "application/x-opml+xml", "application/xml", "text/xml")
    fun parse(intent: Intent?): Uri? = runCatching {
        if (intent == null || intent.action !in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND) || intent.type !in types) return null
        val uri = if (intent.action == Intent.ACTION_VIEW) intent.data else androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrEmpty() && it.toString().length <= 8192 }
    }.getOrNull()
}

/** Opening a received list only previews it. Following its podcasts requires the Import button. */
@Composable
internal fun BrinkIncomingPodcastList(uri: Uri, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    var error by remember(uri) { mutableStateOf<String?>(null) }
    val feeds by produceState<BrinkOpmlRead?>(null, uri) {
        try { value = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            val file = context.contentResolver.openInputStream(uri)?.use { BrinkImportFiles.copy(context, it) { task.ensureActive() } }
                ?: brinkFail(R.string.brink_ui2_podcast_list_unopened)
            try {
                BrinkImportFiles.readOpml(file, checkActive = { task.ensureActive() }).also {
                    brinkRequire(it.urls.isNotEmpty() || it.skipped.total > 0, R.string.brink_ui2_podcast_list_no_feeds)
                }
            }
            finally { file.delete() }
        } } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.userMessage(context)?.take(160) ?: resources.getString(R.string.brink_ui_this_podcast_list_could_not_load_568fe8) }
    }
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_import_podcast_list_c8ef5c)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Text(error ?: feeds?.let {
                pluralStringResource(R.plurals.brink_ui_follow_podcasts_from_this_file_your_exis_13566b, it.urls.size, it.urls.size)
            } ?: stringResource(R.string.brink_ui_reading_podcast_list_c573de))
            feeds?.let { BrinkOpmlSkippedSummary(it.skipped.duplicates, it.skipped.invalid) }
        } },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { feeds?.let { model.importSubscriptionList(it.urls, it.skipped); onDismiss() } },
            enabled = feeds?.urls?.isNotEmpty() == true && state.loaded && !state.restoring && !state.loadFailed) { Text(stringResource(R.string.brink_ui_import_2cff9b)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
