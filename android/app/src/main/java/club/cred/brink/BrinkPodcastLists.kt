@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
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

/** A portable curated list uses ordinary OPML, so it needs neither hosted pages nor a Brink account. */
@Composable
internal fun BrinkPodcastListShareSheet(shows: List<Show>, initialTitle: String, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    var title by rememberSaveable(initialTitle) { mutableStateOf(initialTitle.take(80)) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember(shows) { mutableStateOf(shows.take(100).mapTo(linkedSetOf()) { it.id }.toSet()) }
    var limit by remember(query) { mutableIntStateOf(80) }
    val matches = remember(shows, query) { shows.filter { it.title.contains(query, true) || it.publisher.contains(query, true) } }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_share_podcast_list_8c565b), onDismiss) { dismiss ->
        item { OutlinedTextField(title, { title = it.take(80) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.brink_ui_list_name_6c1247)) }, singleLine = true) }
        item { Text(stringResource(R.string.brink_ui_choose_up_to_100_podcasts_recipients_can_import_th_098756), style = MaterialTheme.typography.bodyMedium) }
        item { OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.brink_ui_find_podcasts_6701cc)) }, singleLine = true) }
        item {
            val firstCount = minOf(100, matches.size)
            val selectFirstLabel = pluralStringResource(R.plurals.brink_ui_select_first_548874, firstCount, firstCount)
            val clearLabel = stringResource(R.string.brink_ui_clear_83b12c)
            ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                clickableItem(onClick = { selected = matches.take(100).map { it.id }.toSet() }, label = selectFirstLabel, weight = 1f)
                clickableItem(onClick = { selected = emptySet() }, label = clearLabel, weight = 1f)
            }
        }
        items(matches.take(limit), key = { it.id }) { show ->
            ListItem(onClick = { selected = if (show.id in selected) selected - show.id else if (selected.size < 100) selected + show.id else selected },
                content = { Text(show.title) }, supportingContent = { Text(show.publisher, maxLines = 1) },
                trailingContent = { Checkbox(show.id in selected, onCheckedChange = { checked ->
                    selected = if (!checked) selected - show.id else if (selected.size < 100) selected + show.id else selected
                }, enabled = show.id in selected || selected.size < 100) })
        }
        if (matches.size > limit) item { TextButton(onClick = { limit += 80 }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_load_more_podcasts_1e4816)) } }
        item { Button(onClick = { model.sharePodcastList(shows.filter { it.id in selected }.map { it.id }, title.trim()); dismiss() },
            enabled = selected.isNotEmpty() && title.isNotBlank() && state.loaded && !state.restoring && !state.sharing,
            modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_label_share_podcasts, selected.size)) } }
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
    val feeds by produceState<List<String>?>(null, uri) {
        try { value = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            val file = context.contentResolver.openInputStream(uri)?.use { BrinkImportFiles.copy(context, it) { task.ensureActive() } }
                ?: brinkFail(R.string.brink_ui2_podcast_list_unopened)
            try { BrinkImportFiles.opml(file).also { brinkRequire(it.isNotEmpty(), R.string.brink_ui2_podcast_list_no_feeds) } }
            finally { file.delete() }
        } } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.userMessage(context)?.take(160) ?: resources.getString(R.string.brink_ui_this_podcast_list_could_not_load_568fe8) }
    }
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_import_podcast_list_c8ef5c)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Text(error ?: feeds?.let { pluralStringResource(R.plurals.brink_ui_follow_podcasts_from_this_file_your_exis_13566b, it.size, it.size) }
                ?: stringResource(R.string.brink_ui_reading_podcast_list_c573de))
            if (feeds?.size?.let { it > 100 } == true) Text(stringResource(R.string.brink_ui_this_list_is_larger_than_the_100_feed_import_limit_3c8ca9))
        } },
        confirmButton = { TextButton(onClick = { feeds?.let { model.importSubscriptionList(it); onDismiss() } },
            enabled = feeds != null && state.loaded && !state.restoring && !state.loadFailed) { Text(stringResource(R.string.brink_ui_import_2cff9b)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
