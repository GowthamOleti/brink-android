@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** iPhone KnowledgeReviewRecord: device-local and optional. */
internal data class BrinkReviewRecord(val reviewedAt: Long? = null, val revisit: Boolean = false, val applicationNote: String = "",
    val dueAt: Long? = null, val step: Int = 0) {
    // Podcini.A repeatTime = now + interval, adapted for graduated recall. GPL-3.0-only, 2026-12-17.
    fun graded(now: Long, remembered: Boolean): BrinkReviewRecord {
        val days = listOf(1, 3, 7, 14, 30, 60)
        val next = if (remembered) (step + 1).coerceIn(1, days.lastIndex) else 0
        return copy(reviewedAt = now, revisit = false, dueAt = now + days[next] * 86_400_000L, step = next)
    }
}

/** iPhone KnowledgeReviewPolicy, on Android's bookmarks. A moment's id is its episode and position. */
internal object BrinkWeeklyReviewPolicy {
    const val LIMIT = 7
    private const val DAY_MS = 86_400_000L

    fun id(bookmark: Bookmark): String = "${bookmark.episodeId}@${bookmark.positionMs}"

    /** Newest saved first. Bookmarks saved before creation times were kept count as oldest, in saved order. */
    fun unique(bookmarks: List<Bookmark>): List<Bookmark> {
        val seen = HashSet<String>()
        return bookmarks.withIndex().sortedWith(compareByDescending<IndexedValue<Bookmark>> { it.value.createdAt }
            .thenByDescending { it.index }).map { it.value }.filter { seen.add(id(it)) }
    }

    fun weekly(bookmarks: List<Bookmark>, records: Map<String, BrinkReviewRecord>, now: Long, zone: ZoneId = ZoneId.systemDefault(),
        limit: Int = LIMIT): List<Bookmark> {
        val startOfToday = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val cutoff = startOfToday - 7 * DAY_MS
        val ordered = unique(bookmarks)
        val position = ordered.withIndex().associate { id(it.value) to it.index }
        return ordered.filter { bookmark ->
            val record = records[id(bookmark)] ?: return@filter true
            record.revisit || (record.dueAt?.let { it <= now } ?: (record.reviewedAt == null || record.reviewedAt < cutoff))
        }.sortedWith(compareByDescending<Bookmark> { records[id(it)]?.revisit == true }
            .thenBy { records[id(it)]?.dueAt ?: Long.MAX_VALUE }
            .thenBy { records[id(it)]?.reviewedAt ?: Long.MIN_VALUE }
            .thenBy { position.getValue(id(it)) })
            .take(limit.coerceIn(0, 50))
    }
}

internal class BrinkWeeklyReviewStore(context: Context) {
    private val prefs = BrinkStorage.preferences(context.applicationContext, "brink-knowledge-review")

    fun records(): Map<String, BrinkReviewRecord> {
        val json = runCatching { JSONObject(prefs.getString("records", "{}").orEmpty()) }.getOrElse { JSONObject() }
        return json.keys().asSequence().associateWith { key ->
            val row = json.getJSONObject(key)
            BrinkReviewRecord(row.optLong("reviewedAt").takeIf { it > 0 }, row.optBoolean("revisit"),
                row.optString("note").take(20_000), row.optLong("due").takeIf { it > 0 }, row.optInt("step").coerceIn(0, 5))
        }
    }

    fun save(id: String, record: BrinkReviewRecord): Boolean {
        val json = runCatching { JSONObject(prefs.getString("records", "{}").orEmpty()) }.getOrElse { JSONObject() }
        json.put(id, JSONObject().put("revisit", record.revisit).put("note", record.applicationNote.take(20_000))
            .put("step", record.step).apply { record.reviewedAt?.let { put("reviewedAt", it) }; record.dueAt?.let { put("due", it) } })
        return prefs.commitChanges { putString("records", json.toString()) }
    }
}

