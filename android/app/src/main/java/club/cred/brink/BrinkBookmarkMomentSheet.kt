@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Retain only the episode context needed by an open draft across playback and configuration changes. */
internal val bookmarkEpisodeSaver = listSaver<Episode, Any>(
    save = { listOf(it.id, it.showId, it.title, it.showTitle, it.audio, it.durationSeconds, it.artwork, it.artworkUrl) },
    restore = { Episode(it[0] as String, it[1] as String, it[2] as String, it[3] as String, "",
        it[4] as String, it[5] as Long, "", it[6] as Int, artworkUrl = it[7] as String, detailsLoaded = false) },
)

internal fun bookmarkClipChoices(remainingMs: Long): List<Int> {
    val limit = (remainingMs / 1000).coerceIn(0, 300).toInt()
    return buildList {
        add(0)
        addAll(listOf(15, 30, 60, 120, 300).filter { it <= limit })
        if (limit < 30 && limit > last()) add(limit)
    }
}

@Composable
internal fun BrinkBookmarkMomentSheet(
    episode: Episode, state: BrinkState, model: BrinkViewModel, start: Long,
    onDismiss: () -> Unit, onBrowse: (() -> Unit)? = null,
) {
    val feedback = LocalBrinkFeedback.current
    val app = LocalContext.current.applicationContext
    val duration = rememberSaveable(episode.id) {
        (state.durationMs.takeIf { state.current?.id == episode.id && it > 1000 }
            ?: episode.durationSeconds * 1000L).takeIf { it > 1000 } ?: Long.MAX_VALUE
    }
    val initial = start.coerceIn(0, duration)
    var moment by rememberSaveable { mutableLongStateOf(initial) }
    var title by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val noteFocus = remember { FocusRequester() }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf<Int?>(null) }
    val local = state.downloads[episode.id]?.status == DownloadManager.STATUS_SUCCESSFUL ||
        episode.audio.startsWith("content:") || episode.audio.startsWith("file:")
    val choices = remember(moment) { bookmarkClipChoices(duration - moment) }
    val defaultClip = if (local) choices.last { it <= 30 } else 0
    val clip = chosen ?: defaultClip
    var expanded by rememberSaveable { mutableStateOf(false) }
    var include by rememberSaveable { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    val dirty = title.isNotBlank() || note.text.isNotBlank() || moment != initial ||
        folder != null || clip != defaultClip || !include
    fun canClose(): Boolean {
        if (saving) return false
        if (dirty) discard = true
        return !dirty
    }
    val passage = key(moment, clip) {
        val target = Bookmark(episode.id, moment)
        produceState<String?>(null) {
            value = withContext(Dispatchers.IO) {
                BrinkTranscriptCache.passage(app, target, clip)
            }
        }.value
    }
    val suggestion = remember(passage) { passage?.let(BrinkSmartBookmarkTitler::title).orEmpty() }
    val fallbackTitle = stringResource(R.string.brink_moment_fallback, timestamp(moment))
    val duplicate = remember(moment, state.bookmarks) {
        val target = Bookmark(episode.id, moment)
        state.bookmarks.any { it.matchesCapture(target) }
    }
    val selectedFolder = state.bookmarkFolders.find { it.id == folder }
    val invalidFolder = folder != null && selectedFolder == null
    val writable = !saving && state.loaded && !state.restoring && !state.loadFailed
    val paywall = LocalBrinkPlusPaywall.current
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkSheet(onDismiss = { if (canClose()) onDismiss() }, canHide = ::canClose) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .fillMaxHeight(if (brinkWindowSizeDp().height < 480) 1f else .92f)
                .padding(horizontal = BrinkSpacing.space200)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    IconButton(onClick = { if (canClose()) onDismiss() }, enabled = !saving, shapes = IconButtonDefaults.shapes()) {
                        Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_cancel_19766e))
                    }
                    Text(stringResource(R.string.brink_moment_new), Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                    Button(enabled = writable && passage != null && !duplicate && !invalidFolder,
                        shapes = ButtonDefaults.shapes(), onClick = {
                            if (!brinkPlusAllows(paywall, BrinkPlusFeature.Bookmarks)) return@Button
                            saving = true
                            failed = false
                            val capture = Bookmark(episode.id, moment, note.text.trim(), if (include) passage.orEmpty() else "",
                                title.trim().ifBlank { suggestion.ifBlank { fallbackTitle } }, clipSeconds = clip)
                            model.saveBookmark(capture, folder) { saved ->
                                saving = false
                                failed = saved == null
                                if (saved != null) {
                                    feedback(BrinkHaptic.Confirm)
                                    if (state.playbackSettings.bookmarkConfirmationSound) BrinkBookmarkChime.play()
                                    model.message(R.string.brink_p15_bookmark_saved)
                                    onDismiss()
                                }
                            }
                        }) { Text(stringResource(R.string.brink_ui_save_1509f5)) }
                }
                if (failed || duplicate || invalidFolder) Text(stringResource(when {
                    duplicate -> R.string.brink_moment_duplicate
                    invalidFolder -> R.string.brink_ui2_bookmark_folder_unavailable
                    else -> R.string.brink_moment_failed
                }),
                    style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = BrinkSpacing.space200),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    BrinkBookmarkEpisodeContext(episode)
                    BrinkConnectedRow(3, weight = { if (it == 1) 1f else 0f }) { index, segment ->
                        if (index == 1) Surface(segment.modifier.height(60.dp), shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(timestamp(moment), style = MaterialTheme.typography.headlineSmallEmphasized)
                            }
                        } else {
                            val back = index == 0
                            FilledTonalIconButton(modifier = segment.modifier.size(64.dp, 60.dp),
                                shapes = segment.iconShapes, interactionSource = segment.source,
                                enabled = !saving && (if (back) moment > 0 else moment < duration),
                                onClick = {
                                    moment = (moment + if (back) -10_000 else 10_000).coerceIn(0, duration)
                                    chosen = chosen?.let { old -> bookmarkClipChoices(duration - moment).last { it <= old } }
                                    feedback(BrinkHaptic.Selection)
                                }) {
                                Icon(if (back) Icons.Default.Replay10 else Icons.Default.Forward10,
                                    stringResource(if (back) R.string.brink_moment_earlier else R.string.brink_moment_later), Modifier.size(30.dp))
                            }
                        }
                    }
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh) {
                        TextField(title, { title = it.take(Bookmark.TITLE_MAX) }, Modifier.fillMaxWidth(), enabled = !saving,
                            label = { Text(stringResource(R.string.brink_ui_title_7e8cd2)) },
                            placeholder = { Text(suggestion) }, singleLine = true, textStyle = MaterialTheme.typography.titleMediumEmphasized,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { noteFocus.requestFocus() }))
                        Column {
                            TextField(note, { if (it.text.length <= 20_000) note = it },
                                Modifier.fillMaxWidth().focusRequester(noteFocus), enabled = !saving, minLines = 3, maxLines = 7,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                label = { Text(stringResource(R.string.brink_ui_notes_704400)) })
                            if (state.current?.id == episode.id) TextButton(enabled = !saving, onClick = {
                                val now = model.bookmarkPosition(episode.id) ?: return@TextButton
                                val stamp = "[${timestamp(now)}] "
                                val text = note.text.replaceRange(note.selection.min, note.selection.max, stamp)
                                if (text.length <= 20_000) {
                                    note = TextFieldValue(text, TextRange(note.selection.min + stamp.length))
                                    noteFocus.requestFocus()
                                    feedback(BrinkHaptic.Selection)
                                }
                            }) { Text(stringResource(R.string.brink_moment_insert)) }
                        }
                    }
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh) {
                        val folders = state.bookmarkFolders
                        MomentPicker(stringResource(R.string.brink_moment_folder),
                            selectedFolder?.name ?: stringResource(R.string.brink_bookmark_no_folder), !saving) { close ->
                            item {
                                BrinkSheetChoice(stringResource(R.string.brink_bookmark_no_folder), folder == null, 0, folders.size + 1) {
                                    folder = null
                                    close()
                                }
                            }
                            itemsIndexed(folders, key = { _, item -> item.id }) { index, item ->
                                BrinkSheetChoice(item.name, item.id == folder, index + 1, folders.size + 1) {
                                    folder = item.id
                                    close()
                                }
                            }
                            item {
                                TextButton(onClick = { creating = true; close() }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.brink_ui_new_folder_cf28f4))
                                }
                            }
                        }
                        val off = stringResource(R.string.brink_ui_off_e3de5a)
                        fun label(seconds: Int) = if (seconds == 0) off else timestamp(seconds * 1000L)
                        MomentPicker(stringResource(R.string.brink_moment_clip), label(clip), !saving && choices.size > 1) { close ->
                            itemsIndexed(choices) { index, seconds ->
                                BrinkSheetChoice(label(seconds), clip == seconds, index, choices.size) {
                                    chosen = seconds
                                    close()
                                }
                            }
                        }
                    }
                    if (!passage.isNullOrBlank()) BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(BrinkSpacing.space200)) {
                            Text(stringResource(R.string.brink_ui_transcript_721164), Modifier.weight(1f))
                            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        }
                        if (expanded) Column(Modifier.padding(BrinkSpacing.space200)) {
                            if (include) SelectionContainer { Text(passage, style = MaterialTheme.typography.bodyMedium) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.brink_moment_excerpt), Modifier.weight(1f))
                                Switch(include, { include = it }, enabled = !saving)
                            }
                        }
                    }
                    if (onBrowse != null && !dirty) TextButton(onClick = onBrowse, enabled = !saving) {
                        Text(stringResource(R.string.brink_ui_bookmarks_96316f))
                    }
                }
            }
            if (creating) BrinkBookmarkFolderNameDialog(null, { creating = false }) { name, done ->
                model.createBookmarkFolder(name) { created ->
                    if (created != null) folder = created.id
                    done(created != null)
                }
            }
            if (discard) BrinkAlertDialog(onDismissRequest = { discard = false },
                title = { Text(stringResource(R.string.brink_moment_discard_title)) },
                confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_moment_discard)) } },
                dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.brink_p15_review_keep_editing)) } })
        }
    }
}

@Composable
private fun MomentPicker(label: String, value: String, enabled: Boolean, options: androidx.compose.foundation.lazy.LazyListScope.(() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { open = true }.padding(BrinkSpacing.space200),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(value, Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Default.ArrowDropDown, null)
        }
        if (open) BrinkPlaybackModalSheet(label, { open = false }, itemSpacing = ListItemDefaults.SegmentedGap) { close ->
            options(close)
        }
    }
}
