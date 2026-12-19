@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun BrinkShowAlarmPage(show: Show, model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<BrinkAlarm?>(null) }
    var episode by rememberSaveable(show.id) { mutableStateOf<String?>(null) }
    var title by rememberSaveable(show.id) { mutableStateOf("") }
    var minutes by rememberSaveable(show.id) { mutableIntStateOf(-1) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    var pickEpisode by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision++ }
    LaunchedEffect(show.id, revision) {
        try {
            allowed = BrinkAlarm.allowed(app)
            saved = withContext(Dispatchers.IO) { BrinkAlarm.forShow(app, show.id) }?.takeIf { it.at > System.currentTimeMillis() }
            loaded = true
            saved?.let { delay((it.at - System.currentTimeMillis()).coerceAtLeast(1)); revision++ }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    var conflict by remember(show.id) { mutableStateOf<BrinkAlarm.Conflict?>(null) }
    fun save(value: BrinkAlarm?, confirmed: BrinkAlarm.Conflict? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                conflict = withContext(Dispatchers.IO) {
                    if (value != null) check(BrinkAlarm.resolve(app, show.id, value, System.currentTimeMillis()) != null)
                    BrinkAlarm.saveForShow(app, show.id, value, confirmed)
                }
                failed = false
                if (conflict != null) return@launch
                saved = value
                episode = null
                minutes = -1
                revision++
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    val current = saved
    val scheduled = current?.let { Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()) }
    val time = if (minutes >= 0) minutes else scheduled?.let { it.hour * 60 + it.minute } ?: 420
    val target = episode ?: current?.episode.orEmpty()
    val name = if (target.isEmpty()) stringResource(R.string.brink_alarm_latest) else if (episode == null) current?.title.orEmpty() else title
    val active = enabled && loaded && !busy
    val clock = android.text.format.DateFormat.getTimeFormat(context)
    val proposed = BrinkAlarm.next(ZonedDateTime.now(), time / 60, time % 60)
    val proposedTime = Instant.ofEpochMilli(proposed).atZone(ZoneId.systemDefault())
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        if (!loaded && !failed || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) {
            Text(stringResource(R.string.brink_alarm_failed))
            if (!loaded) TextButton({ failed = false; revision++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
        }
        if (!loaded) return@Column
        val editing = current != null && (minutes >= 0 || target != current.episode)
        val (fill, ink) = brinkPastelPair(4)
        Surface(onClick = { pickTime = true }, enabled = active, modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = fill, contentColor = ink) {
            Column(Modifier.padding(BrinkSpacing.space250), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkShapedIcon(BrinkSymbols.Schedule, MaterialShapes.Sunny, ink, fill, size = 44.dp)
                    Text(stringResource(when {
                        !allowed -> R.string.brink_alarm_blocked
                        current == null || editing -> R.string.brink_alarm_time
                        else -> R.string.brink_alarm_active
                    }), Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
                    Icon(BrinkSymbols.Edit, stringResource(R.string.brink_alarm_time))
                }
                Text(clock.format(java.util.Date(proposed)), Modifier.fillMaxWidth(), maxLines = 1,
                    style = MaterialTheme.typography.displayLargeEmphasized.brinkTabular(),
                    autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 64.sp))
                Text(proposedTime.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                    style = MaterialTheme.typography.titleMedium)
            }
        }
        if (editing && current != null) {
            BrinkListeningHint(stringResource(R.string.brink_alarm_active) + " · " + clock.format(java.util.Date(current.at)) +
                " · " + if (current.episode.isEmpty()) stringResource(R.string.brink_alarm_latest) else current.title)
        }
        BrinkSettingsSection(stringResource(R.string.brink_alarm_episode), nativeSegments = true, bottomSpacing = BrinkSpacing.space0) {
            BrinkListeningRow(name, show.title, 0, 1, leading = {
                Cover(show.artwork, size = 52.dp, artworkUrl = show.artworkUrl, showPlaceholder = true, cornerRadius = 12.dp)
            }, enabled = active) { pickEpisode = true }
        }
        BrinkListeningHint(stringResource(R.string.brink_alarm_notice))
        if (!allowed) FilledTonalButton(onClick = {
            failed = runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:" + app.packageName))) }.isFailure
        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_alarm_access)) }
        BrinkConnectedRow(if (current == null) 1 else 2) { index, segment ->
            if (current != null && index == 0) FilledTonalButton(onClick = { save(null) }, enabled = active,
                modifier = segment.modifier.heightIn(min = 56.dp), shapes = segment.buttonShapes, interactionSource = segment.source) {
                Text(stringResource(R.string.brink_alarm_cancel))
            } else Button(onClick = {
                save(BrinkAlarm(target, name, proposed))
            }, enabled = active && allowed && (current == null || minutes >= 0 || target != current.episode),
                modifier = segment.modifier.heightIn(min = 56.dp), shapes = segment.buttonShapes, interactionSource = segment.source) {
                Text(stringResource(if (current == null) R.string.brink_alarm_set else R.string.brink_alarm_replace))
            }
        }
    }
    conflict?.let { clash ->
        BrinkAlertDialog(onDismissRequest = { conflict = null },
            title = { Text(stringResource(R.string.brink_alarm_conflict)) },
            text = { Text(stringResource(R.string.brink_alarm_conflict_detail, clash.name,
                clock.format(java.util.Date(clash.requested.at)))) },
            confirmButton = {
                Button(onClick = { conflict = null; pickTime = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_alarm_other_time))
                }
            },
            dismissButton = {
                TextButton(onClick = { conflict = null; save(clash.requested, clash) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_alarm_anyway))
                }
            })
    }
    if (pickTime) {
        val picker = rememberTimePickerState(time / 60, time % 60, android.text.format.DateFormat.is24HourFormat(context))
        BrinkAlertDialog(onDismissRequest = { pickTime = false }, title = { Text(stringResource(R.string.brink_alarm_time)) },
            text = { TimeInput(picker) }, confirmButton = {
                TextButton(onClick = { minutes = picker.hour * 60 + picker.minute; pickTime = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(android.R.string.ok))
                }
            }, dismissButton = { TextButton({ pickTime = false }) { Text(stringResource(android.R.string.cancel)) } })
    }
    if (pickEpisode) AlarmEpisodes(show.id, target, model, { pickEpisode = false }) { selected ->
        episode = selected?.id.orEmpty()
        title = selected?.title.orEmpty()
        pickEpisode = false
    }
}

