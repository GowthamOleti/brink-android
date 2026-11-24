package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun brinkShowSortLabel(value: BrinkShowEpisodeSort): String = when (value) {
    BrinkShowEpisodeSort.Newest -> "Newest first"
    BrinkShowEpisodeSort.Oldest -> "Oldest first"
    BrinkShowEpisodeSort.TitleAscending -> "Title: A–Z"
    BrinkShowEpisodeSort.TitleDescending -> "Title: Z–A"
    BrinkShowEpisodeSort.Shortest -> "Shortest first"
    BrinkShowEpisodeSort.Longest -> "Longest first"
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
    var draft by remember(showId, version) { mutableStateOf<BrinkShowDisplayStore.Effective?>(null) }
    val requestKey = Triple(showId, legacyOrder, version)
    val effectiveRead by produceState<Pair<Triple<String?, BrinkShowSortOrder, Long>, BrinkShowDisplayStore.Effective>?>(null, requestKey) {
        value = null; failure = false
        try { value = requestKey to withContext(Dispatchers.IO) {
            if (showId == null) BrinkShowDisplayStore.Effective(BrinkShowDisplayStore.defaults(context).settings, true)
            else BrinkShowDisplayStore.effective(context, showId, legacyOrder)
        } } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failure = true }
    }
    val effective = effectiveRead?.takeIf { it.first == requestKey }?.second
    LaunchedEffect(effective) { if (effective != null) draft = null }
    var applyToExisting by remember { mutableStateOf(false) }
    BrinkSettingsSection(if (showId == null) "Episode list defaults" else "Episode list",
        if (showId == null) "Sort and group podcasts that use app defaults" else "Choose how this podcast’s episodes are arranged") {
        val current = draft ?: effective
        if (current == null || failure) {
            Text(if (failure) "Display settings could not load. Reopen settings to try again." else "Loading display settings…")
        } else {
            if (showId == null) BrinkSettingsSwitch(stringResource(R.string.brink_ui_apply_to_existing_podcasts_2d6c96), stringResource(R.string.brink_ui_also_reset_custom_episode_list_settings_when_chang_0f5c93),
                applyToExisting, enabled) { applyToExisting = it }
            else BrinkSettingsSwitch(stringResource(R.string.brink_ui_use_app_defaults_0f89d7), stringResource(R.string.brink_ui_inherit_the_default_sort_order_and_grouping_afcf58), current.inherits, enabled) { inherit ->
                draft = current.copy(inherits = inherit)
                model.updateShowDisplay(showId, if (inherit) null else current.settings)
            }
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
