@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource

internal enum class BrinkTool(val title: Int, val detail: Int, val icon: ImageVector, val keywords: String) {
    Guide(R.string.brink_guide_title, R.string.brink_guide_hint, BrinkSymbols.TipsAndUpdates, "explore features guide shortcuts"),
    Shows(R.string.brink_podcast_settings_title, R.string.brink_guide_shows, BrinkSymbols.Podcasts, "show settings per podcast override"),
    Boundaries(R.string.brink_guide_boundaries, R.string.brink_guide_boundaries_help, BrinkSymbols.SkipNext, "skip intro outro start beginning credits seconds ending"),
    Alarm(R.string.brink_alarm, R.string.brink_alarm_help, BrinkSymbols.Schedule, "wake up clock schedule morning alarm"),
    Mix(R.string.brink_commute, R.string.brink_guide_mix, BrinkSymbols.UpNext, "commute drive journey timed queue mood"),
    Radio(R.string.brink_radio, R.string.brink_guide_radio, BrinkSymbols.Headphones, "radio stations livestream broadcast"),
    Together(R.string.brink_together, R.string.brink_guide_together, BrinkSymbols.Share, "friends listening party share wifi sync"),
    Review(R.string.brink_p15_review_title, R.string.brink_guide_review, BrinkSymbols.History, "spaced repetition recall cards bookmarks"),
    Books(R.string.brink_books, R.string.brink_guide_books, BrinkSymbols.ViewList, "book mentions reading list author"),
    Rare(R.string.brink_never_skip, R.string.brink_guide_rare, BrinkSymbols.Star, "never skip favourite topics stats"),
    Rerun(R.string.brink_possible_rerun, R.string.brink_guide_rerun, BrinkSymbols.History, "replay repeat rerun duplicate detection");

    val summary: Int get() = when (this) {
        Books -> R.string.brink_books_summary
        Rare -> R.string.brink_rare_summary
        Rerun -> R.string.brink_rerun_summary
        else -> detail
    }

    companion object {
        fun matching(query: String, text: (Int) -> String): List<BrinkTool> {
            if (query.isBlank()) return listOf(Guide, Shows)
            return entries.map { it to BrinkSettingsSearch.score(query, text(it.title), it.keywords) }
                .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.take(5)
        }
    }
}