@Composable
private fun AlarmEpisodes(show: String, target: String, model: BrinkViewModel, dismiss: () -> Unit, select: (Episode?) -> Unit) {
    var offset by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    val result by produceState<Result<BrinkEpisodePreviewPage>?>(null, offset, retry) {
        value = null
        try { value = Result.success(model.readCatalog { app, _ -> BrinkCatalogStore.showPreviewPage(app, show, offset, 24) }) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { value = Result.failure(e) }
    }
    val page = result?.getOrNull()
    BrinkPlaybackModalSheet(stringResource(R.string.brink_alarm_episode), dismiss, itemSpacing = BrinkSpacing.space25, listState = key(offset) { androidx.compose.foundation.lazy.rememberLazyListState() }) {
        item {
            Box(Modifier.padding(bottom = BrinkSpacing.space150)) {
                BrinkListeningRow(stringResource(R.string.brink_alarm_latest), stringResource(R.string.brink_alarm_latest_help),
                    0, 1, leading = { BrinkSettingsGlyph(BrinkSymbols.Schedule, MaterialShapes.Sunny, 4) },
                    selected = target.isEmpty(), enabled = page != null && page.total > 0) { select(null) }
            }
        }
        when {
            result == null -> item { LinearProgressIndicator() }
            page == null -> item { TextButton({ retry++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) } }
            page.total == 0 -> item { Text(stringResource(R.string.brink_alarm_empty)) }
            else -> {
                itemsIndexed(page.episodes, key = { _, it -> it.id }) { index, row ->
                    BrinkListeningRow(row.title, row.date, index, page.episodes.size, leading = { BrinkListeningCover(row) },
                        selected = target == row.id, enabled = !BrinkYouTubeFeedUrl.isWatch(row)) { select(row) }
                }
                if (page.total > 24) item {
                    BrinkConnectedRow(2) { i, part ->
                        FilledTonalButton(onClick = { offset = if (i == 0) (offset - 24).coerceAtLeast(0) else page.nextOffset },
                            enabled = if (i == 0) offset > 0 else page.nextOffset < page.total,
                            modifier = part.modifier, shapes = part.buttonShapes, interactionSource = part.source) {
                            Text(stringResource(if (i == 0) R.string.brink_alarm_prev else R.string.brink_alarm_next))
                        }
                    }
                }
            }
        }
    }
}
