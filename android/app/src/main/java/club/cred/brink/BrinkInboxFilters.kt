@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.delay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkInboxFilterBar(settings: BrinkInboxSettings, scope: BrinkInboxScope,
    refinement: BrinkInboxRefinement, facet: BrinkInboxFacet?, counts: Map<BrinkInboxScope, Int>,
    facets: Map<BrinkInboxFacet, Int>, selectScope: (BrinkInboxScope) -> Unit,
    refine: (BrinkInboxRefinement) -> Unit, selectFacet: (BrinkInboxFacet) -> Unit,
    sort: (BrinkInboxSort) -> Unit, selectEpisodes: () -> Unit, canSelect: Boolean, customize: () -> Unit, openSchedule: () -> Unit,
    searchQuery: String = "", search: (String) -> Unit = {}, showFirst: (BrinkInboxScope) -> Unit = {},
    hideScope: (BrinkInboxScope) -> Unit = {}, openHere: (BrinkInboxScope) -> Unit = {}) {
    val feedback = LocalBrinkFeedback.current
    // Search expands in place of the pills (iPhone 12-13); it filters the pill that is selected.
    var searching by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    if (searching) {
        val focus = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        LaunchedEffect(Unit) { if (searchQuery.isEmpty()) focus.requestFocus() }
        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(searchQuery, search, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                placeholder = { Text(stringResource(R.string.brink_p15_inbox_search)) },
                leadingIcon = { Icon(BrinkSymbols.Search, null) },
                trailingIcon = if (searchQuery.isEmpty()) null else ({
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { search("") }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
                }),
                shape = CircleShape,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }))
            TextButton(onClick = { feedback(BrinkHaptic.Press); search(""); searching = false }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_onboarding_cancel))
            }
        }
        return
    }
    val scopes = BrinkInboxScope.entries.filterNot { it in settings.hiddenScopes }.let { visible ->
        val first = settings.firstScope?.takeIf { it in visible } ?: return@let visible
        listOf(first) + (visible - first)
    }
    LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
        item(key = "search") {
            var menu by remember { mutableStateOf(false) }
            BrinkIconActionGroup(listOf(
                BrinkIconAction(BrinkSymbols.Search, stringResource(R.string.brink_p15_inbox_search)) {
                    feedback(BrinkHaptic.Press); searching = true
                },
                BrinkIconAction(BrinkSymbols.FilterList, stringResource(R.string.brink_ui_sort_and_refine_inbox_8f51f5)) {
                    feedback(BrinkHaptic.Press); menu = true
                },
            )) {
                BrinkMoreMenu(menu, onDismissRequest = { menu = false }) {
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
                    BrinkMoreItem({ Text(stringResource(R.string.brink_label_select_episodes)) }, enabled = canSelect, onClick = { menu = false; selectEpisodes() })
                    BrinkMoreItem({ Text(stringResource(R.string.brink_inbox_expected_releases)) },
                        leadingIcon = { Icon(BrinkSymbols.CalendarToday, null) }, onClick = { menu = false; openSchedule() })
                    BrinkMoreItem({ Text(stringResource(R.string.brink_label_customize_inbox)) }, onClick = { menu = false; customize() })
                }
            }
        }
        if (refinement != BrinkInboxRefinement.All) item(key = "refinement") {
            InboxFilterPill(brinkUiLabel(refinement.label), selected = true) { refine(BrinkInboxRefinement.All) }
        }
        item(key = "scopes") {
            BrinkConnectedRow(scopes.size, Modifier.selectableGroup(), weight = { 0f }) { index, segment ->
                val option = scopes[index]
                val count = counts[option]
                val label = brinkUiLabel(option.label)
                var pillMenu by remember(option) { mutableStateOf(false) }
                Box(segment.modifier, propagateMinConstraints = true) {
                    InboxFilterPill(if (count == null) label else "$label · $count", option == scope, segment = segment,
                        onLongClick = { feedback(BrinkHaptic.Press); pillMenu = true }) { selectScope(option) }
                    // Long-press a pill: move it first, hide it, or open the Inbox on it next time.
                    if (pillMenu) BrinkMoreMenu(true, onDismissRequest = { pillMenu = false }) {
                        if (scopes.firstOrNull() != option) BrinkMoreItem({ Text(stringResource(R.string.brink_p15_pill_show_first)) },
                            leadingIcon = { Icon(androidx.compose.material.icons.Icons.Default.PushPin, null) }, onClick = { pillMenu = false; showFirst(option) })
                        BrinkMoreItem({ Text(stringResource(R.string.brink_p15_pill_open_here)) },
                            leadingIcon = { Icon(BrinkSymbols.Inbox, null) },
                            trailingIcon = if (settings.defaultScope == option) ({ Icon(BrinkSymbols.Check, null) }) else null,
                            onClick = { pillMenu = false; openHere(option) })
                        if (option != BrinkInboxScope.All) BrinkMoreItem({ Text(stringResource(R.string.brink_p15_pill_hide)) },
                            leadingIcon = { Icon(androidx.compose.material.icons.Icons.Default.VisibilityOff, null) }, onClick = { pillMenu = false; hideScope(option) })
                    }
                }
            }
        }
        if (facets.isNotEmpty()) item(key = "divider") { VerticalDivider(Modifier.height(22.dp)) }
        items(facets.entries.toList(), key = { "facet-${it.key.name}" }) { (option, count) ->
            InboxFilterPill("${brinkUiLabel(option.label)} · $count", facet == option) { selectFacet(option) }
        }
    }
}

