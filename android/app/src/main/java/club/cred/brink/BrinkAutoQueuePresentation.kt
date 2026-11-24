@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class AutoQueueShowOption(val id: String, val title: String)
private data class AutoQueuePresentationSnapshot(
    val version: Long, val settings: BrinkAutoQueueSettings, val modes: Map<String, BrinkAutoQueueMode>,
    val shows: List<AutoQueueShowOption>,
)
private data class AutoQueuePresentationRead(val version: Long, val value: AutoQueuePresentationSnapshot? = null, val failed: Boolean = false)

/** Metadata-only settings view. The queue mailbox and release ledgers never enter UI state. */
@Composable
internal fun BrinkAutoQueueSettingsSection(model: BrinkViewModel, state: BrinkState, enabled: Boolean = true) {
    val context = LocalContext.current.applicationContext
    val version = state.autoQueueVersion
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember { mutableIntStateOf(0) }
    var choosingShows by rememberSaveable { mutableStateOf(false) }
    val read by produceState<AutoQueuePresentationRead?>(null, version, readable, state.shows, state.followed, retry) {
        value = null
        if (!readable) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val epoch = BrinkStorage.restoreEpoch()
                val settings = BrinkAutoQueueStore.state(context)
                val coroutine = currentCoroutineContext()
                val headers = state.shows.asSequence().filter { it.id in state.followed && it.id != "local-files" }
                    .map { coroutine.ensureActive(); AutoQueueShowOption(it.id, it.title) }
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }).toList()
                coroutine.ensureActive()
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) null
                else AutoQueuePresentationRead(version, AutoQueuePresentationSnapshot(version, settings.settings, settings.modes, headers))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { AutoQueuePresentationRead(version, failed = true) }
        }
    }
    val current = read?.takeIf { it.version == version }
    val snapshot = current?.value
    BrinkSettingsSection(stringResource(R.string.brink_ui_automatic_up_next_2f8376), stringResource(R.string.brink_ui_add_future_releases_from_selected_podcasts_existin_12b067)) {
        when {
            !readable -> AutoQueueStatus("Automatic queue settings are unavailable while your library is loading or restoring.")
            current?.failed == true -> AutoQueueLoadFailure { retry++ }
            snapshot == null -> AutoQueueStatus("Loading automatic queue settings…", loading = true)
            else -> {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_auto_add_limit_a89df5), snapshot.settings.limit,
                    (listOf(10, 25, 50, 100, 200, 500) + snapshot.settings.limit).distinct().sorted(), { "$it pending episodes" }, enabled) {
                    model.updateAutoQueueLimit(it)
                }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_when_the_limit_is_reached_aea57a), snapshot.settings.limitBehaviour, BrinkAutoQueueLimitBehaviour.entries,
                    { if (it == BrinkAutoQueueLimitBehaviour.StopAdding) "Stop adding" else "Only add to top" }, enabled) {
                    model.updateAutoQueueLimitBehaviour(it)
                }
                val active = snapshot.shows.count { snapshot.modes[it.id]?.let { mode -> mode != BrinkAutoQueueMode.Off } == true }
                BrinkSettingsAction(stringResource(R.string.brink_ui_choose_podcasts_40f9d3), "$active of ${snapshot.shows.size} podcasts enabled", Icons.Default.PlaylistAdd,
                    enabled && snapshot.shows.isNotEmpty()) { choosingShows = true }
                AutoQueueStatus(if (snapshot.settings.limitBehaviour == BrinkAutoQueueLimitBehaviour.StopAdding)
                    "When the limit is reached, new automatic additions are skipped. Manual queue items stay in place."
                    else "When the limit is reached, Play next releases go to the top and the last episode in Up Next is removed. Play last releases are skipped.")
            }
        }
    }
    if (choosingShows) {
        var query by rememberSaveable { mutableStateOf("") }
        var visible by rememberSaveable(query) { mutableIntStateOf(80) }
        val filtered by produceState<List<AutoQueueShowOption>>(emptyList(), snapshot?.shows, query) {
            val options = snapshot?.shows.orEmpty()
            value = withContext(Dispatchers.Default) {
                val coroutine = currentCoroutineContext()
                options.filter { coroutine.ensureActive(); it.title.contains(query.trim(), ignoreCase = true) }
            }
        }
        BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_automatic_up_next_podcasts_391609), { choosingShows = false }) {
            item {
                OutlinedTextField(query, { query = it.take(120) }, label = { Text(stringResource(R.string.brink_ui_find_a_followed_podcast_43f99d)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
            }
            when {
                current?.failed == true -> item { AutoQueueLoadFailure { retry++ } }
                snapshot == null -> item { AutoQueueStatus("Loading podcasts…", loading = true) }
                filtered.isEmpty() -> item { AutoQueueStatus("No followed podcasts match this search.") }
                else -> {
                    items(minOf(visible, filtered.size), key = { filtered[it].id }) { index ->
                        val show = filtered[index]
                        BrinkSettingsChoice(show.title, snapshot.modes[show.id] ?: BrinkAutoQueueMode.Off,
                            BrinkAutoQueueMode.entries, ::autoQueueModeLabel, enabled) { mode ->
                            model.updateAutoQueueMode(show.id, mode)
                        }
                    }
                    if (visible < filtered.size) item {
                        TextButton(onClick = { visible = (visible + 80).coerceAtMost(filtered.size) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.brink_ui_show_more_podcasts_ee5d0b))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkShowAutoQueueSettingsSection(showId: String, model: BrinkViewModel, version: Long, enabled: Boolean = true) {
    val context = LocalContext.current.applicationContext
    var retry by remember(showId) { mutableIntStateOf(0) }
    val read by produceState<AutoQueuePresentationRead?>(null, showId, version, enabled, retry) {
        value = null
        if (!enabled) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val epoch = BrinkStorage.restoreEpoch()
                val mode = BrinkAutoQueueStore.mode(context, showId)
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) null
                else AutoQueuePresentationRead(version, AutoQueuePresentationSnapshot(version, BrinkAutoQueueSettings(), mapOf(showId to mode), emptyList()))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { AutoQueuePresentationRead(version, failed = true) }
        }
    }
    val current = read?.takeIf { it.version == version }
    BrinkSettingsSection(stringResource(R.string.brink_ui_automatic_up_next_2f8376), stringResource(R.string.brink_ui_choose_where_future_releases_from_this_podcast_app_12ec2e)) {
        when {
            !enabled -> AutoQueueStatus("Follow this podcast to enable automatic queue settings. Controls are paused while loading or restoring.")
            current?.failed == true -> AutoQueueLoadFailure { retry++ }
            current?.value == null -> AutoQueueStatus("Loading automatic queue settings…", loading = true)
            else -> BrinkSettingsChoice(stringResource(R.string.brink_ui_add_new_episodes_9d7d6f), current.value.modes[showId] ?: BrinkAutoQueueMode.Off,
                BrinkAutoQueueMode.entries, ::autoQueueModeLabel, enabled) { model.updateAutoQueueMode(showId, it) }
        }
    }
}

private fun autoQueueModeLabel(mode: BrinkAutoQueueMode): String = when (mode) {
    BrinkAutoQueueMode.Off -> "Off"
    BrinkAutoQueueMode.Next -> "Play next"
    BrinkAutoQueueMode.Last -> "Play last"
}

@Composable
private fun AutoQueueStatus(message: String, loading: Boolean = false) {
    ListItem(content = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        leadingContent = if (loading) ({ CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }) else null,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@Composable
private fun AutoQueueLoadFailure(retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.brink_ui_automatic_queue_settings_could_not_load_ebc001), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = retry, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_retry_942087))
        }
    }
}