/** Weekly review: up to seven saved moments to recall, replay and reflect on. Brink+; no notifications. */
@Composable
internal fun BrinkWeeklyReviewPage(state: BrinkState, model: BrinkViewModel, onReplay: (Bookmark, Episode) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val unlocked = rememberBrinkPlusUnlocked()
    val paywall = LocalBrinkPlusPaywall.current
    val store = remember(context) { BrinkWeeklyReviewStore(context) }
    var records by remember { mutableStateOf<Map<String, BrinkReviewRecord>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision, unlocked) { if (unlocked) records = withContext(Dispatchers.IO) { store.records() } }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    val now = remember(revision) { System.currentTimeMillis() }
    val visible = remember(state.bookmarks, records, showAll, now) {
        val saved = records ?: return@remember emptyList()
        // Browsing everything is bounded too: a page of the newest moments, not the whole library at once.
        if (showAll) BrinkWeeklyReviewPolicy.unique(state.bookmarks).take(200) else BrinkWeeklyReviewPolicy.weekly(state.bookmarks, saved, now)
    }
    val previews by produceState<Map<String, Episode?>>(emptyMap(), visible) {
        value = runCatching { model.bookmarkPreviews(visible.map { it.episodeId }.distinct()) }.getOrDefault(emptyMap())
    }
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkFullScreen(onDismiss, paneTitle = stringResource(R.string.brink_p15_review_title)) { dismiss ->
            LazyColumn(Modifier.fillMaxSize().brinkReadableWidth(640.dp),
                contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                item(key = "top") { BrinkDetailTopBar(stringResource(R.string.brink_p15_review_title), dismiss, edgePadding = 0.dp) }
                if (!unlocked) item(key = "locked") {
                    EmptyCollection(stringResource(R.string.brink_p15_review_title), stringResource(R.string.brink_p15_review_locked),
                        icon = BrinkSymbols.BookmarkBorder, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_p15_review_unlock)) { paywall(null) }
                    }
                } else item(key = "intro") {
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        Text(stringResource(R.string.brink_p15_review_intro), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.brink_p15_review_rules), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        BrinkSettingsSwitch(stringResource(R.string.brink_p15_review_browse_all), "", showAll, true) { showAll = it }
                    }
                }
                if (unlocked) when {
                    records == null -> item(key = "loading") { BrinkRowSkeletons(artworkSize = 44.dp, rowHeight = 72.dp, trailing = false, horizontal = 0.dp) }
                    state.bookmarks.isEmpty() -> item(key = "empty") {
                        EmptyCollection(stringResource(R.string.brink_p15_review_empty), stringResource(R.string.brink_p15_review_empty_body),
                            icon = BrinkSymbols.BookmarkBorder, centerInList = true)
                    }
                    visible.isEmpty() -> item(key = "caught-up") {
                        EmptyCollection(stringResource(R.string.brink_p15_review_caught_up), stringResource(R.string.brink_p15_review_caught_up_body),
                            icon = BrinkSymbols.Check, centerInList = true)
                    }
                    else -> {
                        item(key = "heading") {
                            Text(stringResource(if (showAll) R.string.brink_ui_bookmarks_96316f else R.string.brink_p15_review_this_week),
                                Modifier.semantics { heading() }.padding(top = BrinkSpacing.space100),
                                style = MaterialTheme.typography.titleMediumEmphasized)
                        }
                        items(visible, key = { BrinkWeeklyReviewPolicy.id(it) }) { bookmark ->
                            val record = records?.get(BrinkWeeklyReviewPolicy.id(bookmark))
                            BrinkReviewMomentRow(bookmark, previews[bookmark.episodeId], record) { editing = bookmark }
                        }
                    }
                }
            }
        }
    }
    editing?.let { bookmark ->
        BrinkReviewEditor(bookmark, previews[bookmark.episodeId], records?.get(BrinkWeeklyReviewPolicy.id(bookmark)) ?: BrinkReviewRecord(),
            available = bookmark in state.bookmarks,
            save = { record -> withContext(Dispatchers.IO) { store.save(BrinkWeeklyReviewPolicy.id(bookmark), record) }.also { if (it) revision++ } },
            replay = { episode -> editing = null; onReplay(bookmark, episode) },
            dismiss = { editing = null })
    }
}