@Composable
private fun InboxFilterPill(label: String, selected: Boolean, segment: BrinkSegment? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val options = stringResource(R.string.brink_ui_options_for_b3ccb2, label)
    val longPress = if (onLongClick == null) Modifier else Modifier.semantics {
        onLongClick(options) { onLongClick(); true }
    }.brinkMenuKey(onLongClick).pointerInput(onLongClick) {
        // Observe the long press without consuming taps, so the toggle button still handles selection.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // A LazyRow drag cancels the press. Only a completed hold owns the release.
            if (awaitLongPressOrCancellation(down.id) != null) {
                onLongClick()
                // Swallow the release so the pill doesn't also toggle.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
    BrinkSelectionChip(selected, onClick, modifier = longPress, interactionSource = segment?.source,
        label = { Text(label, Modifier.wrapContentWidth(unbounded = true), style = MaterialTheme.typography.labelLargeEmphasized) },
        shapes = segment?.shapes ?: FilledTonalToggleButtonDefaults.shapesFor(40.dp).copy(
            shape = CircleShape, pressedShape = MaterialTheme.shapes.small, checkedShape = MaterialTheme.shapes.medium,
        ))
}

/** The carousel's chosen source is empty: say so, and offer New episodes instead of switching silently. */
@Composable
internal fun BrinkCarouselSourceEmpty(source: BrinkCarouselSource, modifier: Modifier = Modifier, showNewEpisodes: () -> Unit) {
    val (title, body) = when (source) {
        BrinkCarouselSource.UpNext -> R.string.brink_p15_carousel_empty_up_next to R.string.brink_p15_carousel_empty_up_next_body
        BrinkCarouselSource.Starred -> R.string.brink_p15_carousel_empty_starred to R.string.brink_p15_carousel_empty_starred_body
        BrinkCarouselSource.NewEpisodes -> R.string.brink_p15_carousel_empty_new to R.string.brink_p15_carousel_empty_new_body
    }
    Surface(modifier.fillMaxWidth().padding(top = LocalBrinkPageTopInset.current + BrinkSpacing.space600),
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMediumEmphasized)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (source != BrinkCarouselSource.NewEpisodes) FilledTonalButton(onClick = showNewEpisodes,
                modifier = Modifier.padding(top = BrinkSpacing.space100), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_p15_carousel_show_new))
            }
        }
    }
}

@Composable
internal fun brinkCarouselSourceLabel(source: BrinkCarouselSource): String = stringResource(when (source) {
    BrinkCarouselSource.NewEpisodes -> R.string.brink_p15_carousel_new
    BrinkCarouselSource.UpNext -> R.string.brink_ui_up_next_f9730e
    BrinkCarouselSource.Starred -> R.string.brink_p15_carousel_starred
})

private enum class InboxPage(val title: Int, val icon: ImageVector) {
    Home(R.string.brink_p15_home_layout, BrinkSymbols.Dashboard),
    Cards(R.string.brink_settings_episode_cards, BrinkSymbols.ViewAgenda),
    Order(R.string.brink_podcast_settings_sort_group, BrinkSymbols.Sort),
    Releases(R.string.brink_settings_release_window, BrinkSymbols.CalendarToday),
    Filters(R.string.brink_label_filters, BrinkSymbols.FilterList),
    Hidden(R.string.brink_ui_hidden_shows_5710d5, BrinkSymbols.Podcasts),
}

