@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.launch

private data class AutoQueueShowOption(val id: String, val title: String)
private data class AutoQueuePresentationSnapshot(
    val version: Long, val settings: BrinkAutoQueueSettings, val modes: Map<String, BrinkAutoQueueMode>,
    val shows: List<AutoQueueShowOption>, val showLimits: Map<String, Int> = emptyMap(),
)
private data class AutoQueuePresentationRead(val version: Long, val value: AutoQueuePresentationSnapshot? = null, val failed: Boolean = false)

/** Metadata-only settings view. The queue mailbox and release ledgers never enter UI state. */
@Composable
internal fun BrinkAutoQueueSettingsSection(model: BrinkViewModel, state: BrinkState, enabled: Boolean = true) {
    val context = LocalContext.current.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    val version = state.autoQueueVersion
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember { mutableIntStateOf(0) }
    var choosingShows by rememberSaveable { mutableStateOf(false) }
    // Re-reads keep the last settings on screen. Clearing first collapsed the section into a loading row
    // and back after every choice and every feed refresh, so the Settings page jumped under the finger.
    val read by produceState<AutoQueuePresentationRead?>(null, version, readable, state.catalogVersion, state.followed, retry) {
        if (!readable) { value = null; return@produceState }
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
    val current = read?.takeIf { it.version == version || it.value != null }
    val snapshot = current?.value
    BrinkSettingsSection(stringResource(R.string.brink_ui_automatic_up_next_2f8376), stringResource(R.string.brink_ui_add_future_releases_from_selected_podcasts_existin_12b067)) {
        when {
            !readable -> AutoQueueStatus(stringResource(R.string.brink_ui_automatic_queue_settings_are_unavailable_bcad84))
            current?.failed == true -> AutoQueueLoadFailure { retry++ }
            snapshot == null -> AutoQueueStatus(stringResource(R.string.brink_ui_loading_automatic_queue_settings_b95b79), loading = true)
            else -> {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_auto_add_limit_a89df5), snapshot.settings.limit,
                    BrinkAutoQueueSettings.choices(snapshot.settings.limit), { if (it == BrinkAutoQueueSettings.OFF) "Off"
                        else resources.getQuantityString(R.plurals.brink_ui_pending_episodes_8716ee, it, it) }, enabled) {
                    model.updateAutoQueueLimit(it)
                }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_when_the_limit_is_reached_aea57a), snapshot.settings.limitBehaviour, BrinkAutoQueueLimitBehaviour.entries,
                    { if (it == BrinkAutoQueueLimitBehaviour.StopAdding) "Stop adding" else "Only add to top" }, enabled) {
                    model.updateAutoQueueLimitBehaviour(it)
                }
                val active = snapshot.shows.count { snapshot.modes[it.id]?.let { mode -> mode != BrinkAutoQueueMode.Off } == true }
                BrinkSettingsAction(stringResource(R.string.brink_ui_choose_podcasts_40f9d3), pluralStringResource(R.plurals.brink_ui_of_podcasts_enabled_e055c9, snapshot.shows.size, active, snapshot.shows.size), BrinkSymbols.PlaylistAdd,
                    enabled && snapshot.shows.isNotEmpty()) { choosingShows = true }
                AutoQueueStatus(stringResource(if (snapshot.settings.limitBehaviour == BrinkAutoQueueLimitBehaviour.StopAdding)
                    R.string.brink_ui_when_the_limit_is_reached_new_automatic_ff6a8f
                    else R.string.brink_ui_at_the_limit_play_next_can_replace_a_pla_e0ed92))
            }
        }
    }
    if (choosingShows) {
        var query by rememberSaveable { mutableStateOf("") }
        var visible by rememberSaveable(query) { mutableIntStateOf(80) }
        val results by produceState<Pair<String, List<AutoQueueShowOption>>?>(null, snapshot?.shows, query) {
            val options = snapshot?.shows ?: return@produceState
            value = withContext(Dispatchers.Default) {
                val coroutine = currentCoroutineContext()
                val term = query.trim()
                query to options.filter { coroutine.ensureActive(); it.title.contains(term, ignoreCase = true) }
            }
        }
        val filtered = results?.takeIf { it.first == query }?.second
        BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_automatic_up_next_podcasts_391609), { choosingShows = false }, headerIcon = BrinkSymbols.PlaylistAdd,
            itemSpacing = ListItemDefaults.SegmentedGap) {
            item {
                BrinkPageSearchField(query, stringResource(R.string.brink_ui_find_a_followed_podcast_43f99d),
                    Modifier.padding(bottom = BrinkSpacing.space150)) { query = it.take(120) }
            }
            when {
                current?.failed == true -> item { AutoQueueLoadFailure { retry++ } }
                snapshot == null || filtered == null -> item { AutoQueueStatus(stringResource(R.string.brink_ui_loading_podcasts_f488ba), loading = true) }
                filtered.isEmpty() -> item {
                    EmptyCollection(stringResource(R.string.brink_library_no_matches), stringResource(R.string.brink_empty_search_support),
                        icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
                    }
                }
                else -> {
                    items(minOf(visible, filtered.size), key = { filtered[it].id }) { index ->
                        val show = filtered[index]
                        BrinkSettingsChoice(show.title, snapshot.modes[show.id] ?: BrinkAutoQueueMode.Off,
                            BrinkAutoQueueMode.entries, ::autoQueueModeLabel, enabled, literalTitle = true) { mode ->
                            model.updateAutoQueueMode(show.id, mode)
                        }
                    }
                    if (visible < filtered.size) item {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { visible = (visible + 80).coerceAtMost(filtered.size) }, modifier = Modifier.fillMaxWidth()) {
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
    val resources = androidx.compose.ui.platform.LocalResources.current
    var retry by remember(showId) { mutableIntStateOf(0) }
    var filtersOpen by remember(showId) { mutableStateOf(false) }
    val read by produceState<AutoQueuePresentationRead?>(null, showId, version, enabled, retry) {
        if (!enabled) { value = null; return@produceState }
        value = withContext(Dispatchers.IO) {
            try {
                val epoch = BrinkStorage.restoreEpoch()
                val mode = BrinkAutoQueueStore.mode(context, showId)
                val showLimit = BrinkAutoQueueStore.showLimit(context, showId)
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) null
                else AutoQueuePresentationRead(version, AutoQueuePresentationSnapshot(version, BrinkAutoQueueSettings(), mapOf(showId to mode), emptyList(),
                    showLimit?.let { mapOf(showId to it) }.orEmpty()))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { AutoQueuePresentationRead(version, failed = true) }
        }
    }
    val current = read?.takeIf { it.version == version || it.value != null }
    BrinkSettingsSection(stringResource(R.string.brink_ui_automatic_up_next_2f8376), stringResource(R.string.brink_ui_choose_where_future_releases_from_this_podcast_app_12ec2e)) {
        when {
            !enabled -> AutoQueueStatus(stringResource(R.string.brink_ui_follow_this_podcast_to_enable_automatic_6e7c20))
            current?.failed == true -> AutoQueueLoadFailure { retry++ }
            current?.value == null -> AutoQueueStatus(stringResource(R.string.brink_ui_loading_automatic_queue_settings_b95b79), loading = true)
            else -> {
                val mode = current.value.modes[showId] ?: BrinkAutoQueueMode.Off
                BrinkSettingsChoice(stringResource(R.string.brink_ui_add_new_episodes_9d7d6f), mode,
                    BrinkAutoQueueMode.entries, ::autoQueueModeLabel, enabled) { model.updateAutoQueueMode(showId, it) }
                if (mode != BrinkAutoQueueMode.Off) {
                    val limit = current.value.showLimits[showId]
                    BrinkSettingsChoice(
                        stringResource(R.string.brink_podcast_settings_queue_limit),
                        limit,
                        (listOf<Int?>(null, 1, 2, 3, 5, 10) + listOfNotNull(limit)).distinct(),
                        { if (it == null) resources.getString(R.string.brink_ui_no_limit_10850b) else resources.getQuantityString(R.plurals.brink_queue_episodes, it, it) },
                        enabled,
                    ) { model.updateAutoQueueShowLimit(showId, it) }
                    val filter = model.state.collectAsState().value.showPreferences[showId]?.autoQueueFilter
                    BrinkSettingsAction(stringResource(when {
                            filter?.hasFilters == true -> R.string.brink_p12_custom_filters_daily_limit
                            else -> R.string.brink_p12_filters_daily_limit
                        }), filter?.dailyLimit?.let { resources.getQuantityString(R.plurals.brink_p12_daily_limit_value, it, it) }.orEmpty(),
                        BrinkSymbols.Tune, enabled = enabled) { filtersOpen = true }
                    Text(stringResource(if (mode == BrinkAutoQueueMode.Next) R.string.brink_p12_auto_add_front else R.string.brink_p12_auto_add_end) +
                        " " + stringResource(R.string.brink_p12_auto_add_starts_newest),
                        Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BrinkAutoQueueCheckNow(showId)
                    if (filtersOpen) BrinkAutoQueueFilterSheet(filter ?: BrinkAutoQueueFilter(),
                        onSave = { next -> model.updateShowPreferences(showId) { it.copy(autoQueueFilter = next.normalized().takeUnless { f -> f.isEmpty }) } },
                        onDismiss = { filtersOpen = false })
                }
            }
        }
    }
}

/** Episode filters and daily limit for one show's Auto Add. Changes apply to future releases. */
@Composable
private fun BrinkAutoQueueFilterSheet(initial: BrinkAutoQueueFilter, onSave: (BrinkAutoQueueFilter) -> Unit, onDismiss: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val feedback = LocalBrinkFeedback.current
    var draft by remember { mutableStateOf(initial) }
    val minutes = listOf<Int?>(null, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180)
    fun minuteLabel(value: Int?) = if (value == null) resources.getString(R.string.brink_p12_any_length)
        else resources.getQuantityString(R.plurals.brink_p12_minutes, value, value)
    BrinkPlaybackModalSheet(resources.getString(R.string.brink_p12_episode_filters), onDismiss, headerIcon = BrinkSymbols.FilterList, itemSpacing = BrinkSpacing.space150,
        floatingActions = { dismiss ->
            BrinkSheetApplyToolbar(draft.normalized() != initial.normalized(), onCancel = dismiss, onApply = {
                feedback(BrinkHaptic.Confirm)
                onSave(draft)
                dismiss()
            })
        }) {
        item("length") {
            BrinkSettingsSection(stringResource(R.string.brink_ui_duration_4fc52a), stringResource(R.string.brink_p12_unknown_length_passes)) {
                // Setting one bound past the other drags the other with it, as on iPhone.
                BrinkSettingsChoice(stringResource(R.string.brink_p12_minimum_length), draft.minMinutes, minutes, ::minuteLabel) { value ->
                    draft = draft.copy(minMinutes = value, maxMinutes = draft.maxMinutes?.let { max -> if (value != null && value > max) value else max })
                }
                BrinkSettingsChoice(stringResource(R.string.brink_p12_maximum_length), draft.maxMinutes, minutes, ::minuteLabel) { value ->
                    draft = draft.copy(maxMinutes = value, minMinutes = draft.minMinutes?.let { min -> if (value != null && value < min) value else min })
                }
            }
        }
        item("title") {
            BrinkSettingsSection(stringResource(R.string.brink_p12_episode_title)) {
                Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    OutlinedTextField(draft.titleIncludes, { draft = draft.copy(titleIncludes = it.take(BrinkAutoQueueFilter.MAX_WORDS_LENGTH)) },
                        label = { Text(stringResource(R.string.brink_p12_title_includes)) },
                        placeholder = { Text(stringResource(R.string.brink_p12_any_of_these_words)) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = brinkInputShape())
                    OutlinedTextField(draft.titleExcludes, { draft = draft.copy(titleExcludes = it.take(BrinkAutoQueueFilter.MAX_WORDS_LENGTH)) },
                        label = { Text(stringResource(R.string.brink_p12_title_excludes)) },
                        placeholder = { Text(stringResource(R.string.brink_p12_none_of_these_words)) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = brinkInputShape())
                }
            }
        }
        item("kinds") {
            BrinkSettingsSection(stringResource(R.string.brink_p15_au_episode_kinds)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_include_trailers), stringResource(R.string.brink_p15_au_include_trailers_help),
                    draft.includeTrailers, true) { draft = draft.copy(includeTrailers = it) }
                BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_current_season), stringResource(R.string.brink_p15_au_current_season_help),
                    draft.currentSeasonOnly, true) { draft = draft.copy(currentSeasonOnly = it) }
            }
        }
        item("daily") {
            BrinkSettingsSection(stringResource(R.string.brink_p12_daily_queue_limit), stringResource(R.string.brink_p12_daily_limit_footer)) {
                BrinkSettingsChoice(stringResource(R.string.brink_p12_daily_queue_limit), draft.dailyLimit, BrinkAutoQueueFilter.dailyChoices,
                    { if (it == null) resources.getString(R.string.brink_ui_no_limit_10850b) else resources.getQuantityString(R.plurals.brink_p12_daily_limit_value, it, it) }) {
                    draft = draft.copy(dailyLimit = it)
                }
            }
        }
        item("note") {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(stringResource(R.string.brink_p12_filters_future_only), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (draft.hasFilters) TextButton(onClick = { feedback(BrinkHaptic.Press); draft = draft.copy(minMinutes = null, maxMinutes = null,
                    titleIncludes = "", titleExcludes = "", includeTrailers = false, currentSeasonOnly = false) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p12_reset_filters)) }
            }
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
        leadingContent = if (loading) ({ BrinkInlineLoadingIndicator(size = 20.dp) }) else null,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@Composable
private fun AutoQueueLoadFailure(retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(stringResource(R.string.brink_ui_automatic_queue_settings_could_not_load_ebc001), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = retry, shapes = ButtonDefaults.shapes()) {
            Icon(BrinkSymbols.Refresh, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_retry_942087))
        }
    }
}

/** iPhone "Check for New Episodes": refresh this show now and add what its Auto Add rules allow. */
@Composable
private fun BrinkAutoQueueCheckNow(showId: String) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    var checking by remember(showId) { mutableStateOf(false) }
    var succeeded by remember(showId) { mutableStateOf<Boolean?>(null) }
    ListItem(content = { Text(stringResource(R.string.brink_p15_show_check_new)) },
        leadingContent = { Icon(BrinkSymbols.Refresh, null) },
        trailingContent = if (checking) ({ LoadingIndicator(Modifier.size(32.dp)) }) else null,
        enabled = !checking,
        onClick = {
            feedback(BrinkHaptic.Press); checking = true; succeeded = null
            scope.launch {
                val result = try { BrinkAutoQueueAutomation.run(context, onlyShow = showId) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                succeeded = result != null && result.failed == 0 && !result.stale && result.committed == result.attempted && result.attempted > 0
                checking = false
            }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
    succeeded?.let { ok ->
        Text(stringResource(if (ok) R.string.brink_p15_show_check_done else R.string.brink_p15_show_check_failed),
            Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
