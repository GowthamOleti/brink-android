@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkInboxFilterBar(settings: BrinkInboxSettings, scope: BrinkInboxScope,
    refinement: BrinkInboxRefinement, facet: BrinkInboxFacet?, counts: Map<BrinkInboxScope, Int>,
    facets: Map<BrinkInboxFacet, Int>, selectScope: (BrinkInboxScope) -> Unit,
    refine: (BrinkInboxRefinement) -> Unit, selectFacet: (BrinkInboxFacet) -> Unit,
    sort: (BrinkInboxSort) -> Unit, selectEpisodes: () -> Unit, canSelect: Boolean, customize: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
        item(key = "filter-menu") {
            var menu by remember { mutableStateOf(false) }
            Box {
                FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true }, shapes = IconButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.FilterList, stringResource(R.string.brink_ui_sort_and_refine_inbox_8f51f5))
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    Text(stringResource(R.string.brink_label_sort), Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50), style = MaterialTheme.typography.labelLarge)
                    for (option in BrinkInboxSort.entries) {
                        InboxMenuOption(option.label, option == settings.sort) { menu = false; sort(option) }
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.brink_label_show), Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50), style = MaterialTheme.typography.labelLarge)
                    for (option in BrinkInboxRefinement.entries) {
                        InboxMenuOption(option.label, option == refinement) { menu = false; refine(option) }
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text(stringResource(R.string.brink_label_select_episodes)) }, enabled = canSelect, onClick = { menu = false; selectEpisodes() })
                    DropdownMenuItem({ Text(stringResource(R.string.brink_label_customize_inbox)) }, onClick = { menu = false; customize() })
                }
            }
        }
        if (refinement != BrinkInboxRefinement.All) item(key = "refinement") {
            InboxFilterPill(brinkUiLabel(refinement.label), selected = true) { refine(BrinkInboxRefinement.All) }
        }
        items(BrinkInboxScope.entries.filterNot { it in settings.hiddenScopes }, key = { "scope-${it.name}" }) { option ->
            val count = counts[option]
            val label = brinkUiLabel(option.label)
            InboxFilterPill(if (count == null) label else "$label · $count", option == scope) { selectScope(option) }
        }
        if (facets.isNotEmpty()) item(key = "divider") { VerticalDivider(Modifier.height(22.dp)) }
        items(facets.entries.toList(), key = { "facet-${it.key.name}" }) { (option, count) ->
            InboxFilterPill("${brinkUiLabel(option.label)} · $count", facet == option) { selectFacet(option) }
        }
    }
}

@Composable
private fun InboxFilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    BrinkSelectionChip(selected, onClick, label = { Text(label, style = MaterialTheme.typography.labelLargeEmphasized) },
        shapes = FilledTonalToggleButtonDefaults.shapesFor(40.dp).copy(
            shape = CircleShape, pressedShape = MaterialTheme.shapes.small, checkedShape = MaterialTheme.shapes.medium,
        ))
}

@Composable
internal fun BrinkCustomizeInbox(settings: BrinkInboxSettings, shows: List<Show>,
    counts: Map<BrinkInboxScope, Int>, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit, dismiss: () -> Unit) {
    val hidden = rememberBrinkHiddenInboxShows(shows, settings.hiddenShows)
    BrinkSheet(dismiss) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_label_customize_inbox), close)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
            top = BrinkSpacing.space100, bottom = BrinkSpacing.space300)) {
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
        val resources = androidx.compose.ui.platform.LocalResources.current
        BrinkSettingsSection(stringResource(R.string.brink_ui_layout_a51190)) {
            BrinkSettingsChoice(stringResource(R.string.brink_label_group), settings.grouping, BrinkInboxGrouping.entries, { it.label }) {
                group -> update { it.copy(grouping = group) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_label_rows), settings.compact, listOf(false, true), { if (it) "Compact" else "Comfortable" }) {
                compact -> update { it.copy(compact = compact) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_label_releases_from), settings.windowDays, BrinkInboxSettings.windows, { resources.getQuantityString(R.plurals.brink_ui_last_days_ecb83f, it, it) }) {
                days -> update { it.copy(windowDays = days) }
            }
            BrinkSettingsSwitch(stringResource(R.string.brink_label_hide_played), "", settings.hidePlayed, true) { checked -> update { it.copy(hidePlayed = checked) } }
            BrinkSettingsSwitch(stringResource(R.string.brink_inbox_featured_episodes),
                stringResource(R.string.brink_inbox_featured_episodes_summary), settings.showFeaturedEpisodes, true) { checked ->
                update { it.copy(showFeaturedEpisodes = checked) }
            }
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
        SectionHeading(stringResource(R.string.brink_ui_hidden_shows_5710d5), topSpacing = 16.dp)
    }
    items(hidden, key = { "inbox-hidden:${it.first}" }) { (id, name) ->
        ListItem(content = { Text(name, maxLines = 2) },
            trailingContent = { TextButton(onClick = { update { it.copy(hiddenShows = it.hiddenShows - id) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_label_unhide)) } },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
    }
}

@Composable
private fun InboxMenuOption(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(brinkUiLabel(label)) }, onClick = onClick,
        trailingIcon = if (selected) ({ Icon(BrinkSymbols.Check, null) }) else null)
}

@Composable
internal fun BrinkInboxGroupHeading(label: String, count: Int, olderCount: Int, first: Boolean,
    enabled: Boolean, archiveGroup: () -> Unit, archiveOlder: () -> Unit, archivable: Int = count, literal: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    // Grouped by show, the heading is the show's title: a show called "News" stayed "News", not the translated word.
    val heading = if (literal) label else brinkUiLabel(label)
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
        top = if (first) 0.dp else BrinkSpacing.space200),
        verticalAlignment = Alignment.CenterVertically) {
        Text("$heading · $count", Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLargeEmphasized)
        Box {
            ActionIcon(BrinkSymbols.MoreVert, stringResource(R.string.brink_ui_actions_for_cf6f1b, heading), enabled = enabled) { menu = true }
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
