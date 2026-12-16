package club.cred.brink.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.BrinkViewModel
import club.cred.brink.R
import club.cred.brink.RestorePreview
import kotlinx.coroutines.delay

/**
 * TV shell. Tab roots show the top navigation row; pushed pages (podcast, episode, player, licences) take
 * the whole screen and Back returns to the tab beneath them.
 */
@Composable
internal fun BrinkTvApp(model: BrinkViewModel, state: BrinkState, stack: List<TvRoute>, selectTab: (TvTab) -> Unit,
    navigate: (TvRoute) -> Unit, searchQuery: String, onSearchQuery: (String) -> Unit) {
    val route = stack.last()
    val tab = TvRouteState.tab(stack)
    // Scroll positions and the last focused card survive while a page is on the stack (tab roots always),
    // so Back lands where the viewer left off. Popped pages drop their saved state.
    val pages = rememberSaveableStateHolder()
    val focus = remember { HashMap<String, TvFocusRestore>() }
    val keys = remember(stack.toList()) { stack.map(TvRouteState::key).toSet() + TvTab.entries.map { TvRouteState.key(it.route) } }
    LaunchedEffect(keys) {
        (focus.keys - keys).forEach { key -> focus.remove(key); pages.removeState(key) }
    }
    var tabsFocused by remember { mutableStateOf(false) }
    when {
        state.loadFailed -> TvMessage(stringResource(R.string.brink_ui_your_library_could_not_load_your_saved_moments_are_19d9bb))
        !state.loaded -> TvLoading()
        state.pendingRestore != null -> TvRestorePrompt(model, state.pendingRestore)
        state.streamWarning != null -> TvStreamWarning(model, state.streamWarning, navigate)
        else -> Box(Modifier.fillMaxSize()) {
            val root = TvTab.of(route) != null
            Column(Modifier.fillMaxSize()) {
                if (root) TvTopBar(tab, selectTab, state, onFocus = { tabsFocused = it })
                Box(Modifier.weight(1f)) {
                    val pageKey = TvRouteState.key(route)
                    key(pageKey) {
                        pages.SaveableStateProvider(pageKey) {
                            CompositionLocalProvider(LocalTvFocusRestore provides focus.getOrPut(pageKey, ::TvFocusRestore),
                                LocalTvContentFocus provides !(root && tabsFocused)) {
                        when (route) {
                            TvRoute.Home -> TvHome(model, state, navigate, rememberTvSignIn("tv-home")) { selectTab(TvTab.Search) }
                            TvRoute.Library -> TvLibrary(model, state, navigate) { selectTab(TvTab.Search) }
                            TvRoute.UpNext -> TvUpNext(model, state, navigate)
                            TvRoute.Search -> TvSearch(model, state, searchQuery, onSearchQuery, navigate)
                            TvRoute.About -> TvSettings(model, state, navigate)
                            TvRoute.Licenses -> TvLicenses()
                            TvRoute.NowPlaying -> TvNowPlaying(model, state, navigate)
                            is TvRoute.Show -> TvShow(model, state, route.showId, navigate)
                            is TvRoute.EpisodeDetails -> TvEpisode(model, state, route, navigate)
                        }
                            }
                        }
                    }
                }
            }
            TvNotices(model, state, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * Wordmark and pill tabs. Focusing a tab opens it, as on Google TV; [focusRestorer] sends focus back to the
 * open tab when the viewer moves up from the page, so passing through the row never switches tabs by accident.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvTopBar(tab: TvTab, selectTab: (TvTab) -> Unit, state: BrinkState, onFocus: (Boolean) -> Unit) {
    val selected = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().padding(start = TvHorizontalMargin, end = TvHorizontalMargin, top = TvVerticalMargin, bottom = BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space400)) {
        Text("Brink", style = MaterialTheme.typography.headlineSmall)
        TabRow(selectedTabIndex = tab.ordinal, modifier = Modifier.focusRestorer(selected).onFocusChanged { onFocus(it.hasFocus) },
            indicator = { positions, focused ->
                positions.getOrNull(tab.ordinal)?.let {
                    TabRowDefaults.PillIndicator(currentTabPosition = it, doesTabRowHaveFocus = focused,
                        activeColor = MaterialTheme.colorScheme.onSurface, inactiveColor = MaterialTheme.colorScheme.surfaceVariant)
                }
            }) {
            TvTab.entries.forEach { entry ->
                val chosen = entry == tab
                Tab(selected = chosen, onFocus = { selectTab(entry) }, onClick = { selectTab(entry) },
                    modifier = if (chosen) Modifier.focusRequester(selected) else Modifier,
                    colors = TabDefaults.pillIndicatorTabColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedContentColor = MaterialTheme.colorScheme.onSurface, focusedContentColor = MaterialTheme.colorScheme.surface,
                        focusedSelectedContentColor = MaterialTheme.colorScheme.surface)) {
                    Text(stringResource(entry.label), style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space75))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        state.current?.let { episode ->
            // The glyph is decoration; screen readers hear the title with a Playing/Paused state instead.
            val playback = stringResource(if (state.playing) R.string.brink_ui_playing_298c39 else R.string.brink_ui_paused_c7dfb6)
            Row(Modifier.widthIn(max = 260.dp).semantics(mergeDescendants = true) { stateDescription = playback },
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.playing) "▶ " else "❚❚ ", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
                Text(episode.title, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** Library messages from shared code (saved, restored, removed from Up Next…) as a brief toast. */
@Composable
private fun TvNotices(model: BrinkViewModel, state: BrinkState, modifier: Modifier) {
    val context = LocalContext.current
    val text = state.error ?: state.notice?.resolve(context)
    LaunchedEffect(state.error, state.notice) {
        if (state.error == null && state.notice == null) return@LaunchedEffect
        delay(4_000)
        if (state.error != null) model.dismissError() else model.dismissNotice()
    }
    AnimatedVisibility(text != null, modifier.padding(bottom = TvVerticalMargin), enter = fadeIn(), exit = fadeOut()) {
        Text(text.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(max = 640.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurface)
                .padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space150))
    }
}

/** TV form of the phone's restore confirmation, in the same localized words. */
@Composable
private fun TvRestorePrompt(model: BrinkViewModel, preview: RestorePreview) {
    BackHandler { model.cancelRestore() }
    val focus = rememberInitialFocus(preview)
    val date = if (preview.createdAt > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(preview.createdAt))
        else stringResource(R.string.brink_msg_an_earlier_brink_version_b60485)
    Column(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin * 2, vertical = TvVerticalMargin),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250, Alignment.CenterVertically)) {
        Text(when {
            preview.fromIphone -> stringResource(R.string.brink_iphone_backup_confirm)
            preview.recovery -> stringResource(R.string.brink_msg_recover_previous_library_c1b200)
            else -> stringResource(R.string.brink_msg_replace_this_library_cf0d81)
        }, style = MaterialTheme.typography.headlineMedium)
        Text(if (preview.fromIphone) stringResource(R.string.brink_iphone_backup_summary,
                preview.shows, preview.episodes, preview.playlists, preview.bookmarks)
            else if (preview.recovery) stringResource(R.string.brink_msg_this_will_bring_back_the_library_from_be_a0aef8)
            else stringResource(R.string.brink_msg_the_backup_from_contains_and_with_your_l_e26adc, date,
                if (preview.followed >= 0) pluralStringResource(R.plurals.brink_msg_followed_podcasts_d85a72, preview.followed, preview.followed)
                else pluralStringResource(R.plurals.brink_msg_shows_6d8dbb, preview.shows, preview.shows),
                pluralStringResource(R.plurals.brink_msg_playlists_35311e, preview.playlists, preview.playlists),
                pluralStringResource(R.plurals.brink_msg_bookmarks_03c6f2, preview.bookmarks, preview.bookmarks)),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            TvAction(when {
                preview.fromIphone -> stringResource(R.string.brink_iphone_backup_import)
                preview.recovery -> stringResource(R.string.brink_msg_recover_4addbf)
                else -> stringResource(R.string.brink_msg_replace_library_d569e7)
            }, model::confirmRestore, Modifier.focusRequester(focus), primary = true)
            TvAction(stringResource(R.string.brink_ui_cancel_19766e), model::cancelRestore)
        }
    }
}