private fun reviewPosition(positionMs: Long): String {
    val value = bookmarkPlaybackTimeMs(positionMs) / 1000
    return if (value >= 3600) "%d:%02d:%02d".format(value / 3600, value / 60 % 60, value % 60) else "%d:%02d".format(value / 60, value % 60)
}

@Composable
private fun BrinkReviewMomentRow(bookmark: Bookmark, episode: Episode?, record: BrinkReviewRecord?, open: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Surface(onClick = { feedback(BrinkHaptic.Press); open() }, modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Cover(episode?.artwork ?: 0, size = 44.dp, cornerRadius = 10.dp,
                artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) }.orEmpty())
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(bookmark.title.ifBlank { episode?.title ?: stringResource(R.string.brink_ui_episode_unavailable_76c9fe) },
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(episode?.showTitle?.takeIf(String::isNotBlank), reviewPosition(bookmark.positionMs)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (record?.revisit == true) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Icon(androidx.compose.material.icons.Icons.Default.Bookmark, null, Modifier.size(14.dp))
                    Text(stringResource(R.string.brink_p15_review_marked_revisit), style = MaterialTheme.typography.labelMedium)
                }
                record?.reviewedAt?.let { at ->
                    Text(stringResource(R.string.brink_p15_review_reviewed_on, DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                        .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun BrinkReviewEditor(bookmark: Bookmark, episode: Episode?, record: BrinkReviewRecord, available: Boolean,
    save: suspend (BrinkReviewRecord) -> Boolean, replay: (Episode) -> Unit, dismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val id = BrinkWeeklyReviewPolicy.id(bookmark)
    var note by rememberSaveable(id) { mutableStateOf(record.applicationNote) }
    var revisit by rememberSaveable(id) { mutableStateOf(record.revisit) }
    var savedNote by remember(id) { mutableStateOf(record.applicationNote) }
    var savedRevisit by remember(id) { mutableStateOf(record.revisit) }
    var sourceOpen by rememberSaveable(id) { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    // Set once the listener chose to leave, so the sheet's own dismissal after Discard doesn't ask again.
    var leaving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val changed = note != savedNote || revisit != savedRevisit
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    fun write(reviewed: Boolean, grade: Boolean? = null, done: () -> Unit) {
        if (saving) return
        saving = true
        val next = record.copy(applicationNote = note, revisit = revisit, reviewedAt = if (reviewed) System.currentTimeMillis() else record.reviewedAt)
        val saved = when {
            grade != null -> next.graded(System.currentTimeMillis(), grade)
            reviewed -> next.copy(dueAt = null, step = 0)
            else -> next
        }
        scope.launch {
            val ok = try { save(saved) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
            saving = false
            if (ok) {
                savedNote = saved.applicationNote
                savedRevisit = saved.revisit
                leaving = true
                done()
            } else failed = true
        }
    }
    fun exit(then: () -> Unit) { if (saving) return; if (changed && !leaving) confirmExit = then else { leaving = true; then() } }
    BrinkSheet(onDismiss = { exit(dismiss) }) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_p15_review_moment), { exit(close) }, headerIcon = BrinkSymbols.GraphicEq)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = BrinkSpacing.space300,
            vertical = BrinkSpacing.space100), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            if (!available) {
                EmptyCollection(stringResource(R.string.brink_p15_review_unavailable), stringResource(R.string.brink_p15_review_unavailable_body),
                    icon = BrinkSymbols.BookmarkBorder, compact = true)
                return@Column
            }
            val title = episode?.title ?: stringResource(R.string.brink_ui_episode_unavailable_76c9fe)
            Text(stringResource(R.string.brink_p15_review_recall), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized)
            Text(if (bookmark.excerpt.isNotBlank()) stringResource(R.string.brink_p15_review_question_capture, title)
                else stringResource(R.string.brink_p15_review_question, title), style = MaterialTheme.typography.bodyLarge)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    TextButton(onClick = { sourceOpen = !sourceOpen }, shapes = ButtonDefaults.shapes()) {
                        Icon(if (sourceOpen) BrinkSymbols.ExpandLess else BrinkSymbols.ExpandMore, null)
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.brink_p15_review_check_source))
                    }
                    AnimatedVisibility(sourceOpen) {
                        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            Text(stringResource(R.string.brink_p15_review_source_ref, id), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.brink_p15_review_saved_position, reviewPosition(bookmark.positionMs)),
                                style = MaterialTheme.typography.labelMedium)
                            if (bookmark.excerpt.isNotBlank()) Text(bookmark.excerpt, style = MaterialTheme.typography.bodyMedium)
                            else Text(stringResource(R.string.brink_p15_review_no_source_text), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (bookmark.note.isNotBlank()) {
                                Text(stringResource(R.string.brink_p15_review_capture_note), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(bookmark.note, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (episode != null) FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); exit { replay(episode) } },
                                shapes = ButtonDefaults.shapes()) {
                                Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.brink_p15_review_replay))
                            }
                        }
                    }
                }
            }
            Text(stringResource(R.string.brink_p15_review_application), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized)
            Text(stringResource(R.string.brink_p15_review_application_help), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(note, { note = it.take(20_000) }, Modifier.fillMaxWidth().heightIn(min = 130.dp),
                enabled = !saving, label = { Text(stringResource(R.string.brink_p15_review_application)) }, shape = brinkInputShape())
            if (saving) LinearProgressIndicator()
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                BrinkSettingsSwitch(stringResource(R.string.brink_p15_review_revisit), "", revisit, !saving) { revisit = it }
            }
            BrinkSettingsHeading(stringResource(R.string.brink_recall_prompt), record.dueAt?.let {
                stringResource(R.string.brink_recall_due,
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())))
            })
            BrinkConnectedRow(2) { index, part ->
                val remembered = index == 1
                val due = record.graded(System.currentTimeMillis(), remembered).dueAt!!
                val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault()))
                FilledTonalButton(enabled = !saving, onClick = { write(true, remembered) { close() } },
                    shapes = part.buttonShapes, interactionSource = part.source, modifier = part.modifier.heightIn(min = 64.dp),
                    contentPadding = PaddingValues(BrinkSpacing.space100),
                    colors = if (remembered) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(if (remembered) R.string.brink_grade_good else R.string.brink_grade_again),
                            style = MaterialTheme.typography.titleSmallEmphasized)
                        Text(date, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            BrinkConnectedRow(2) { index, part ->
                TextButton(enabled = !saving, onClick = {
                    if (index == 1) feedback(BrinkHaptic.Confirm)
                    write(index == 1) { close() }
                }, modifier = part.modifier, shapes = part.buttonShapes, interactionSource = part.source) {
                    Text(stringResource(if (index == 0) R.string.brink_p15_review_save_note else R.string.brink_p15_review_mark_reviewed))
                }
            }
        }
    }
    confirmExit?.let { then ->
        BrinkAlertDialog(onDismissRequest = { confirmExit = null },
            title = { Text(stringResource(R.string.brink_p15_review_save_changes)) },
            confirmButton = { TextButton(onClick = { confirmExit = null; write(false) { then() } }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_p15_review_save_changes_action)) } },
            dismissButton = { Row {
                TextButton(onClick = { confirmExit = null; leaving = true; then() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_review_discard)) }
                TextButton(onClick = { confirmExit = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_review_keep_editing)) }
            } })
    }
    if (failed) BrinkAlertDialog(onDismissRequest = { failed = false },
        title = { Text(stringResource(R.string.brink_p15_review_save_failed)) },
        text = { Text(stringResource(R.string.brink_p15_review_save_failed_body)) },
        confirmButton = { TextButton(onClick = { failed = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_ok)) } })
}
