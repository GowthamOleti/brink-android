@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.material3.IconButtonDefaults

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction

/**
 * iPhone "Search this podcast": matches every typed word in an episode's title or notes. The show's catalogue is
 * streamed page by page and only the matches are kept, capped at [LIMIT], so a 2,000-episode show never sits in memory.
 */
internal object BrinkShowSearch {
    const val LIMIT = 100
    const val MIN_QUERY = 2
    private const val NOTES_CHARS = 1_200

    fun words(query: String): List<String> =
        BrinkSettingsSearch.fold(query.trim()).split(' ', '\t', '\n').filter { it.isNotBlank() }

    fun matches(episode: Episode, words: List<String>): Boolean {
        if (words.isEmpty()) return false
        val title = BrinkSettingsSearch.fold(episode.title)
        val pending = words.filterNot { title.contains(it) }
        if (pending.isEmpty()) return true
        val notes = BrinkSettingsSearch.fold(episode.description.take(NOTES_CHARS))
        return pending.all { notes.contains(it) }
    }

    /** Matches in the show's chosen order; an order this file doesn't know falls back to newest first. */
    fun search(episodes: Sequence<Episode>, query: String, sort: BrinkShowEpisodeSort?): List<Episode> {
        val words = words(query)
        if (words.sumOf { it.length } < MIN_QUERY) return emptyList()
        val found = ArrayList<Episode>()
        // Keep the newest LIMIT matches: a show's catalogue is stored newest first, but not strictly.
        for (episode in episodes) {
            if (!matches(episode, words)) continue
            found += episode
            if (found.size > LIMIT * 2) { found.sortByDescending { it.publishedAt }; while (found.size > LIMIT) found.removeAt(found.lastIndex) }
        }
        found.sortByDescending { it.publishedAt }
        val newest = found.distinctBy { it.id }.take(LIMIT)
        return when (sort) {
            BrinkShowEpisodeSort.Oldest -> newest.sortedBy { it.publishedAt }
            BrinkShowEpisodeSort.TitleAscending -> newest.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            BrinkShowEpisodeSort.TitleDescending -> newest.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title })
            BrinkShowEpisodeSort.Shortest -> newest.sortedBy { it.durationSeconds }
            BrinkShowEpisodeSort.Longest -> newest.sortedByDescending { it.durationSeconds }
            else -> newest
        }
    }
}

/** iPhone's "Queue unplayed episodes": the newest [MAX] unplayed, not archived and not already waiting, oldest first. */
internal object BrinkShowQueuePolicy {
    const val MAX = 100
    fun candidates(episodes: Sequence<Episode>, completed: Set<String>, archived: Set<String>, queued: Set<String>,
        currentId: String?): List<String> {
        val newestFirst = compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }
        val best = java.util.PriorityQueue(MAX + 1, newestFirst.reversed())
        val seen = HashSet<String>()
        for (episode in episodes) {
            val id = episode.id
            if (id in completed || id in archived || id in queued || id == currentId || !seen.add(id)) continue
            best.add(episode)
            if (best.size > MAX) best.poll()
        }
        return best.sortedWith(newestFirst.reversed()).map { it.id }
    }
}

/** What the Episodes list leaves out, for iPhone's "N played · M archived" footer. */
internal data class BrinkShowHiddenCounts(val played: Int, val archived: Int) {
    companion object {
        val None = BrinkShowHiddenCounts(0, 0)
        fun of(ids: Sequence<String>, completed: Set<String>, archived: Set<String>): BrinkShowHiddenCounts {
            var played = 0; var stored = 0
            for (id in ids) when {
                id in archived -> stored++
                id in completed -> played++
            }
            return BrinkShowHiddenCounts(played, stored)
        }
    }
}

@Composable
internal fun BrinkShowSearchField(query: String, change: (String) -> Unit, close: () -> Unit, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        OutlinedTextField(query, { change(it.take(120)) }, Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text(stringResource(R.string.brink_p15_search_this_podcast)) }, singleLine = true,
            leadingIcon = { Icon(BrinkSymbols.Search, null) }, shape = CircleShape,
            trailingIcon = if (query.isEmpty()) null else ({
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = { change("") }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_p15_clear_search)) }
            }),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }))
        TextButton(onClick = close, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
    }
}

/** Below the last Episodes row: how many played and archived episodes the list hides, with a way to see them. */
@Composable
internal fun BrinkShowHiddenFooter(counts: BrinkShowHiddenCounts, archivedShown: Boolean, viewCompleted: () -> Unit,
    viewArchived: () -> Unit, modifier: Modifier = Modifier) {
    val archived = if (archivedShown) 0 else counts.archived
    if (counts.played == 0 && archived == 0) return
    val summary = when {
        counts.played > 0 && archived > 0 -> stringResource(R.string.brink_p15_hidden_both,
            pluralStringResource(R.plurals.brink_p15_hidden_played, counts.played, counts.played),
            pluralStringResource(R.plurals.brink_p15_hidden_archived, archived, archived))
        counts.played > 0 -> pluralStringResource(R.plurals.brink_p15_hidden_played_only, counts.played, counts.played)
        else -> pluralStringResource(R.plurals.brink_p15_hidden_archived_only, archived, archived)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space200),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BrinkConnectedRow(if (counts.played > 0 && archived > 0) 2 else 1) { index, segment ->
            val completed = index == 0 && counts.played > 0
            FilledTonalButton(onClick = if (completed) viewCompleted else viewArchived, modifier = segment.modifier,
                interactionSource = segment.source, shapes = segment.buttonShapes) {
                Text(stringResource(if (completed) R.string.brink_p15_view_completed else R.string.brink_p15_view_archived))
            }
        }
    }
}

/** Pull down to refresh just this show (iPhone `.refreshable`), with the indicator below the floating bar. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BrinkShowPullToRefresh(refreshing: Boolean, enabled: Boolean, indicatorTop: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier, refresh: () -> Unit, content: @Composable () -> Unit) {
    val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    val feedback = LocalBrinkFeedback.current
    val expressive = !rememberBrinkDeviceProfile().constrained
    LaunchedEffect(pullState) {
        androidx.compose.runtime.snapshotFlow { pullState.distanceFraction >= 1f && !pullState.isAnimating }
            .collect { armed -> if (armed) feedback(BrinkHaptic.Reorder) }
    }
    if (!enabled) {
        androidx.compose.foundation.layout.Box(modifier) { content() }
        return
    }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = refreshing, onRefresh = refresh, modifier = modifier,
        state = pullState, indicator = {
            androidx.compose.foundation.layout.Box(Modifier.align(Alignment.TopCenter).padding(top = indicatorTop)) {
                if (expressive) androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.LoadingIndicator(
                    state = pullState, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter))
                else androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                    state = pullState, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter))
            }
        }) { content() }
}