@Composable
private fun InboxPage.summary(settings: BrinkInboxSettings): String {
    val resources = androidx.compose.ui.platform.LocalResources.current
    return when (this) {
        InboxPage.Home -> listOfNotNull(
            stringResource(if (settings.simpleMode) R.string.brink_p15_home_simple else R.string.brink_p15_home_standard),
            if (settings.carouselVisible) stringResource(R.string.brink_settings_carousel) else null,
            if (settings.showContinueListening) stringResource(R.string.brink_ui_continue_listening_7d9d58) else null,
            if (settings.nextReleaseVisible) stringResource(R.string.brink_p15_expected_card) else null,
        ).joinToString(" · ")
        InboxPage.Cards -> stringResource(if (settings.compact) R.string.brink_ui_compact_1df39a else R.string.brink_p15_home_standard)
        InboxPage.Order -> brinkUiLabel(settings.grouping.label) + " · " + brinkUiLabel(settings.sort.label)
        InboxPage.Releases -> resources.getQuantityString(R.plurals.brink_ui_last_days_ecb83f, settings.windowDays, settings.windowDays) +
            " · " + if (settings.dailyReleaseLimit == BrinkInboxDailyLimit.Unlimited) stringResource(R.string.brink_ui_no_limit_10850b)
            else stringResource(R.string.brink_inbox_releases_per_day, settings.dailyReleaseLimit.count)
        InboxPage.Filters -> stringResource(R.string.brink_settings_filter_start) + " · " + brinkUiLabel(settings.defaultScope.label)
        InboxPage.Hidden -> stringResource(R.string.brink_settings_hidden_help)
    }
}