@Composable
internal fun BrinkToolHost(tool: BrinkTool, state: BrinkState, model: BrinkViewModel, select: (BrinkTool?) -> Unit,
    openMix: () -> Unit, go: (BrinkSettingsCategory, Int?) -> Unit) {
    val done = { select(null) }
    val episode = state.current
    when (tool) {
        BrinkTool.Guide -> BrinkPlaybackModalSheet(stringResource(tool.title), done, headerIcon = tool.icon) {
            fun androidx.compose.foundation.lazy.LazyListScope.group(title: Int, vararg tools: BrinkTool) {
                item { BrinkSettingsSection(stringResource(title), nativeSegments = true) {
                    tools.forEachIndexed { index, entry ->
                        BrinkSettingsDestination(stringResource(entry.title), stringResource(entry.summary), entry.icon,
                            entry.ordinal % 5, ListItemDefaults.segmentedShapes(index, tools.size)) { select(entry) }
                    }
                } }
            }
            group(R.string.brink_guide_listen, BrinkTool.Mix, BrinkTool.Radio, BrinkTool.Together, BrinkTool.Alarm)
            item { BrinkSettingsSection(stringResource(R.string.brink_guide_automate), nativeSegments = true) {
                listOf(BrinkSettingsCategory.Playback to R.string.brink_fliptopause,
                    BrinkSettingsCategory.Bookmarks to R.string.brink_autobookmarks,
                    BrinkSettingsCategory.Notifications to R.string.brink_livealerts,
                    BrinkSettingsCategory.AdSkipping to R.string.brink_repeat_ads).forEachIndexed { index, (category, row) ->
                    val on = with(state.playbackSettings) {
                        when (row) {
                            R.string.brink_fliptopause -> flipToPause
                            R.string.brink_autobookmarks -> autoBookmarks
                            R.string.brink_livealerts -> liveAlerts
                            else -> skipRepeatedAds
                        }
                    }
                    val status = stringResource(if (on) R.string.brink_p15_show_on else R.string.brink_p15_show_off)
                    BrinkSettingsDestination(stringResource(row), stringResource(category.title) + " · " + status, category.icon,
                        index, ListItemDefaults.segmentedShapes(index, 4)) { go(category, row) }
                }
            } }
            group(R.string.brink_guide_learn, BrinkTool.Review, BrinkTool.Books, BrinkTool.Rare, BrinkTool.Rerun)
            group(R.string.brink_podcast_settings_title, BrinkTool.Shows, BrinkTool.Boundaries)
        }
        BrinkTool.Shows, BrinkTool.Alarm, BrinkTool.Boundaries -> BrinkPickSettingsShow(tool, state, model, done)
        BrinkTool.Radio -> BrinkRadioSheet(model, state, dismiss = done)
        BrinkTool.Mix -> BrinkCommuteSheet(state, model, onStarted = openMix, close = done)
        BrinkTool.Review -> BrinkWeeklyReviewPage(state, model, { mark, row -> done(); model.play(row, mark.positionMs) }, done)
        BrinkTool.Together -> if (episode != null) BrinkShareSheet(episode, state, model, together = true, onDismiss = done)
            else BrinkBottomSheet(stringResource(tool.title), done, headerIcon = tool.icon) {
                BrinkListeningHint(stringResource(R.string.brink_guide_play_first))
            }
        else -> BrinkBottomSheet(stringResource(tool.title), done, headerIcon = tool.icon) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkSettingsHeading(stringResource(tool.summary), stringResource(tool.detail))
                if (tool == BrinkTool.Rare) BrinkNeverSkipStats(state, model)
                if (tool == BrinkTool.Books && episode != null) {
                    val full by produceState(episode, episode.id) {
                        value = runCatching { model.readCatalog { app, _ -> BrinkCatalogStore.episode(app, episode.id) } }.getOrNull() ?: episode
                    }
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column {
                            BrinkListeningEpisode(episode)
                            BrinkBooks(full, if (state.transcriptEpisodeId == episode.id) state.transcript else emptyList(), model::seek,
                                showStatus = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkPickSettingsShow(tool: BrinkTool, state: BrinkState, model: BrinkViewModel, done: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val alarm = tool == BrinkTool.Alarm
    val chosen = state.shows.firstOrNull { it.id == selected }
    if (chosen != null) {
        val start = when (tool) {
            BrinkTool.Alarm -> PodcastSettingsPage.Alarm
            BrinkTool.Boundaries -> PodcastSettingsPage.Playback
            else -> null
        }
        BrinkShowSettingsHost(chosen, state, model, startPage = start, onDismiss = done)
        return
    }
    val list = rememberLazyListState()
    var limit by remember(query) { mutableIntStateOf(40) }
    LaunchedEffect(query) { list.scrollToItem(0) }
    val matches by produceState<List<Show>?>(null, query, limit, state.shows, state.followed) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val term = BrinkSettingsSearch.fold(query.trim())
            state.shows.asSequence().filter { it.id in state.followed || alarm && it.id == state.current?.showId }
                .filter { it.id != "local-files" && (!alarm || !BrinkYouTubeFeedUrl.isFeedUrl(it.feedUrl)) }
                .filter { term.isEmpty() || BrinkSettingsSearch.fold(it.title).contains(term) }.take(limit + 1).toList()
        }
    }
    val rows = matches
    BrinkPlaybackModalSheet(stringResource(tool.title), done, headerIcon = tool.icon, listState = list, itemSpacing = BrinkSpacing.space25) {
        item { BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_shows_b67257), Modifier.padding(bottom = BrinkSpacing.space150)) { query = it.take(100) } }
        if (rows == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (rows.isEmpty()) item { Text(stringResource(R.string.brink_guide_no_show), Modifier.padding(vertical = BrinkSpacing.space200)) }
        else {
            itemsIndexed(rows.take(limit), key = { _, it -> it.id }) { index, show ->
                BrinkListeningRow(show.title, show.publisher, index, minOf(rows.size, limit), leading = {
                    Cover(show.artwork, size = 48.dp, cornerRadius = 12.dp, artworkUrl = show.artworkUrl, showPlaceholder = true)
                }, enabled = state.loaded && !state.restoring) { selected = show.id }
            }
            if (rows.size > limit) item { TextButton({ limit += 40 }) { Text(stringResource(R.string.brink_guide_more)) } }
        }
    }
}
