@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.unit.dp


import android.app.DownloadManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException

@Composable
internal fun BrinkMixEditIcon(editing: Boolean) {
    Icon(if (editing) BrinkSymbols.Check else BrinkSymbols.Edit,
        stringResource(if (editing) R.string.brink_ui_done_11a676 else R.string.brink_mix_edit))
}

internal data class CommutePick(val episode: Episode, val ms: Long, val rank: Int)
internal object BrinkCommute {
    // Round up to 15 seconds so a mix never runs over the budget due to rounding.
    fun fit(rows: List<CommutePick>, minutes: Int): List<CommutePick> {
        val slots = minutes.coerceIn(1, 120) * 4
        data class Plan(val picks: List<CommutePick>, val rank: Int)
        val plans = arrayOfNulls<Plan>(slots + 1)
        plans[0] = Plan(emptyList(), 0)
        for (row in rows.distinctBy { it.episode.id }.sortedByDescending { it.rank }) {
            if (row.ms !in 1..slots * 15000L) continue
            val cost = ((row.ms + 14999) / 15000).toInt()
            for (i in slots downTo cost) {
                val old = plans[i - cost] ?: continue
                if (old.picks.size >= 8) continue
                val score = old.rank + row.rank - if (old.picks.any { it.episode.showId == row.episode.showId }) 4 else 0
                if (plans[i] == null || score > plans[i]!!.rank) plans[i] = Plan(old.picks + row, score)
            }
        }
        return plans.filterNotNull().maxBy { plan -> plan.picks.sumOf { it.ms } + plan.rank * 15000L }.picks
    }

    suspend fun build(state: BrinkState, model: BrinkViewModel, minutes: Int, mood: Int, offline: Boolean) =
        model.readCatalog { app, check ->
            val rows = linkedMapOf<String, CommutePick>()
            val shows = state.shows.filter { it.id in state.followed }.sortedByDescending { state.showPreferences[it.id]?.priority == true }
            val genres = state.shows.associate { it.id to (it.genres + it.category).joinToString(" ").lowercase() }
            val tags = when (mood) {
                1 -> listOf("science","education","technology","history","business","health")
                2 -> listOf("comedy","humor","improv")
                3 -> listOf("news","politics","daily","sports")
                else -> emptyList()
            }
            fun matches(id: String) = tags.any { it in genres[id].orEmpty() }
            val queued = state.queue.toHashSet().apply { addAll(BrinkNamedQueues.parkedBeforeMix(app)) }
            fun add(e: Episode) {
                if (e.id == state.current?.id || e.id in queued || e.id in state.completed || e.id in state.archived ||
                    e.id in rows || BrinkYouTubeFeedUrl.isWatch(e) || e.publishedAt > System.currentTimeMillis()) return
                val downloaded = state.downloads[e.id]?.let { it.status == DownloadManager.STATUS_SUCCESSFUL && !it.localUri.isNullOrBlank() } == true
                if (offline && !downloaded && e.showId != "local-files") return
                val duration = BrinkQueueListeningTime.remaining(BrinkQueueDuration(e.id, e.showId, BrinkQueueListeningTime.duration(e.durationSeconds)),
                    state.resumes, state.completed, state.playbackSettings.speed, state.showPreferences, true) ?: return
                if (duration !in 1..minutes * 60000L) return
                val rank = (if (matches(e.showId)) 10 else 0) +
                    (if (downloaded) 2 else 0) + (if (e.id in state.resumes) 2 else 0)
                rows[e.id] = CommutePick(e, duration, rank)
            }
            if (offline) state.downloads.keys.take(96).chunked(32).forEach { ids ->
                check()
                BrinkCatalogStore.previews(app, ids).filterNotNull().forEach(::add)
            }
            for (show in shows.sortedByDescending { matches(it.id) }.take(24)) {
                check()
                BrinkCatalogStore.showPreviewPage(app, show.id, 0, 6).episodes.forEach(::add)
            }
            fit(rows.values.toList(), minutes)
        }
}