@Composable
internal fun BrinkCustomizeInbox(settings: BrinkInboxSettings, shows: List<Show>,
    counts: Map<BrinkInboxScope, Int>, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit,
    showLimits: (() -> Unit)? = null, limitedShows: Int = 0, dismiss: () -> Unit) {
    val hidden = rememberBrinkHiddenInboxShows(shows, settings.hiddenShows)
    var page by rememberSaveable { mutableStateOf<InboxPage?>(null) }
    val back = { page = null }
    BrinkSheet(dismiss) { close ->
        BackHandler(page != null, onBack = back)
        if (page == InboxPage.Hidden && hidden.isEmpty()) LaunchedEffect(Unit) { back() }
        BrinkSubpageTransition(page, depth = { if (it == null) 0 else 1 },
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false), label = "Customize Inbox", resize = true) { current ->
            Column(Modifier.fillMaxWidth().brinkSheetResize()) {
                BrinkSheetHeader(stringResource(R.string.brink_label_customize_inbox), close,
                    headerIcon = BrinkSymbols.Tune, onBack = if (current == null) null else back)
                CompositionLocalProvider(LocalBrinkSettingsAccents provides true) {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                        contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                            top = BrinkSpacing.space100, bottom = BrinkSpacing.space300)) {
                        when (current) {
                            null -> {
                                val pages = InboxPage.entries.filter { it != InboxPage.Hidden || hidden.isNotEmpty() }
                                itemsIndexed(pages, key = { _, entry -> entry.name }) { index, entry ->
                                    BrinkSettingsDestination(stringResource(entry.title), entry.summary(settings), entry.icon,
                                        index % 5, ListItemDefaults.segmentedShapes(index, pages.size)) { page = entry }
                                    if (index < pages.lastIndex) Spacer(Modifier.height(ListItemDefaults.SegmentedGap))
                                }
                            }
                            InboxPage.Home -> item { BrinkHomeSectionsSettings(settings, update) }
                            InboxPage.Cards -> inboxCards(settings, update)
                            InboxPage.Order -> inboxOrder(settings, update)
                            InboxPage.Releases -> inboxReleases(settings, update, showLimits, limitedShows)
                            InboxPage.Filters -> inboxFilterControls(settings, counts, update)
                            InboxPage.Hidden -> inboxHiddenShows(hidden, update)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberBrinkHiddenInboxShows(shows: List<Show>, hidden: Set<String>): List<Pair<String, String>> = remember(shows, hidden) {
    val names = if (hidden.isEmpty()) emptyMap()
        else shows.asSequence().filter { it.id in hidden }.associate { it.id to it.title }
    hidden.map { it to (names[it] ?: it) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
}

internal fun LazyListScope.brinkInboxEpisodes(settings: BrinkInboxSettings,
    update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit, showLimits: (() -> Unit)?, limitedShows: Int) {
    inboxOrder(settings, update)
    inboxCards(settings, update)
    inboxReleases(settings, update, showLimits, limitedShows)
}

private fun LazyListScope.inboxOrder(settings: BrinkInboxSettings, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    item(key = "inbox-layout") {
        BrinkSettingsSection(stringResource(R.string.brink_settings_episode_order),
            stringResource(R.string.brink_settings_episode_order_help), icon = BrinkSymbols.Sort) {
            BrinkSettingsChoice(stringResource(R.string.brink_label_group), settings.grouping, BrinkInboxGrouping.entries, { it.label },
                description = if (settings.grouping == BrinkInboxGrouping.Flat) null else stringResource(R.string.brink_p15_inbox_heading_tip)) {
                group -> update { it.copy(grouping = group) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_label_sort), settings.sort, BrinkInboxSort.entries, { it.label }) {
                sort -> update { it.copy(sort = sort) }
            }
        }
    }
}

private fun LazyListScope.inboxCards(settings: BrinkInboxSettings, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    item(key = "inbox-cards") {
        BrinkCompactCardsSetting(settings.compact, enabled = true) { compact -> update { it.copy(compact = compact) } }
    }
}

private fun LazyListScope.inboxReleases(settings: BrinkInboxSettings,
    update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit, showLimits: (() -> Unit)?, limitedShows: Int) {
    item(key = "inbox-releases") {
        val resources = androidx.compose.ui.platform.LocalResources.current
        BrinkSettingsSection(stringResource(R.string.brink_settings_release_window),
            stringResource(R.string.brink_settings_release_help), icon = BrinkSymbols.CalendarToday) {
            BrinkSettingsChoice(stringResource(R.string.brink_label_releases_from), settings.windowDays, BrinkInboxSettings.windows, { resources.getQuantityString(R.plurals.brink_ui_last_days_ecb83f, it, it) }) {
                days -> update { it.copy(windowDays = days) }
            }
            BrinkInboxDailyLimitChoice(settings.dailyReleaseLimit) { limit ->
                update { it.copy(dailyReleaseLimit = checkNotNull(limit)) }
            }
            if (showLimits != null) BrinkSettingsAction(stringResource(R.string.brink_p15_show_limits),
                if (limitedShows == 0) stringResource(R.string.brink_p15_show_limits_help)
                else resources.getQuantityString(R.plurals.brink_p15_show_limits_count, limitedShows, limitedShows),
                BrinkSymbols.Tune, literal = true, onClick = showLimits)
        }
    }
}

internal fun LazyListScope.brinkInboxFilters(settings: BrinkInboxSettings, hidden: List<Pair<String, String>>,
    counts: Map<BrinkInboxScope, Int>, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    inboxFilterControls(settings, counts, update)
    inboxHiddenShows(hidden, update)
}

private fun LazyListScope.inboxFilterControls(settings: BrinkInboxSettings, counts: Map<BrinkInboxScope, Int>,
    update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    item(key = "inbox-filters") {
        BrinkSettingsSection(stringResource(R.string.brink_settings_inbox_filters),
            stringResource(R.string.brink_settings_filters_help), icon = BrinkSymbols.FilterList) {
            for (scope in BrinkInboxScope.entries) {
                val count = counts[scope]
                val label = brinkUiLabel(scope.label)
                val title = if (count == null) label else stringResource(R.string.brink_collection_count_and_detail, label, count.toString())
                if (scope == BrinkInboxScope.All) {
                    ListItem(content = { Text(title, style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { BrinkSettingsTag(stringResource(R.string.brink_settings_always_visible)) },
                        modifier = Modifier.heightIn(min = 76.dp),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                } else BrinkSettingsSwitch(title, "", scope !in settings.hiddenScopes, true) { checked ->
                    update { it.withScopeVisible(scope, checked) }
                }
            }
            BrinkSettingsSwitch(stringResource(R.string.brink_label_length_genre_filters), "", settings.contentFilters, true) { checked ->
                update { it.copy(contentFilters = checked) }
            }
        }
    }
    item(key = "inbox-filter-order") {
        val visible = BrinkInboxScope.entries.filterNot { it in settings.hiddenScopes }
        BrinkSettingsSection(stringResource(R.string.brink_settings_filter_order), icon = BrinkSymbols.Inbox) {
            BrinkSettingsChoice(stringResource(R.string.brink_settings_filter_start),
                settings.defaultScope.takeIf { it in visible } ?: BrinkInboxScope.All, visible, { it.label },
                description = stringResource(R.string.brink_settings_filter_start_help)) { scope ->
                update { it.copy(defaultScope = scope) }
            }
            BrinkSettingsChoice(stringResource(R.string.brink_settings_filter_first),
                settings.firstScope?.takeIf { it in visible } ?: BrinkInboxScope.All, visible, { it.label }) { scope ->
                update { it.copy(firstScope = scope.takeUnless { it == BrinkInboxScope.All }) }
            }
        }
    }
}

private fun LazyListScope.inboxHiddenShows(hidden: List<Pair<String, String>>,
    update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    if (hidden.isNotEmpty()) item(key = "inbox-hidden-title") {
        Box(Modifier.padding(bottom = BrinkSpacing.space150)) {
            BrinkSettingsHeading(stringResource(R.string.brink_ui_hidden_shows_5710d5),
                stringResource(R.string.brink_settings_hidden_help), BrinkSymbols.Podcasts)
        }
    }
    itemsIndexed(hidden, key = { _, show -> "inbox-hidden:${show.first}" }) { index, (id, name) ->
        SegmentedListItem(onClick = { update { it.copy(hiddenShows = it.hiddenShows - id) } },
            shapes = ListItemDefaults.segmentedShapes(index, hidden.size),
            modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap).heightIn(min = 72.dp),
            content = { Text(name, style = MaterialTheme.typography.titleMedium) },
            trailingContent = { Text(stringResource(R.string.brink_label_unhide), style = MaterialTheme.typography.labelLarge) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
    }
}

@Composable
internal fun BrinkInboxDailyLimitChoice(
    selected: BrinkInboxDailyLimit?, inherited: BrinkInboxDailyLimit? = null, enabled: Boolean = true,
    change: (BrinkInboxDailyLimit?) -> Unit,
) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    fun limitLabel(value: BrinkInboxDailyLimit): String = if (value == BrinkInboxDailyLimit.Unlimited)
        resources.getString(R.string.brink_ui_no_limit_10850b)
    else resources.getString(R.string.brink_inbox_releases_per_day, value.count)

    val title = if (inherited == null) R.string.brink_p15_episodes_per_show else R.string.brink_inbox_limit_per_day
    val options = if (inherited == null) BrinkInboxDailyLimit.entries else listOf(null) + BrinkInboxDailyLimit.entries
    BrinkSettingsChoice(stringResource(title), selected, options, { limit ->
        if (limit != null) limitLabel(limit) else resources.getString(R.string.brink_collection_count_and_detail,
            resources.getString(R.string.brink_ui_use_app_default_b42026), limitLabel(checkNotNull(inherited)))
    }, enabled, change = change)
}

@Composable
internal fun BrinkInboxDailyOverflowRow(
    overflow: BrinkInboxDailyOverflow, date: String?, enabled: Boolean, modifier: Modifier = Modifier,
    showArtworkUrl: String = "", toggle: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val showTitle = overflow.showTitle.ifBlank { stringResource(R.string.brink_ui_this_show_f6a43d) }
    val label = if (overflow.expanded) stringResource(R.string.brink_youtube_show_less)
        else stringResource(R.string.brink_inbox_more_daily_releases, overflow.extraCount, showTitle)
    val action = if (overflow.expanded) stringResource(R.string.brink_inbox_fewer_daily_releases, showTitle) else label
    val description = if (date == null) action else stringResource(R.string.brink_collection_count_and_detail, action, date)
    val chevronRotation by animateFloatAsState(
        targetValue = if (overflow.expanded) 180f else 0f,
        animationSpec = if (decorative) MaterialTheme.motionScheme.fastSpatialSpec() else snap(),
        label = "overflowChevron",
    )
    val stackUrls = remember(overflow.previewArtworkUrls, showArtworkUrl) {
        overflow.previewArtworkUrls.take(3).map { it.ifBlank { showArtworkUrl } }
    }
    TextButton(
        onClick = { feedback(BrinkHaptic.Selection); toggle() }, enabled = enabled,
        modifier = modifier.fillMaxWidth().padding(start = BrinkSpacing.space300, end = BrinkSpacing.space200,
            bottom = BrinkSpacing.space100),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space100), shapes = ButtonDefaults.shapes(),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(BrinkSymbols.ExpandMore, contentDescription = null,
                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevronRotation })
            AnimatedVisibility(
                visible = !overflow.expanded && stackUrls.isNotEmpty(),
                enter = if (decorative) {
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        expandHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec(), expandFrom = Alignment.Start) +
                        scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec(), initialScale = 0.72f)
                } else EnterTransition.None,
                exit = if (decorative) {
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec(), shrinkTowards = Alignment.Start) +
                        scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.72f)
                } else ExitTransition.None,
            ) {
                OverflowArtworkStack(stackUrls, decorative)
            }
            Text(label, Modifier.clearAndSetSemantics { contentDescription = description },
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLargeEmphasized)
        }
    }
}

@Composable
private fun OverflowArtworkStack(urls: List<String>, decorative: Boolean) {
    val context = LocalContext.current
    val bg = MaterialTheme.colorScheme.background
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHigh
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant
    val polygons = remember {
        listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Cookie4Sided)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy((-7).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        urls.forEachIndexed { index, url ->
            var settled by remember(urls, index, decorative) { mutableStateOf(!decorative) }
            LaunchedEffect(urls, index, decorative) {
                if (decorative) {
                    delay(index * 35L)
                    settled = true
                }
            }
            val scale by animateFloatAsState(
                targetValue = if (settled) 1f else 0.75f,
                animationSpec = if (decorative) MaterialTheme.motionScheme.defaultSpatialSpec() else snap(),
                label = "overflowSlotScale",
            )
            val offsetX by animateDpAsState(
                targetValue = if (settled) 0.dp else (-6).dp,
                animationSpec = if (decorative) MaterialTheme.motionScheme.defaultSpatialSpec() else snap(),
                label = "overflowSlotOffset",
            )
            val shape = polygons[index % polygons.size].toShape()
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .zIndex((urls.size - index).toFloat())
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX.toPx()
                    }
                    .clip(shape)
                    .background(placeholder)
                    .border(width = 1.5.dp, color = bg, shape = shape),
                contentAlignment = Alignment.Center,
            ) {
                if (url.isNotBlank()) {
                    val request = remember(context, url) {
                        ImageRequest.Builder(context)
                            .data(url)
                            .size(96)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        BrinkSymbols.Podcasts,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InboxMenuOption(label: String, selected: Boolean, onClick: () -> Unit) {
    BrinkMoreItem(text = { Text(brinkUiLabel(label)) }, onClick = onClick,
        trailingIcon = if (selected) ({ Icon(BrinkSymbols.Check, null) }) else null)
}

@Composable
internal fun BrinkInboxGroupHeading(groupId: String, label: String, count: Int, olderCount: Int, first: Boolean,
    enabled: Boolean, archiveGroup: () -> Unit, archiveOlder: () -> Unit, archivable: Int, literal: Boolean = false,
    collapsed: Boolean = false, toggle: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    // Grouped by show, the heading is the show's title: a show called "News" stayed "News", not the translated word.
    val heading = if (literal) label else brinkUiLabel(label)
    val stateLabel = stringResource(if (collapsed) R.string.brink_p15_group_collapsed else R.string.brink_p15_group_expanded)
    val chevronRotation by animateFloatAsState(
        targetValue = if (collapsed) -90f else 0f,
        animationSpec = if (rememberBrinkDeviceProfile().decorativeEffects) MaterialTheme.motionScheme.fastSpatialSpec() else snap(),
        label = "Inbox group chevron",
    )
    Row(modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
        top = if (first) 0.dp else BrinkSpacing.space300, bottom = BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically) {
        // Tap a heading to fold or unfold its episodes (per visit, as on iPhone).
        Row(Modifier.weight(1f).clip(MaterialTheme.shapes.small)
            .then(if (toggle == null) Modifier else Modifier.clickable(enabled = enabled) { feedback(BrinkHaptic.Selection); toggle() })
            .semantics { heading(); if (toggle != null) stateDescription = stateLabel },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(heading, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.brinkEditorialChapter)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                Text(count.toString(),
                    Modifier.padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space25),
                    style = MaterialTheme.typography.labelMediumEmphasized.brinkTabular())
            }
            if (toggle != null) Icon(BrinkSymbols.ExpandMore, null,
                Modifier.graphicsLayer { rotationZ = chevronRotation },
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (archivable > 0) Box {
            BrinkInboxSectionMoreButton(groupId, stringResource(R.string.brink_ui_actions_for_cf6f1b, heading), enabled) { menu = true }
            BrinkMoreMenu(menu, onDismissRequest = { menu = false }) {
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_label_archive_all, archivable)) }, onClick = { menu = false; archiveGroup() })
                if (olderCount > archivable) {
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_label_archive_these_and_older, olderCount)) },
                        onClick = { menu = false; archiveOlder() })
                }
            }
        }
    }
}

