@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** One shape per pick slot, in order; Setup reuses them for the covers it gathers in. */
internal fun onboardingPickShape(index: Int): RoundedPolygon = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf,
    MaterialShapes.Sunny, MaterialShapes.Puffy, MaterialShapes.Gem, MaterialShapes.Flower).let { it[Math.floorMod(index, it.size)] }

/** Search results take the butter pastel; topic shelves keep the pastel their tile had on Topics. */
private const val ResultsPastel = 4

/**
 * "Pick podcasts to follow": an edge-to-edge page of topic shelves whose rows run to both screen edges, under the
 * status bar and the floating back button. "See all" opens a topic's full chart as its own page. A floating dock fills
 * one shaped slot per pick and holds Continue; it steps aside while the search keyboard is open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnboardingSuggestions(
    language: BrinkOnboardingLanguage,
    choices: List<BrinkOnboardingTopic>,
    model: BrinkViewModel,
    topics: List<String>,
    replay: Boolean,
    followed: Set<String>,
    picks: List<String>,
    enabled: Boolean,
    seeAll: String?,
    onSeeAll: (String?) -> Unit,
    onToggle: (String) -> Unit,
    onImport: () -> Unit,
    onSave: () -> Unit,
    onLeave: (() -> Unit)?,
    onSkipFollows: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    val selectedTopics = remember(topics, choices) { BrinkOnboardingPolicy.suggestionTopics(topics, choices) }
    val shelves = remember { mutableStateMapOf<String, List<Show>>() }
    var loading by remember { mutableStateOf(true) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<Show>()) }
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    LaunchedEffect(model, selectedTopics, reload, offline) {
        loading = true
        if (offline) {
            loading = false
            return@LaunchedEffect
        }
        coroutineScope {
            // A fixed two-request window keeps network and decode work bounded across 19 topics.
            selectedTopics.chunked(2).forEach { window ->
                window.map { topic ->
                    async { shelves[topic.name] = model.onboardingTopicShows(topic, language) }
                }.forEach { it.await() }
            }
        }
        loading = false
    }
    LaunchedEffect(query, reload, offline) {
        val term = query.trim()
        results = emptyList()
        searching = term.length >= 2 && !offline
        if (!searching) return@LaunchedEffect
        delay(300)
        results = try { model.searchOnboardingShows(term, language) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
        searching = false
    }

    val target = BrinkOnboardingPolicy.followTarget(replay)
    val remaining = BrinkOnboardingPolicy.remaining(followed, picks, target)
    val chartCandidates by remember { derivedStateOf { shelves.values.flatten() } }
    val leave = onLeave?.takeIf { BrinkOnboardingPolicy.canContinueWithCurrentLibrary(loading || searching, followed, chartCandidates + results, picks) }
            val selected = remember(followed, picks) { followed + picks }
            val nothingChosen = selected.isEmpty()

    // The search keyboard closes from its Search key, from Back, and as soon as the page is dragged.
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var searchFocused by remember { mutableStateOf(false) }
    val typing = searchFocused && WindowInsets.isImeVisible
    val dismissKeyboard = remember(focus, keyboard) { { focus.clearFocus(); keyboard?.hide(); Unit } }
    BackHandler(enabled = typing) { dismissKeyboard() }
    val dragDismiss = remember(dismissKeyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && searchFocused) dismissKeyboard()
                return Offset.Zero
            }
        }
    }

    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    val gutter = LocalOnboardingGutter.current
    val start = maxOf(safe.calculateStartPadding(direction), gutter) + BrinkSpacing.space200
    val end = maxOf(safe.calculateEndPadding(direction), gutter) + BrinkSpacing.space200
    val edges = Modifier.padding(start = start, end = end)
    var dockHeight by remember { mutableIntStateOf(0) }
    val top = safe.calculateTopPadding() + OnboardingTopBarHeight + BrinkSpacing.space200
    val bottom = (if (typing) WindowInsets.ime.asPaddingValues().calculateBottomPadding() else with(density) { dockHeight.toDp() }) +
        BrinkSpacing.space200
    val slide = with(density) { BrinkTransitionMotion.SlideDistance.roundToPx() } * (if (direction == LayoutDirection.Rtl) -1 else 1)
    val chart = selectedTopics.firstOrNull { it.name == seeAll }
    val suggestionsScroll = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        val simpleNavigation = rememberBrinkDeviceProfile().simpleNavigation
        val pageMotion = brinkPageMotion()
        AnimatedContent(chart, Modifier.fillMaxSize(), label = "See all", transitionSpec = {
            if (simpleNavigation) brinkSimplePage(if (targetState != null) slide else -slide) else brinkPageSlide(pageMotion, if (targetState != null) slide else -slide)
        }) { topic ->
            if (topic != null) {
                OnboardingTopicChart(model, language, choices.indexOf(topic), topic, shelves[topic.name].orEmpty(), followed, selected, enabled,
                    PaddingValues(start = start, top = top, end = end, bottom = bottom), onToggle)
                return@AnimatedContent
            }
            LazyColumn(Modifier.fillMaxSize().nestedScroll(dragDismiss),
                state = suggestionsScroll,
                contentPadding = PaddingValues(top = top, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
                item("heading") {
                    val detail = stringResource(R.string.brink_onboarding_suggestions_detail)
                    OnboardingHeading(stringResource(R.string.brink_onboarding_suggestions), detail, edges)
                }
                item("import") { OnboardingImportCard(enabled, onImport, edges) }
                item("search") {
                    val searchLabel = stringResource(R.string.brink_onboarding_search)
                    TextField(query, { query = it.take(200) }, singleLine = true, shape = CircleShape,
                        leadingIcon = { Icon(BrinkSymbols.Search, null) },
                        placeholder = { Text(searchLabel) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
                        modifier = edges.fillMaxWidth().onFocusChanged { searchFocused = it.isFocused }
                            .semantics { contentDescription = searchLabel },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        trailingIcon = if (query.isBlank()) null else { {
                            IconButton(shapes = IconButtonDefaults.shapes(), onClick = { query = "" }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_onboarding_clear_search)) }
                        } })
                }
                if (query.trim().length >= 2) {
                    if (offline) item("search-offline") {
                        Box(edges) { BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true) }
                    }
                    else if (searching) item("search-progress") { BrinkLinearProgress(edges.fillMaxWidth()) }
                    else if (results.isEmpty()) item("search-empty") {
                        Box(edges) {
                            EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4),
                                icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = true) {
                                BrinkEmptyAction(stringResource(R.string.brink_onboarding_clear_search)) { query = "" }
                            }
                        }
                    }
                    else item("search-results") {
                        OnboardingShelf(stringResource(R.string.brink_onboarding_results), results, followed, selected, enabled,
                            ResultsPastel, start, end, onToggle)
                    }
                }
                items(selectedTopics, key = BrinkOnboardingTopic::name) { topic ->
                    val shows = shelves[topic.name]
                    if (!shows.isNullOrEmpty()) {
                        OnboardingShelf(stringResource(R.string.brink_onboarding_top_chart, brinkTopicLabel(topic.name)), shows, followed,
                            selected, enabled, choices.indexOf(topic), start, end, onToggle,
                            onMore = { dismissKeyboard(); onSeeAll(topic.name) })
                    }
                }
                if (loading) item("suggestions-progress") { BrinkLinearProgress(edges.fillMaxWidth()) }
                if (!loading && chartCandidates.isEmpty() && remaining > 0 && query.trim().length < 2) item("suggestions-empty") {
                    Box(edges) {
                        if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true)
                        else EmptyCollection(stringResource(R.string.brink_empty_onboarding_unavailable),
                            stringResource(R.string.brink_empty_onboarding_support), icon = BrinkSymbols.Podcasts, compact = true) {
                            BrinkEmptyAction(stringResource(R.string.brink_onboarding_retry), BrinkSymbols.Refresh) { reload++ }
                        }
                    }
                }
            }
        }
        val known = remember(chartCandidates, results) { (chartCandidates + results).associateBy(Show::feedUrl) }
        val chosen = remember(followed, picks, known, target) {
            (followed + picks).asSequence().distinct().take(target).map { known[it] }.toList()
        }
        AnimatedVisibility(!typing, Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            Surface(
                Modifier.widthIn(max = BrinkLayout.ONBOARDING_MAX).fillMaxWidth().onSizeChanged { dockHeight = it.height }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space50),
                shape = RoundedCornerShape(32.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shadowElevation = 6.dp,
            ) {
                OnboardingActions {
                    if (!replay) OnboardingPickSlots(chosen, target - remaining, target)
                    val colors = MaterialTheme.colorScheme
                    OnboardingContinue(
                        label = stringResource(if (nothingChosen) R.string.brink_onboarding_import_skip else R.string.brink_ui_continue_31fbef),
                        enabled = enabled,
                        colors = ButtonDefaults.buttonColors(
                            disabledContainerColor = colors.onSurface.copy(alpha = .12f).compositeOver(colors.surfaceContainerLowest),
                            disabledContentColor = colors.onSurface.copy(alpha = .38f).compositeOver(colors.surfaceContainerLowest)),
                        onClick = if (nothingChosen) onSkipFollows else onSave)
                    if (leave != null) TextButton(onClick = leave, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(if (followed.isEmpty()) R.string.brink_onboarding_continue_empty else R.string.brink_onboarding_continue_library),
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** "See all": a topic's full chart as its own edge-to-edge page, in the same rounded-square cards as its shelf. */
@Composable
private fun OnboardingTopicChart(
    model: BrinkViewModel, language: BrinkOnboardingLanguage, pastel: Int, topic: BrinkOnboardingTopic, preview: List<Show>, followed: Set<String>, selected: Set<String>,
    enabled: Boolean, padding: PaddingValues, onToggle: (String) -> Unit,
) {
    val shows by produceState(preview, topic) { value = model.onboardingTopicShows(topic, language, expanded = true).ifEmpty { preview } }
    LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        item(key = "heading", span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(R.string.brink_onboarding_top_chart, brinkTopicLabel(topic.name)),
                Modifier.padding(bottom = BrinkSpacing.space50).semantics { heading() },
                style = MaterialTheme.typography.headlineLargeEmphasized)
        }
        gridItems(shows, key = Show::feedUrl) { show ->
            OnboardingPodcastCard(show, show.feedUrl in selected, enabled && show.feedUrl !in followed, pastel) {
                onToggle(show.feedUrl)
            }
        }
    }
}

