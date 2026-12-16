package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun brinkShowSortLabel(value: BrinkShowEpisodeSort): String = when (value) {
    // iPhone PodcastEpisodeSortOrder titles, in sentence case.
    BrinkShowEpisodeSort.Newest -> "Newest to oldest"
    BrinkShowEpisodeSort.Oldest -> "Oldest to newest"
    BrinkShowEpisodeSort.TitleAscending -> "Title A to Z"
    BrinkShowEpisodeSort.TitleDescending -> "Title Z to A"
    BrinkShowEpisodeSort.Shortest -> "Shortest to longest"
    BrinkShowEpisodeSort.Longest -> "Longest to shortest"
    BrinkShowEpisodeSort.Serial -> "Season and episode"
}
internal fun brinkShowGroupingLabel(value: BrinkShowEpisodeGrouping): String = when (value) {
    BrinkShowEpisodeGrouping.None -> "No grouping"
    BrinkShowEpisodeGrouping.Downloaded -> "Downloaded"
    BrinkShowEpisodeGrouping.Unplayed -> "Unplayed"
    BrinkShowEpisodeGrouping.Season -> "Seasons"
    BrinkShowEpisodeGrouping.Liked -> "Liked"
}

@Composable
internal fun BrinkShowDisplaySettingsSection(model: BrinkViewModel, version: Long, enabled: Boolean,
    showId: String? = null, legacyOrder: BrinkShowSortOrder = BrinkShowSortOrder.Newest) {
    val context = LocalContext.current
    var failure by remember(showId) { mutableStateOf(false) }
    // The pending choice survives the version bump its own save causes; it clears when the re-read lands.
    // Keying it on the version (and clearing the read first) showed "Loading display settings…" between
    // the tap and the saved value, so the section collapsed and reopened on every choice.
    var draft by remember(showId) { mutableStateOf<BrinkShowDisplayStore.Effective?>(null) }
    val requestKey = Triple(showId, legacyOrder, version)
    val effectiveRead by produceState<Pair<Triple<String?, BrinkShowSortOrder, Long>, BrinkShowDisplayStore.Effective>?>(null, requestKey) {
        failure = false
        try { value = requestKey to withContext(Dispatchers.IO) {
            if (showId == null) BrinkShowDisplayStore.Effective(BrinkShowDisplayStore.defaults(context).settings, true)
            else BrinkShowDisplayStore.effective(context, showId, legacyOrder)
        } } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failure = true }
    }
    val effective = effectiveRead?.takeIf { it.first.first == showId }?.second
    LaunchedEffect(effectiveRead) { if (effectiveRead?.first == requestKey) draft = null }
    var applyToExisting by remember { mutableStateOf(false) }
    BrinkSettingsSection(if (showId == null) stringResource(R.string.brink_ui_episode_list_defaults_89a029) else stringResource(R.string.brink_podcast_settings_sort_group),
        if (showId == null) stringResource(R.string.brink_ui_sort_and_group_podcasts_that_use_app_def_d7ffb4) else null) {
        val current = draft ?: effective
        if (current == null || failure) {
            Text(stringResource(if (failure) R.string.brink_ui2_display_settings_failed else R.string.brink_ui2_display_settings_loading))
        } else {
            if (showId == null) BrinkSettingsSwitch(stringResource(R.string.brink_ui_apply_to_existing_podcasts_2d6c96), stringResource(R.string.brink_ui_also_reset_custom_episode_list_settings_when_chang_0f5c93),
                applyToExisting, enabled) { applyToExisting = it }
            else {
                val defaults = if (current.inherits) {
                    val inherited = effective?.takeIf { it.inherits }?.settings
                    if (inherited == null) stringResource(R.string.brink_ui_inherit_the_default_sort_order_and_grouping_afcf58)
                    else stringResource(
                        R.string.brink_podcast_settings_list_defaults,
                        brinkUiLabel(brinkShowSortLabel(inherited.sort)),
                        brinkUiLabel(brinkShowGroupingLabel(inherited.grouping)),
                    )
                } else ""
                BrinkSettingsSwitch(
                    stringResource(R.string.brink_podcast_settings_custom_list), defaults, !current.inherits, enabled,
                ) { custom ->
                    draft = current.copy(inherits = !custom)
                    model.updateShowDisplay(showId, if (custom) current.settings else null)
                }
            }
            if (showId == null || !current.inherits) {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_sort_episodes_53f86c), current.settings.sort, BrinkShowEpisodeSort.entries, ::brinkShowSortLabel, enabled) { sort ->
                    val settings = current.settings.copy(sort = sort)
                    draft = BrinkShowDisplayStore.Effective(settings, showId == null)
                    model.updateShowDisplaySort(showId, sort, applyToExisting, legacyOrder)
                }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_group_episodes_8c107f), current.settings.grouping, BrinkShowEpisodeGrouping.entries, ::brinkShowGroupingLabel, enabled) { grouping ->
                    val settings = current.settings.copy(grouping = grouping)
                    draft = BrinkShowDisplayStore.Effective(settings, showId == null)
                    model.updateShowDisplayGrouping(showId, grouping, applyToExisting, legacyOrder)
                }
            }
        }
    }
}
