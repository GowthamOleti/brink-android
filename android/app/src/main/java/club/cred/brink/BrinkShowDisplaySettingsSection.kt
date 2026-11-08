package club.cred.brink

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
            if (showId == null) BrinkSettingsSwitch("Apply to existing podcasts", "Also reset custom episode list settings when changing a default",
                applyToExisting, enabled) { applyToExisting = it }
            else BrinkSettingsSwitch("Use app defaults", "Inherit the default sort order and grouping", current.inherits, enabled) { inherit ->
                draft = current.copy(inherits = inherit)
                model.updateShowDisplay(showId, if (inherit) null else current.settings)
            }
            BrinkSettingsChoice("Sort episodes", current.settings.sort, BrinkShowEpisodeSort.entries, ::brinkShowSortLabel, enabled) { sort ->
                val settings = current.settings.copy(sort = sort)
                draft = BrinkShowDisplayStore.Effective(settings, showId == null)
                model.updateShowDisplaySort(showId, sort, applyToExisting, legacyOrder)
            }
            BrinkSettingsChoice("Group episodes", current.settings.grouping, BrinkShowEpisodeGrouping.entries, ::brinkShowGroupingLabel, enabled) { grouping ->
                val settings = current.settings.copy(grouping = grouping)
                draft = BrinkShowDisplayStore.Effective(settings, showId == null)
                model.updateShowDisplayGrouping(showId, grouping, applyToExisting, legacyOrder)
            }
        }
    }
}