@Composable
internal fun BrinkCommuteSheet(state: BrinkState, model: BrinkViewModel, onStarted: () -> Unit = {}, close: () -> Unit) {
    val label = stringResource(R.string.brink_commute)
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var mood by rememberSaveable { mutableIntStateOf(0) }
    var offline by rememberSaveable { mutableStateOf(BrinkConnectivity.online.value == false) }
    var attempt by remember { mutableIntStateOf(0) }
    val result by key(minutes, mood, offline, attempt, state.catalogVersion, state.current?.id, state.queue, state.playbackSettings.speed, state.showPreferences, state.completed, state.archived) {
        produceState<Result<List<CommutePick>>?>(null) {
            try { value = Result.success(BrinkCommute.build(state, model, minutes, mood, offline)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { value = Result.failure(e) }
        }
    }
    val suggested = result?.getOrNull().orEmpty()
    var editing by rememberSaveable(minutes, mood, offline) { mutableStateOf(false) }
    var order by rememberSaveable(minutes, mood, offline) { mutableStateOf<List<String>?>(null) }
    val rows = order?.let { ids ->
        val available = suggested.associateBy { it.episode.id }
        ids.mapNotNull(available::get).ifEmpty { suggested }
    } ?: suggested
    val resources = androidx.compose.ui.platform.LocalResources.current
    BrinkPlaybackModalSheet(label, close, headerIcon = BrinkSymbols.Schedule, itemSpacing = BrinkSpacing.space150,
        floatingActions = { dismiss ->
            if (rows.isNotEmpty()) Button(
                onClick = { model.playCommute(rows.map { it.episode }, onStarted); dismiss() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                enabled = state.connected && !state.restoring && !state.bulkWorking, shapes = ButtonDefaults.shapes(),
            ) {
                Icon(BrinkSymbols.PlayArrow, null)
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_mix_start, BrinkShareLinks.clock(rows.sumOf { it.ms })),
                    style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }) {
        item {
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                BrinkSettingsStepSlider(stringResource(R.string.brink_commute_time), minutes, listOf(15, 30, 45, 60, 90, 120),
                    { resources.getString(R.string.brink_commute_minutes, it) }, enabled = true) { minutes = it }
                BrinkSettingsSwitch(stringResource(R.string.brink_mix_offline), "", offline, true,
                    leading = { Icon(BrinkSymbols.Download, null) }) { offline = it }
            }
        }
        item {
            BrinkPlayerSettingsSegments(listOf(R.string.brink_mix_any, R.string.brink_mix_learn, R.string.brink_mix_laugh,
                R.string.brink_mix_news).map { stringResource(it) }, mood, { true }, { mood = it }, Modifier.fillMaxWidth())
        }
        item {
            when {
                result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result?.isFailure == true -> FilledTonalButton({ attempt++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                rows.isEmpty() -> BrinkListeningHint(stringResource(R.string.brink_mix_empty))
                else -> {
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                BrinkSettingsHeading(stringResource(R.string.brink_queue_waiting_count, rows.size))
                            }
                            if (editing && order != null) TextButton(onClick = { order = null }) {
                                Text(stringResource(R.string.brink_ui_reset_daee76))
                            }
                            if (rows.size > 1 || editing || order != null) IconButton(onClick = { editing = !editing }) {
                                BrinkMixEditIcon(editing)
                            }
                        }
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                            rows.forEachIndexed { index, pick ->
                                key(pick.episode.id) {
                                    Column(Modifier.fillMaxWidth().brinkSheetResize()) {
                                        BrinkListeningEpisode(pick.episode, BrinkShareLinks.clock(pick.ms))
                                        if (editing) Box(Modifier.align(Alignment.End).padding(end = BrinkSpacing.space100)) {
                                            val ids = rows.map { it.episode.id }
                                            BrinkSheetOrderButtons(pick.episode.title, index, rows.lastIndex, enabled = true,
                                                extra = BrinkIconAction(BrinkSymbols.RemoveCircleOutline,
                                                    stringResource(R.string.brink_mix_remove, pick.episode.title), rows.size > 1) {
                                                    order = ids - pick.episode.id
                                                }) { delta ->
                                                order = ids.toMutableList().apply { add(index + delta, removeAt(index)) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        BrinkListeningHint(stringResource(R.string.brink_mix_note))
                        if (rows.any { model.shouldWarnBeforeStreaming(it.episode) }) {
                            Text(stringResource(R.string.brink_mix_metered), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
    }
}