/** Standard or Simple Home (iPhone "Home Layout"), as a connected button pair with the matching caption. */
@Composable
internal fun BrinkHomeLayoutChoice(simple: Boolean, continueListening: Boolean, change: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val title = stringResource(R.string.brink_p15_home_layout)
    Column(Modifier.fillMaxWidth().brinkSettingsTarget(title).padding(bottom = BrinkSpacing.space300),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        BrinkSettingsHeading(title, icon = BrinkSymbols.Dashboard)
        BrinkConnectedRow(2, Modifier.selectableGroup()) { index, segment ->
            val value = index == 1
            val checked = simple == value
            ToggleButton(checked = checked, onCheckedChange = {
                if (!checked) { feedback(BrinkHaptic.Selection); change(value) }
            }, modifier = segment.modifier.heightIn(min = 56.dp).semantics {
                role = androidx.compose.ui.semantics.Role.RadioButton
                selected = checked
            }, interactionSource = segment.source, shapes = segment.shapes) {
                Text(stringResource(if (value) R.string.brink_p15_home_simple else R.string.brink_p15_home_standard))
            }
        }
        Text(stringResource(when {
            !simple -> R.string.brink_p15_home_standard_help
            continueListening -> R.string.brink_p15_home_simple_help
            else -> R.string.brink_p15_home_simple_inbox_help
        }), Modifier.padding(horizontal = BrinkSpacing.space100), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Layout and sections are shared with Home & startup. Simple mode preserves hidden choices. */
@Composable
internal fun BrinkHomeSectionsSettings(settings: BrinkInboxSettings, update: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit) {
    BrinkHomeLayoutChoice(settings.simpleMode, settings.showContinueListening) { simple -> update { it.copy(simpleMode = simple) } }
    if (!settings.simpleMode) {
        BrinkSettingsSection(stringResource(R.string.brink_settings_carousel), icon = BrinkSymbols.ViewAgenda) {
            BrinkSettingsSwitch(stringResource(R.string.brink_inbox_featured_episodes),
                stringResource(R.string.brink_inbox_featured_episodes_summary), settings.showFeaturedEpisodes, true) { checked ->
                update { it.copy(showFeaturedEpisodes = checked) }
            }
            if (settings.showFeaturedEpisodes) {
                val sourceSubtitles = mapOf(
                    BrinkCarouselSource.NewEpisodes to stringResource(R.string.brink_p15_carousel_new_help),
                    BrinkCarouselSource.UpNext to stringResource(R.string.brink_p15_carousel_up_next_help),
                    BrinkCarouselSource.Starred to stringResource(R.string.brink_p15_carousel_starred_help))
                val sourceLabels = BrinkCarouselSource.entries.associateWith { brinkCarouselSourceLabel(it) }
                BrinkSettingsChoice(stringResource(R.string.brink_p15_carousel_source), settings.carouselSource,
                    BrinkCarouselSource.entries, sourceLabels::getValue, description = sourceSubtitles.getValue(settings.carouselSource)) { source ->
                    update { it.copy(carouselSource = source) }
                }
                val resources = androidx.compose.ui.platform.LocalResources.current
                BrinkSettingsChoice(stringResource(R.string.brink_p15_carousel_cards), settings.carouselLimit,
                    BrinkInboxSettings.carouselLimits, { resources.getQuantityString(R.plurals.brink_p15_carousel_cards_count, it, it) }) { limit ->
                    update { it.copy(carouselLimit = limit) }
                }
            }
        }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_home_sections), icon = BrinkSymbols.ViewList) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_continue_listening_7d9d58),
            stringResource(R.string.brink_settings_continue_help), settings.showContinueListening, true) { checked ->
            update { it.copy(showContinueListening = checked) }
        }
        if (!settings.simpleMode) BrinkSettingsSwitch(stringResource(R.string.brink_p15_expected_card),
            stringResource(R.string.brink_p15_expected_card_help), settings.showExpectedReleases, true) { checked ->
            update { it.copy(showExpectedReleases = checked) }
        }
    }
}