@Composable
private fun OnboardingImportCard(enabled: Boolean, onImport: () -> Unit, modifier: Modifier) {
    val (container, ink) = brinkPastelPair(2)
    Surface(onClick = onImport, enabled = enabled, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
        color = container, contentColor = ink) {
        Row(Modifier.padding(BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            BrinkShapedIcon(BrinkSymbols.ImportExport, MaterialShapes.Cookie9Sided, containerColor = brinkPastelAccent(2),
                contentColor = Color.Black, size = 52.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(stringResource(R.string.brink_onboarding_import_title), style = MaterialTheme.typography.titleMediumEmphasized)
                Text(stringResource(R.string.brink_onboarding_import_detail), style = MaterialTheme.typography.bodyMedium,
                    color = ink.copy(alpha = .72f))
            }
            Icon(BrinkSymbols.ArrowForward, null)
        }
    }
}

/** A topic's shelf. Its row scrolls to both screen edges, and its picks tick in the topic's Topics pastel. */
@Composable
private fun OnboardingShelf(
    title: String, shows: List<Show>, followed: Set<String>, selected: Set<String>, enabled: Boolean, pastel: Int,
    start: Dp, end: Dp, onToggle: (String) -> Unit, onMore: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Row(Modifier.fillMaxWidth().padding(start = start, end = end), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (onMore != null) FilledTonalButton(onClick = onMore, enabled = enabled, shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface),
                contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space125), modifier = Modifier.heightIn(min = 36.dp)) {
                Text(stringResource(R.string.brink_onboarding_see_all))
                Icon(BrinkSymbols.ArrowForward, null, Modifier.padding(start = BrinkSpacing.space50).size(18.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Sized from the onboarding column, not the window, so a wide window shows more cards rather than bigger ones.
            val inset = start - LocalOnboardingGutter.current
            val column = minOf(maxWidth, BrinkLayout.ONBOARDING_MAX)
            val cardWidth = ((column - inset - BrinkSpacing.space100 * 2) / 2.4f).coerceAtLeast(96.dp)
            LazyRow(contentPadding = PaddingValues(start = start, end = end), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                items(shows, key = Show::feedUrl) { show ->
                    Box(Modifier.width(cardWidth)) {
                        OnboardingPodcastCard(show, show.feedUrl in selected, enabled && show.feedUrl !in followed, pastel) {
                            onToggle(show.feedUrl)
                        }
                    }
                }
            }
        }
    }
}

/** The whole card follows. Picking turns its white + circle into a sunny tick in the shelf's pastel. */
@Composable
private fun OnboardingPodcastCard(show: Show, chosen: Boolean, enabled: Boolean, pastel: Int, onToggle: () -> Unit) {
    val titleLines = if (LocalDensity.current.fontScale >= 1.4f) 3 else 2
    val action = stringResource(if (chosen) R.string.brink_onboarding_following else R.string.brink_ui_follow_641d1e)
    val cover = MaterialTheme.shapes.large
    Surface(
        checked = chosen,
        onCheckedChange = { onToggle() },
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "$action, ${show.title}" },
        color = Color.Transparent,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                Box(Modifier.matchParentSize().clip(cover).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    if (show.artworkUrl.isBlank()) {
                        Image(painterResource(show.artwork), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        val context = LocalContext.current
                        val model = remember(context, show.artworkUrl) {
                            ImageRequest.Builder(context).data(show.artworkUrl).size(BrinkArtworkSizing.LIBRARY_BUCKET).build()
                        }
                        AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                Box(Modifier.align(Alignment.BottomEnd).padding(BrinkSpacing.space50).size(36.dp)
                    .background(if (chosen) brinkPastelAccent(pastel) else Color.White,
                        (if (chosen) MaterialShapes.Sunny else MaterialShapes.Circle).toShape()),
                    contentAlignment = Alignment.Center) {
                    Icon(if (chosen) BrinkSymbols.Check else BrinkSymbols.Add, null, Modifier.size(20.dp), tint = Color.Black)
                }
            }
            Text(show.title, maxLines = titleLines, minLines = titleLines, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmallEmphasized)
        }
    }
}

/** One shaped slot per required follow, filled with each pick's cover as it lands. */
@Composable
private fun OnboardingPickSlots(chosen: List<Show?>, count: Int, target: Int) {
    val label = stringResource(R.string.brink_onboarding_follow_progress, count, target)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space50)) {
        val stacked = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.3f
        val slots = @Composable {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                repeat(target) { slot -> OnboardingPickSlot(chosen.getOrNull(slot), slot < count, slot) }
            }
        }
        if (stacked) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(label, style = MaterialTheme.typography.labelLargeEmphasized)
            slots()
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            slots()
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLargeEmphasized, textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun OnboardingPickSlot(show: Show?, filled: Boolean, slot: Int) {
    val shape = onboardingPickShape(slot).toShape()
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val fill by animateFloatAsState(if (filled) 1f else 0f,
        if (decorative) MaterialTheme.motionScheme.fastSpatialSpec<Float>() else snap(), label = "Pick slot")
    Box(Modifier.size(32.dp)) {
        Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceContainerHighest, shape))
        if (filled || fill > 0f) {
            Box(Modifier.matchParentSize().graphicsLayer {
                scaleX = fill
                scaleY = fill
                this.shape = shape
                clip = true
            }.background(brinkPastelAccent(slot)), contentAlignment = Alignment.Center) {
                // Shows followed before onboarding (an import) may not be on any shelf, so they get a check instead.
                if (show != null && show.artworkUrl.isNotBlank()) {
                    val context = LocalContext.current
                    val slotPx = with(LocalDensity.current) { 32.dp.roundToPx().coerceAtLeast(1) }
                    val model = remember(context, show.artworkUrl, slotPx) {
                        ImageRequest.Builder(context).data(show.artworkUrl).size(slotPx).build()
                    }
                    AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else Icon(BrinkSymbols.Check, null, Modifier.size(16.dp), tint = Color.Black)
            }
        }
    }
}
