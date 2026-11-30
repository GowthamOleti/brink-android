@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkInboxFilterBar(settings: BrinkInboxSettings, scope: BrinkInboxScope,
    refinement: BrinkInboxRefinement, facet: BrinkInboxFacet?, counts: Map<BrinkInboxScope, Int>,
    facets: Map<BrinkInboxFacet, Int>, selectScope: (BrinkInboxScope) -> Unit,
    refine: (BrinkInboxRefinement) -> Unit, selectFacet: (BrinkInboxFacet) -> Unit,
    sort: (BrinkInboxSort) -> Unit, selectEpisodes: () -> Unit, canSelect: Boolean, customize: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically) {
        var menu by remember { mutableStateOf(false) }
        Box {
            FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Default.FilterList, stringResource(R.string.brink_inbox_sort_refine))
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                Text(stringResource(R.string.brink_label_sort), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                for (option in BrinkInboxSort.entries) {
                    InboxMenuOption(option.label, option == settings.sort) { menu = false; sort(option) }
                }
                HorizontalDivider()
                Text(stringResource(R.string.brink_label_show), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                for (option in BrinkInboxRefinement.entries) {
                    InboxMenuOption(option.label, option == refinement) { menu = false; refine(option) }
                }
                HorizontalDivider()
                DropdownMenuItem({ Text(stringResource(R.string.brink_label_select_episodes)) }, enabled = canSelect, onClick = { menu = false; selectEpisodes() })
                DropdownMenuItem({ Text(stringResource(R.string.brink_label_customize_inbox)) }, onClick = { menu = false; customize() })
            }
        }
        val pills = rememberLazyListState()
        val shadowOpacity = if (LocalBrinkDarkTheme.current) .52f else .27f
        LazyRow(Modifier.weight(1f).drawWithCache {
            val width = minOf(14.dp.toPx(), size.width)
            val leading = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width
            val inner = if (layoutDirection == LayoutDirection.Ltr) width else size.width - width
            val shadow = Brush.horizontalGradient(
                listOf(Color.Black.copy(alpha = shadowOpacity), Color.Transparent), startX = leading, endX = inner,
            )
            val topLeft = Offset(minOf(leading, inner), 0f)
            val shadowSize = Size(width, size.height)
            onDrawWithContent {
                drawContent()
                if (width > 0f && pills.canScrollBackward) {
                    val alpha = if (pills.firstVisibleItemIndex > 0) 1f
                        else (pills.firstVisibleItemScrollOffset / width).coerceIn(0f, 1f)
                    drawRect(shadow, topLeft, shadowSize, alpha)
                }
            }
        }, state = pills, contentPadding = PaddingValues(start = BrinkSpacing.small, end = BrinkSpacing.large),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
            if (refinement != BrinkInboxRefinement.All) item(key = "refinement") {
                BrinkFilterPill(true, onClick = { refine(BrinkInboxRefinement.All) },
                    label = { Text(brinkUiLabel(refinement.label)) })
            }
            items(BrinkInboxScope.entries.filterNot { it in settings.hiddenScopes }, key = { "scope-${it.name}" }) { option ->
                BrinkFilterPill(option == scope, onClick = { selectScope(option) }, label = {
                    val count = counts[option]
                    val label = brinkUiLabel(option.label)
                    Text(if (count == null) label else "$label · $count")
                })
            }
            if (facets.isNotEmpty()) item(key = "divider") { VerticalDivider(Modifier.height(22.dp)) }
            items(facets.entries.toList(), key = { "facet-${it.key.name}" }) { (option, count) ->
                BrinkFilterPill(facet == option, onClick = { selectFacet(option) },
                    label = { Text("${option.label} · $count") })
            }
        }
    }
}

@Composable
internal fun BrinkCustomizeInbox(settings: BrinkInboxSettings, shows: List<Show>,
    counts: Map<BrinkInboxScope, Int>, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit, dismiss: () -> Unit) {
    val hidden = rememberBrinkHiddenInboxShows(shows, settings.hiddenShows)
    BrinkSheet(dismiss, closeOnFold = true) { close ->
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = BrinkSpacing.large, end = BrinkSpacing.large,
            bottom = BrinkSpacing.gutter)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brink_label_customize_inbox), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = close) { Text(stringResource(R.string.brink_onboarding_done)) }
                }
            }
            brinkInboxSettings(settings, hidden, counts, update)
        }
    }
}