/** Shown above the Inbox once no refresh has reached a publisher for 6 hours. Without it a stale window
 * and a genuinely quiet one look the same, and an un-refreshed Inbox reads as "nothing came out today". */
@Composable
internal fun BrinkInboxStaleNotice(refreshedAt: Long, refreshing: Boolean, refresh: () -> Unit, modifier: Modifier = Modifier) {
    val ago = remember(refreshedAt) {
        android.text.format.DateUtils.getRelativeTimeSpanString(refreshedAt, System.currentTimeMillis(),
            android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
    }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100,
            top = BrinkSpacing.space150, bottom = BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Icon(Icons.Default.Sync, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(stringResource(R.string.brink_p15_releases_stale), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.brink_p15_releases_stale_body, ago), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (refreshing) LoadingIndicator(Modifier.size(36.dp))
            else FilledTonalButton(onClick = refresh, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_refresh_0e9161))
            }
        }
    }
}

/** iPhone "Show Limits": every followed show's own episodes-per-show cap in one searchable list. The same
 * override lives in each show's settings; this page is for tuning many shows at once. */
@Composable
internal fun BrinkInboxShowLimitsSheet(shows: List<Show>, overrides: Map<String, BrinkInboxDailyLimit>,
    defaultLimit: BrinkInboxDailyLimit, enabled: Boolean, setLimit: (String, BrinkInboxDailyLimit?) -> Unit, dismiss: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val feedback = LocalBrinkFeedback.current
    fun limitLabel(value: BrinkInboxDailyLimit): String = if (value == BrinkInboxDailyLimit.Unlimited)
        resources.getString(R.string.brink_ui_no_limit_10850b) else resources.getString(R.string.brink_inbox_releases_per_day, value.count)
    var query by rememberSaveable { mutableStateOf("") }
    val sorted = remember(shows) { shows.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }) }
    val matching = remember(sorted, query) {
        val folded = BrinkSettingsSearch.fold(query.trim())
        if (folded.isEmpty()) sorted else sorted.filter {
            BrinkSettingsSearch.fold(it.title).contains(folded) || BrinkSettingsSearch.fold(it.publisher).contains(folded)
        }
    }
    BrinkSheet(dismiss) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_p15_show_limits), close, headerIcon = BrinkSymbols.Podcasts)
        BrinkPageSearchField(query, stringResource(R.string.brink_p15_search_followed_shows),
            Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) { query = it }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
            bottom = BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            item(key = "limits-help") {
                Text(stringResource(R.string.brink_p15_show_limits_help), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = BrinkSpacing.space100).padding(bottom = BrinkSpacing.space150),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (matching.isEmpty()) item(key = "none") {
                Text(stringResource(R.string.brink_p15_inbox_no_matches), Modifier.fillMaxWidth().padding(BrinkSpacing.space300),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(matching, key = { _, show -> show.id }) { index, show ->
                val override = overrides[show.id]
                var open by remember { mutableStateOf(false) }
                Box {
                    SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, matching.size),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.heightIn(min = 84.dp),
                        content = { Text(show.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { BrinkSettingsTag(if (override == null) resources.getString(R.string.brink_collection_count_and_detail,
                            resources.getString(R.string.brink_p15_show_default), limitLabel(defaultLimit)) else limitLabel(override),
                            highlighted = override != null) },
                        leadingContent = { Cover(show.artwork, size = 40.dp, artworkUrl = show.artworkUrl) },
                        trailingContent = { Icon(BrinkSymbols.ExpandMore, null) }, enabled = enabled,
                        onClick = { feedback(BrinkHaptic.Press); open = true },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                    BrinkMoreMenu(open, { open = false }) {
                        (listOf<BrinkInboxDailyLimit?>(null) + BrinkInboxDailyLimit.entries).forEach { option ->
                            BrinkMoreItem(text = { Text(if (option == null) resources.getString(R.string.brink_collection_count_and_detail,
                                resources.getString(R.string.brink_ui_use_app_default_b42026), limitLabel(defaultLimit)) else limitLabel(option)) },
                                trailingIcon = if (option == override) ({ Icon(BrinkSymbols.Check, null) }) else null,
                                onClick = { open = false; if (option != override) { feedback(BrinkHaptic.Selection); setLimit(show.id, option) } })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkInboxShowLimitsHost(state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit) {
    val followed = remember(state.shows, state.followed) { state.shows.filter { it.id in state.followed } }
    val overrides = rememberBrinkInboxShowLimits(state)
    BrinkInboxShowLimitsSheet(followed, overrides, state.librarySettings.inbox.dailyReleaseLimit,
        enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed,
        setLimit = { id, limit -> model.updateShowPreferences(id) { it.copy(inboxDailyReleaseLimit = limit) } }, dismiss = dismiss)
}

@Composable
internal fun rememberBrinkInboxShowLimits(state: BrinkState): Map<String, BrinkInboxDailyLimit> = remember(state.showPreferences, state.followed) {
    buildMap { state.showPreferences.forEach { (id, preferences) ->
        if (id in state.followed) preferences.inboxDailyReleaseLimit?.let { put(id, it) }
    } }
}