@Composable
internal fun rememberBrinkHiddenInboxShows(shows: List<Show>, hidden: Set<String>): List<Pair<String, String>> = remember(shows, hidden) {
    val names = if (hidden.isEmpty()) emptyMap()
        else shows.asSequence().filter { it.id in hidden }.associate { it.id to it.title }
    hidden.map { it to (names[it] ?: it) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
}

internal fun LazyListScope.brinkInboxSettings(settings: BrinkInboxSettings, hidden: List<Pair<String, String>>,
    counts: Map<BrinkInboxScope, Int>, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    item(key = "inbox-layout") {
        BrinkSettingsSection(stringResource(R.string.brink_ui_layout_a51190)) {
            BrinkSettingsChoice(stringResource(R.string.brink_label_group), settings.grouping, BrinkInboxGrouping.entries, { it.label }) {
                group -> update { it.copy(grouping = group) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_label_rows), settings.compact, listOf(false, true), { if (it) "Compact" else "Comfortable" }) {
                compact -> update { it.copy(compact = compact) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_label_releases_from), settings.windowDays, BrinkInboxSettings.windows, { "Last $it days" }) {
                days -> update { it.copy(windowDays = days) }
            }
            BrinkSettingsSwitch(stringResource(R.string.brink_label_hide_played), "", settings.hidePlayed, true) { checked -> update { it.copy(hidePlayed = checked) } }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_continue_listening_7d9d58), "", settings.showContinueListening, true) { checked ->
                update { it.copy(showContinueListening = checked) }
            }
            BrinkSettingsSwitch(stringResource(R.string.brink_label_length_genre_filters), "", settings.contentFilters, true) { checked ->
                update { it.copy(contentFilters = checked) }
            }
        }
    }
    item(key = "inbox-filters") {
        BrinkSettingsSection(stringResource(R.string.brink_label_filters)) {
            for (scope in BrinkInboxScope.entries) {
                val count = counts[scope]
                val label = brinkUiLabel(scope.label)
                BrinkSettingsSwitch(if (count == null) label else "$label · $count", "", scope !in settings.hiddenScopes,
                    scope != BrinkInboxScope.All) { checked ->
                    update { it.copy(hiddenScopes = if (checked) it.hiddenScopes - scope else it.hiddenScopes + scope) }
                }
            }
        }
    }
    if (hidden.isNotEmpty()) item(key = "inbox-hidden-title") {
        SectionHeading("Hidden shows", topSpacing = 16.dp)
    }
    items(hidden, key = { "inbox-hidden:${it.first}" }) { (id, name) ->
        ListItem(content = { Text(name, maxLines = 2) },
            trailingContent = { TextButton(onClick = { update { it.copy(hiddenShows = it.hiddenShows - id) } }) { Text(stringResource(R.string.brink_label_unhide)) } },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
    }
}

@Composable
private fun InboxMenuOption(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(brinkUiLabel(label)) }, onClick = onClick,
        trailingIcon = if (selected) ({ Icon(Icons.Default.Check, null) }) else null)
}

@Composable
internal fun BrinkInboxGroupHeading(label: String, count: Int, olderCount: Int, first: Boolean,
    enabled: Boolean, archiveGroup: () -> Unit, archiveOlder: () -> Unit, archivable: Int = count) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.large, end = BrinkSpacing.large,
        top = if (first) 0.dp else BrinkSpacing.large),
        verticalAlignment = Alignment.CenterVertically) {
        Text("${brinkUiLabel(label)} · $count", Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLargeEmphasized)
        Box {
            ActionIcon(Icons.Default.MoreVert, stringResource(R.string.brink_inbox_actions_for, brinkUiLabel(label)), enabled = enabled) { menu = true }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                // The playing episode stays listed but can't be archived, so it isn't counted here.
                if (archivable > 0) DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_archive_all, archivable)) }, onClick = { menu = false; archiveGroup() })
                if (olderCount > count) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_archive_these_and_older, olderCount)) },
                        onClick = { menu = false; archiveOlder() })
                }
            }
        }
    }
}
