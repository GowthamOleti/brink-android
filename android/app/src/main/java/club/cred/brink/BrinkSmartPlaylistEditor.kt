@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.icu.text.ListFormatter
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

import android.app.DownloadManager
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val smartRulesSaver = Saver<BrinkSmartRules, String>(
    save = { BrinkSmartPlaylistCodec.encode(BrinkSmartPlaylist("draft", "Draft", it)).toString() },
    restore = { BrinkSmartPlaylistCodec.decode(org.json.JSONObject(it)).rules },
)

private enum class ComposerRule(val title: Int) {
    Podcasts(R.string.brink_ui2_podcasts), Genres(R.string.brink_composer_genres),
    Duration(R.string.brink_ui_duration_4fc52a), PlaylistLength(R.string.brink_p15_playlist_length),
    Status(R.string.brink_playlist_rules_listening_status),
    ReleaseDate(R.string.brink_label_releases_from), Download(R.string.brink_download_filter_title),
    Media(R.string.brink_playlist_rules_media_type), Folder(R.string.brink_ui_folders_c4d6bb),
    Liked(R.string.brink_p15_rule_liked), Archived(R.string.brink_ui_include_archived_episodes_ae2bfb),
    Limit(R.string.brink_ui_episode_limit_a8e22c);

    fun applied(rules: BrinkSmartRules) = when (this) {
        Podcasts -> rules.showIds.isNotEmpty() || rules.showLimits.isNotEmpty()
        Genres -> rules.genres.isNotEmpty()
        Folder -> rules.folderId != null
        Status -> rules.status != BrinkPlaylistComposerPolicy.defaultRules.status
        ReleaseDate -> rules.releasedWithinDays != null
        Duration -> rules.minDurationSec != 0 || rules.maxDurationSec != null
        PlaylistLength -> rules.playlistMinutes != null
        Media -> rules.mediaType != BrinkSmartMediaType.Any
        Download -> rules.downloaded != BrinkSmartDownload.Any
        Liked -> rules.likedOnly || rules.excludeLiked
        Archived -> rules.includeArchived
        Limit -> rules.resultLimit != null
    }
}

private data class ComposerPreview(val rules: BrinkSmartRules, val result: BrinkSmartPlaylistResult?)

@Composable
internal fun BrinkPlaylistComposer(initial: BrinkSmartPlaylist?, state: BrinkState, model: BrinkViewModel,
    onSave: (BrinkSmartPlaylist?, String, BrinkSmartRules?, Int?) -> Boolean, onDismiss: () -> Unit) {
    val key = initial?.id ?: "new"
    val originalJson = rememberSaveable(key) { initial?.let { BrinkSmartPlaylistCodec.encode(it).toString() }.orEmpty() }
    val original = remember(originalJson) {
        originalJson.takeIf(String::isNotEmpty)?.let { BrinkSmartPlaylistCodec.decode(org.json.JSONObject(it)) }
    }
    var name by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    var rules by rememberSaveable(key, stateSaver = smartRulesSaver) {
        mutableStateOf(initial?.rules ?: BrinkPlaylistComposerPolicy.defaultRules)
    }
    var color by rememberSaveable(key) { mutableStateOf(initial?.let { state.librarySettings.playlistFolderColors["smart:${it.id}"] }) }
    var activeRule by rememberSaveable(key) { mutableStateOf<ComposerRule?>(null) }
    var sortOpen by rememberSaveable(key) { mutableStateOf(false) }
    var committing by remember(key) { mutableStateOf(false) }
    var previewAttempt by remember(key) { mutableIntStateOf(0) }
    val feedback = LocalBrinkFeedback.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val shows = remember(state.shows, state.followed, rules.showIds) {
        state.shows.filter { it.id in state.followed || it.id in rules.showIds }
    }
    val genres = remember(state.shows, state.followed) {
        BrinkPlaylistGenres.available(state.shows.filter { it.id in state.followed })
    }
    val validFolder = rules.folderId == null || state.folders.any { it.id == rules.folderId }
    // iPhone 12-12: creating asks Manual or Smart up front (Manual by default). Switching back to Manual keeps the
    // draft rules but ignores them; Smart needs a real narrowing rule before it can be saved.
    var smartType by rememberSaveable(key) { mutableStateOf(initial != null) }
    val hasNarrowingRule = BrinkPlaylistComposerPolicy.createsSmartPlaylist(rules)
    val live = original != null || (smartType && hasNarrowingRule)
    val showRules = original != null || smartType
    val locale = LocalConfiguration.current.locales[0]
    val suggestedNames = remember(shows, rules.showIds, rules.genres, locale) {
        val labels = when {
            rules.showIds.size in 1..2 && rules.genres.isEmpty() -> shows.filter { it.id in rules.showIds }.map { it.title }
            rules.genres.size in 1..2 && rules.showIds.isEmpty() -> rules.genres.toList()
            else -> emptyList()
        }
        labels.takeIf { it.isNotEmpty() }?.let { ListFormatter.getInstance(locale).format(it) }
    }
    val applied = ComposerRule.entries.filter { it.applied(rules) }
    // One rule other than shows, genres or the limit names the playlist after its value ("Last 7 days", "Video").
    val singleRule = applied.singleOrNull()?.takeIf { suggestedNames == null && smartType &&
        it != ComposerRule.Podcasts && it != ComposerRule.Genres && it != ComposerRule.Limit && it != ComposerRule.PlaylistLength }
    val singleRuleName = singleRule?.let { composerSummary(it, rules, shows, state.folders) }
    val suggested = suggestedNames ?: singleRuleName ?: stringResource(R.string.brink_ui_new_playlist_b5db70)
    val canSave = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && validFolder
    val preview by produceState<ComposerPreview?>(null, live, rules, canSave, state.catalogVersion, state.followed,
        state.folders, state.completed, state.archived, state.liked, state.resumes, state.downloads, previewAttempt) {
        if (!live || !canSave) { value = null; return@produceState }
        delay(350)
        try {
            value = ComposerPreview(rules, model.readCatalog { app, check ->
                val context = BrinkSmartPlaylistContext(state.followed, state.folders, state.completed,
                    state.resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet(),
                    state.downloads.asSequence().filter { it.value.status == DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet(),
                    state.liked, System.currentTimeMillis(), state.archived, BrinkPlaylistGenres.fromShows(state.shows))
                val candidates = BrinkSmartPlaylistEngine.scope(rules, context).asSequence().flatMap { id ->
                    BrinkCatalogStore.browsePreviews(app, id, check)
                }
                BrinkSmartPlaylistEngine.evaluate(candidates, rules, context, 4, check)
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { value = ComposerPreview(rules, null) }
    }
    fun openRule(rule: ComposerRule) {
        focus.clearFocus()
        feedback(BrinkHaptic.Press)
        activeRule = rule
    }
    val ruleRow: @Composable (ComposerRule) -> Unit = { rule ->
        SmartEditorRow(stringResource(rule.title), composerSummary(rule, rules, shows, state.folders),
            icon = BrinkSymbols.KeyboardArrowRight) { openRule(rule) }
    }
    BrinkPlaybackModalSheet(
        stringResource(if (original == null) R.string.brink_ui_new_playlist_b5db70 else R.string.brink_composer_edit),
        onDismiss, fullHeight = showRules, itemSpacing = BrinkSpacing.space200,
        floatingActions = { dismiss ->
            BrinkSheetPrimaryButton(
                label = stringResource(when {
                    original != null -> R.string.brink_ui_save_1509f5
                    smartType -> R.string.brink_p12_create_smart_playlist
                    else -> R.string.brink_playlist_create
                }),
                enabled = canSave && !committing && (original != null || !smartType || hasNarrowingRule),
            ) {
                committing = true
                val saved = onSave(original, name.trim().ifBlank { suggested }.take(80), rules.takeIf { live }, color)
                if (saved) { feedback(BrinkHaptic.Confirm); dismiss() } else committing = false
            }
        },
    ) {
        item("playlist-name") {
            BrinkCollectionFields(BrinkSymbols.PlaylistPlay, stringResource(R.string.brink_ui_playlist_name_159728),
                name, { name = it }, color, { color = it }, suggestion = suggested)
        }
        if (original == null) item("playlist-type") {
            BrinkSettingsSection(stringResource(R.string.brink_p12_playlist_type),
                subtitle = stringResource(if (smartType) R.string.brink_p12_smart_footer else R.string.brink_p12_manual_footer),
                bottomSpacing = BrinkSpacing.space0, nativeSegments = true) {
                BrinkPlayerSettingsSegments(
                    labels = listOf(stringResource(R.string.brink_p12_playlist_type_manual),
                        stringResource(R.string.brink_p12_playlist_type_smart)),
                    selected = if (smartType) 1 else 0, enabled = { true },
                    onSelect = { focus.clearFocus(); smartType = it == 1 }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (showRules) {
            // Keep a rule in the same place after choosing or clearing it.
            item("playlist-sources") {
                BrinkSettingsSection(stringResource(R.string.brink_ui_library_dc20b3),
                    stringResource(if (applied.isEmpty()) R.string.brink_p12_smart_rule_guide else R.string.brink_playlist_rules_match_all),
                    bottomSpacing = BrinkSpacing.space0) {
                    ruleRow(ComposerRule.Podcasts)
                    ruleRow(ComposerRule.Genres)
                    ruleRow(ComposerRule.Folder)
                }
            }
            item("playlist-filters") {
                BrinkSettingsSection(stringResource(R.string.brink_p12_episode_filters), bottomSpacing = BrinkSpacing.space0) {
                    ruleRow(ComposerRule.Status)
                    ruleRow(ComposerRule.ReleaseDate)
                    ruleRow(ComposerRule.Duration)
                    ruleRow(ComposerRule.Media)
                    ruleRow(ComposerRule.Download)
                    ruleRow(ComposerRule.Liked)
                    ruleRow(ComposerRule.Archived)
                }
            }
            if (live) item("playlist-limits") {
                BrinkSettingsSection(stringResource(R.string.brink_ui_playlist_cd95b4), bottomSpacing = BrinkSpacing.space0) {
                    ruleRow(ComposerRule.Limit)
                    ruleRow(ComposerRule.PlaylistLength)
                    SmartEditorRow(stringResource(R.string.brink_ui_sort_episodes_53f86c),
                        brinkUiLabel(smartSortLabel(rules.sort)), BrinkSymbols.KeyboardArrowRight) { sortOpen = true }
                }
            }
        }
        if (live) {
            item("playlist-preview") {
                Text(stringResource(R.string.brink_ui_preview_324b13), style = MaterialTheme.typography.titleMediumEmphasized)
                val current = preview?.takeIf { it.rules == rules }
                when {
                    !validFolder -> Text(stringResource(R.string.brink_playlist_rules_unavailable_folder))
                    current == null -> BrinkInlineLoadingIndicator(size = 24.dp)
                    current.result == null -> BrinkEmptyAction(stringResource(R.string.brink_card_retry_preview), BrinkSymbols.Refresh) { previewAttempt++ }
                    current.result.totalCount == 0 -> Text(stringResource(R.string.brink_empty_smart_playlist))
                    else -> Text(pluralStringResource(R.plurals.brink_queue_episodes, current.result.totalCount, current.result.totalCount),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Keep the preview's footprint during the debounce so the controls above it don't jump under a tap.
            val snapshot = preview
            if (snapshot != null && snapshot.rules != rules) {
                items(snapshot.result?.episodes?.size ?: 0) {
                    BrinkSkeletonBlock(Modifier.fillMaxWidth().height(72.dp), MaterialTheme.shapes.medium)
                }
            } else items(snapshot?.result?.episodes.orEmpty(), key = { "preview:${it.id}" }) { episode ->
                ListItem(content = { Text(episode.title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    supportingContent = { Text(episode.showTitle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    leadingContent = { Cover(episode.artwork, artworkUrl = episode.artworkUrl, size = 40.dp) })
            }
        }
    }
    val closeRule = { activeRule = null }
    when (activeRule) {
        ComposerRule.Podcasts -> SmartShowPicker(shows, rules.showIds, rules.showLimits, { selected ->
            // A limit belongs to a chosen show; with every followed show included, any followed show may keep one.
            rules = rules.copy(showIds = selected, showLimits = if (selected.isEmpty()) rules.showLimits
                else rules.showLimits.filterKeys(selected::contains))
        }, { show, limit -> rules = rules.copy(showLimits = if (limit == null) rules.showLimits - show else rules.showLimits + (show to limit)) },
            closeRule)
        ComposerRule.PlaylistLength -> ComposerPlaylistLengthPicker(rules.playlistMinutes, { rules = rules.copy(playlistMinutes = it) }, closeRule)
        ComposerRule.Genres -> ComposerGenrePicker(genres, rules.genres, { rules = rules.copy(genres = it) }, closeRule)
        ComposerRule.Folder -> SmartFolderPicker(state.folders, rules.folderId, { rules = rules.copy(folderId = it) }, closeRule)
        ComposerRule.Duration -> ComposerDurationPicker(rules, { rules = it }, closeRule)
        ComposerRule.Status -> ComposerChoices(ComposerRule.Status.title, rules.status, BrinkSmartStatus.entries, ::smartStatusLabel, closeRule) {
            rules = rules.copy(status = it)
        }
        ComposerRule.ReleaseDate -> ComposerChoices(ComposerRule.ReleaseDate.title, rules.releasedWithinDays,
            listOf(null) + BrinkSmartRules.releaseWindows, { releasedWithinLabel(resources, it) }, closeRule) {
            rules = rules.copy(releasedWithinDays = it)
        }
        ComposerRule.Media -> ComposerChoices(ComposerRule.Media.title, rules.mediaType, BrinkSmartMediaType.entries, ::smartMediaLabel, closeRule) {
            rules = rules.copy(mediaType = it)
        }
        ComposerRule.Download -> ComposerChoices(ComposerRule.Download.title, rules.downloaded, BrinkSmartDownload.entries, ::smartDownloadLabel, closeRule) {
            rules = rules.copy(downloaded = it)
        }
        ComposerRule.Liked -> ComposerChoices(ComposerRule.Liked.title, likedState(rules), BrinkSmartLikedState.entries,
            { resources.getString(it.label) }, closeRule) {
            rules = rules.copy(likedOnly = it == BrinkSmartLikedState.Only, excludeLiked = it == BrinkSmartLikedState.Exclude)
        }
        ComposerRule.Archived -> ComposerChoices(ComposerRule.Archived.title, rules.includeArchived, listOf(false, true),
            { resources.getString(if (it) R.string.brink_composer_on else R.string.brink_ui_off_e3de5a) }, closeRule) {
            rules = rules.copy(includeArchived = it)
        }
        ComposerRule.Limit -> ComposerChoices(ComposerRule.Limit.title, rules.resultLimit,
            listOf(null) + BrinkSmartRules.resultLimits, { episodeLimitLabel(resources, it) }, closeRule) {
            rules = rules.copy(resultLimit = it)
        }
        null -> Unit
    }
    if (sortOpen) ComposerChoices(R.string.brink_ui_sort_episodes_53f86c, rules.sort, BrinkSmartSort.entries,
        ::smartSortLabel, { sortOpen = false }) { rules = rules.copy(sort = it) }
}

@Composable
private fun composerSummary(rule: ComposerRule, rules: BrinkSmartRules, shows: List<Show>, folders: List<BrinkFolder>): String {
    val resources = androidx.compose.ui.platform.LocalResources.current
    return when (rule) {
        ComposerRule.Podcasts -> {
            val base = if (rules.showIds.isEmpty()) stringResource(R.string.brink_ui_all_followed_shows_de3968)
                else shows.firstOrNull { rules.showIds.size == 1 && it.id in rules.showIds }?.title
                    ?: stringResource(R.string.brink_label_selected, rules.showIds.size)
            if (rules.showLimits.isEmpty()) base else stringResource(R.string.brink_p15_rule_show_limits_summary, base)
        }
        ComposerRule.Genres -> when (rules.genres.size) {
            0 -> stringResource(R.string.brink_composer_any_genre)
            1 -> rules.genres.first()
            else -> stringResource(R.string.brink_label_selected, rules.genres.size)
        }
        ComposerRule.Folder -> folders.firstOrNull { it.id == rules.folderId }?.name ?: stringResource(
            if (rules.folderId == null) R.string.brink_ui_any_folder_2d5692 else R.string.brink_playlist_rules_unavailable_folder)
        ComposerRule.Duration -> if (rules.minDurationSec == 0 && rules.maxDurationSec == null) stringResource(R.string.brink_ui_no_limit_10850b)
            else listOfNotNull(rules.minDurationSec.takeIf { it > 0 }?.let {
                stringResource(R.string.brink_composer_duration_min, brinkDuration(it * 1000L))
            }, rules.maxDurationSec?.let {
                stringResource(R.string.brink_composer_duration_max, brinkDuration(it * 1000L))
            }).joinToString(" · ")
        ComposerRule.Status -> brinkUiLabel(smartStatusLabel(rules.status))
        ComposerRule.ReleaseDate -> releasedWithinLabel(resources, rules.releasedWithinDays)
        ComposerRule.Download -> brinkUiLabel(smartDownloadLabel(rules.downloaded))
        ComposerRule.Media -> brinkUiLabel(smartMediaLabel(rules.mediaType))
        ComposerRule.Liked -> stringResource(likedState(rules).label)
        ComposerRule.PlaylistLength -> playlistLengthLabel(resources, rules.playlistMinutes)
        ComposerRule.Archived -> stringResource(if (rules.includeArchived) R.string.brink_composer_on else R.string.brink_ui_off_e3de5a)
        ComposerRule.Limit -> episodeLimitLabel(resources, rules.resultLimit)
    }
}

/** iPhone's three Liked states over the stored pair of flags. */
internal enum class BrinkSmartLikedState(val label: Int) {
    All(R.string.brink_p15_liked_all), Only(R.string.brink_p15_liked_only), Exclude(R.string.brink_p15_liked_exclude)
}
internal fun likedState(rules: BrinkSmartRules): BrinkSmartLikedState = when {
    rules.likedOnly -> BrinkSmartLikedState.Only
    rules.excludeLiked -> BrinkSmartLikedState.Exclude
    else -> BrinkSmartLikedState.All
}

/** "Up to 1h total" (iPhone), or No limit. */
internal fun playlistLengthLabel(resources: android.content.res.Resources, minutes: Int?): String =
    if (minutes == null) resources.getString(R.string.brink_ui_no_limit_10850b)
    else resources.getString(R.string.brink_p15_playlist_length_total, brinkMinutesLabel(minutes))

/** Whole hours read "1h", as on iPhone, rather than "1h 0m". */
internal fun brinkMinutesLabel(minutes: Int): String =
    if (minutes >= 60 && minutes % 60 == 0 && java.util.Locale.getDefault().language == "en") "${minutes / 60}h"
    else brinkDuration(minutes * 60_000L)

private fun releasedWithinLabel(resources: android.content.res.Resources, days: Int?): String = when (days) {
    null -> resources.getString(R.string.brink_ui_any_time_d78541)
    1 -> resources.getString(R.string.brink_ui_last_24_hours_99d633)
    else -> resources.getQuantityString(R.plurals.brink_ui_last_days_ecb83f, days, days)
}

private fun episodeLimitLabel(resources: android.content.res.Resources, limit: Int?): String =
    if (limit == null) resources.getString(R.string.brink_ui_no_limit_10850b)
    else resources.getQuantityString(R.plurals.brink_queue_episodes, limit, limit)

private fun smartMediaLabel(value: BrinkSmartMediaType): String = when (value) {
    BrinkSmartMediaType.Any -> "Audio and video"
    BrinkSmartMediaType.Audio -> "Audio only"
    BrinkSmartMediaType.Video -> "Video only"
}

@Composable
private fun SmartEditorRow(title: String, value: String, icon: ImageVector, onClick: () -> Unit) {
    ListItem(onClick = onClick, content = { Text(title) },
        supportingContent = { Text(value) }, trailingContent = { Icon(icon, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun <T> ComposerChoices(title: Int, selected: T, options: List<T>, label: (T) -> String, close: () -> Unit, choose: (T) -> Unit) {
    BrinkPlaybackModalSheet(stringResource(title), close, headerIcon = BrinkSymbols.FilterList, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
        itemsIndexed(options) { index, option ->
            BrinkSheetChoice(brinkUiLabel(label(option)), option == selected, index, options.size) {
                choose(option)
                dismiss()
            }
        }
    }
}

@Composable
private fun ComposerDone(count: Int, dismiss: () -> Unit) {
    val done = stringResource(R.string.brink_ui_done_11a676)
    val label = if (count > 0) "$done · " + stringResource(R.string.brink_label_selected, count) else done
    BrinkSheetPrimaryButton(label, true, dismiss)
}

internal fun brinkGenreIcon(genre: String): ImageVector = when (BrinkPlaylistGenres.key(genre)) {
    "arts", "design" -> BrinkSymbols.Palette
    "business", "entrepreneurship", "investing" -> Icons.Default.BusinessCenter
    "comedy", "stand-up" -> Icons.Default.TheaterComedy
    "education", "courses" -> Icons.Default.School
    "fiction", "books", "drama" -> Icons.Default.AutoStories
    "government", "politics" -> Icons.Default.AccountBalance
    "health & fitness", "fitness", "nutrition" -> Icons.Default.FitnessCenter
    "history" -> BrinkSymbols.History
    "kids & family", "parenting" -> Icons.Default.FamilyRestroom
    "leisure", "games", "video games" -> Icons.Default.SportsEsports
    "music" -> Icons.Default.MusicNote
    "news", "daily news" -> Icons.Default.Newspaper
    "religion & spirituality", "spirituality" -> Icons.Default.SelfImprovement
    "science", "physics", "chemistry" -> BrinkSymbols.Science
    "society & culture", "places & travel" -> Icons.Default.Public
    "sports" -> Icons.Default.SportsSoccer
    "technology" -> Icons.Default.Computer
    "true crime" -> Icons.Default.Fingerprint
    "tv & film", "film reviews" -> Icons.Default.Movie
    else -> BrinkSymbols.Interests
}

@Composable
private fun ComposerGenrePicker(available: List<String>, selected: Set<String>, change: (Set<String>) -> Unit, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val labels = remember(available, selected) { (available + selected).distinctBy(BrinkPlaylistGenres::key) }
    val found = remember(labels, query) { labels.filter { it.contains(query.trim(), ignoreCase = true) } }
    val selectedByKey = remember(selected) { selected.associateBy(BrinkPlaylistGenres::key) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_composer_genres), close, headerIcon = BrinkSymbols.Interests, itemSpacing = ListItemDefaults.SegmentedGap, fullHeight = true,
        floatingActions = { ComposerDone(selected.size, it) }) {
        item {
            BrinkPageSearchField(query, stringResource(R.string.brink_composer_search_genres),
                Modifier.padding(bottom = BrinkSpacing.space150)) { query = it.take(120) }
        }
        item {
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(0, found.size + 1),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                content = { Text(stringResource(R.string.brink_composer_any_genre)) }, selected = selected.isEmpty(),
                onClick = { change(emptySet()) }, trailingContent = { Checkbox(selected.isEmpty(), null) })
        }
        if (found.isEmpty()) item {
            Text(stringResource(if (query.isBlank() && available.isEmpty()) R.string.brink_library_find_follows
                else R.string.brink_library_no_matches), modifier = Modifier.padding(BrinkSpacing.space200))
        }
        itemsIndexed(found, key = { _, genre -> BrinkPlaylistGenres.key(genre) }) { index, genre ->
            val existing = selectedByKey[BrinkPlaylistGenres.key(genre)]
            val enabled = existing != null || selected.size < BrinkSmartRules.MAX_GENRES
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index + 1, found.size + 1),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                content = { Text(genre) }, selected = existing != null, enabled = enabled,
                leadingContent = { Icon(brinkGenreIcon(genre), null) }, onClick = {
                change(if (existing == null) selected + genre else selected - existing)
            }, trailingContent = { Checkbox(existing != null, null, enabled = enabled) })
        }
    }
}

@Composable
private fun ComposerDurationPicker(rules: BrinkSmartRules, change: (BrinkSmartRules) -> Unit, close: () -> Unit) {
    val initialMin = rules.minDurationSec.takeIf { it > 0 }?.let { (it / 60).toString() }.orEmpty()
    val initialMax = rules.maxDurationSec?.let { (it / 60).toString() }.orEmpty()
    var minimum by rememberSaveable { mutableStateOf(initialMin) }
    var maximum by rememberSaveable { mutableStateOf(initialMax) }
    val min = if (minimum == initialMin) rules.minDurationSec else if (minimum.isBlank()) 0 else (minimum.toIntOrNull() ?: -1) * 60
    val max = if (maximum == initialMax) rules.maxDurationSec else maximum.toIntOrNull()?.times(60)
    val valid = min in 0..31_536_000 && (maximum.isBlank() || max != null && max in min..31_536_000)
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_duration_4fc52a), close, headerIcon = BrinkSymbols.Schedule, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
        // iPhone's length presets; the fields below stay for any other range.
        itemsIndexed(BrinkDurationPreset.entries) { index, preset ->
            val chosen = rules.minDurationSec == preset.minSec && rules.maxDurationSec == preset.maxSec
            BrinkSheetChoice(stringResource(preset.label), chosen, index, BrinkDurationPreset.entries.size) {
                change(rules.copy(minDurationSec = preset.minSec, maxDurationSec = preset.maxSec))
                dismiss()
            }
        }
        item {
            Column(Modifier.padding(top = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(stringResource(R.string.brink_p15_duration_custom), style = MaterialTheme.typography.titleSmallEmphasized)
                OutlinedTextField(minimum, { minimum = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.brink_ui_min_minutes_e7bfeb)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), shape = brinkInputShape())
                OutlinedTextField(maximum, { maximum = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.brink_ui_max_minutes_b561b3)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), isError = !valid, shape = brinkInputShape())
                if (!valid) Text(stringResource(R.string.brink_ui_use_a_maximum_at_least_as_long_as_the_minimum_ffa446),
                    color = MaterialTheme.colorScheme.error)
                BrinkSheetPrimaryButton(stringResource(R.string.brink_ui_done_11a676), valid) {
                    change(rules.copy(minDurationSec = min, maxDurationSec = max))
                    dismiss()
                }
            }
        }
    }
}

@Composable
private fun SmartShowPicker(shows: List<Show>, selected: Set<String>, limits: Map<String, Int>, change: (Set<String>) -> Unit,
    changeLimit: (String, Int?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val candidates = remember(shows, query) {
        val term = query.trim().lowercase(Locale.ROOT)
        shows.asSequence().filter { term.isEmpty() || it.title.lowercase(Locale.ROOT).contains(term) }.take(50).toList()
    }
    val feedback = LocalBrinkFeedback.current
    var limitShowId by rememberSaveable { mutableStateOf<String?>(null) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui2_podcasts), onDismiss, headerIcon = BrinkSymbols.Podcasts, itemSpacing = ListItemDefaults.SegmentedGap, fullHeight = true,
        floatingActions = { ComposerDone(selected.size, it) }) {
        item {
            BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_shows_b67257),
                Modifier.padding(bottom = BrinkSpacing.space150)) { query = it.take(120) }
        }
        item {
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(0, candidates.size + 1),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                content = { Text(stringResource(R.string.brink_ui_all_followed_shows_de3968)) },
                selected = selected.isEmpty(), trailingContent = { Checkbox(selected.isEmpty(), null) },
                onClick = { feedback(BrinkHaptic.Selection); change(emptySet()) })
        }
        if (shows.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_library_no_follows), stringResource(R.string.brink_library_find_follows),
                icon = BrinkSymbols.Podcasts, compact = true)
        } else if (candidates.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_library_no_matches), "", icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = true) {
                BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
            }
        }
        itemsIndexed(candidates, key = { _, show -> show.id }) { index, show ->
            val checked = show.id in selected
            val limit = limits[show.id]
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index + 1, candidates.size + 1),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                content = { Text(show.title) }, selected = checked,
                leadingContent = { Cover(show.artwork, size = 48.dp, artworkUrl = show.artworkUrl,
                    showPlaceholder = true, decodeSizePx = 144) },
                supportingContent = limit?.let { count -> @Composable {
                    Text(pluralStringResource(R.plurals.brink_p15_latest_episodes, count, count))
                } },
                onClick = { feedback(BrinkHaptic.Selection); change(toggle(selected, show.id)) },
                trailingContent = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (checked || selected.isEmpty()) IconButton(shapes = IconButtonDefaults.shapes(), onClick = { limitShowId = show.id }) {
                        Icon(BrinkSymbols.Tune, stringResource(R.string.brink_p15_show_episode_limit, show.title))
                    }
                    Checkbox(checked, onCheckedChange = null)
                } })
        }
        if (candidates.size == 50) item {
            Text(stringResource(R.string.brink_ui_search_to_find_more_shows_204bde), style = MaterialTheme.typography.bodySmall)
        }
    }
    limitShowId?.let { id ->
        val show = shows.firstOrNull { it.id == id } ?: return@let
        BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_show_episode_limit, show.title),
            { limitShowId = null }, headerIcon = BrinkSymbols.Tune, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
            val options = listOf<Int?>(null) + BrinkSmartRules.showLimitChoices
            itemsIndexed(options) { index, option ->
                val checked = option == limits[id]
                val label = if (option == null) stringResource(R.string.brink_ui_no_limit_10850b)
                    else pluralStringResource(R.plurals.brink_p15_latest_episodes, option, option)
                BrinkSheetChoice(label, checked, index, options.size) {
                    if (!checked) changeLimit(id, option)
                    dismiss()
                }
            }
        }
    }
}

/** iPhone "Playlist Length": a total-time budget for the whole playlist, in 5-minute steps from 30 minutes. */
@Composable
private fun ComposerPlaylistLengthPicker(selected: Int?, change: (Int?) -> Unit, close: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val feedback = LocalBrinkFeedback.current
    var value by rememberSaveable { mutableStateOf(selected) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_playlist_length), close, headerIcon = BrinkSymbols.Schedule, itemSpacing = ListItemDefaults.SegmentedGap, floatingActions = { dismiss ->
        BrinkSheetPrimaryButton(stringResource(R.string.brink_ui_done_11a676), true) { change(value); dismiss() }
    }) { _ ->
        item {
            Text(stringResource(R.string.brink_p15_playlist_length_help), Modifier.padding(bottom = BrinkSpacing.space100),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val options = listOf<Int?>(null) + BrinkSmartRules.playlistMinuteChoices
        itemsIndexed(options) { index, option ->
            val label = if (option == null) resources.getString(R.string.brink_ui_no_limit_10850b) else brinkMinutesLabel(option)
            BrinkSheetChoice(label, option == value, index, options.size) {
                feedback(BrinkHaptic.Selection)
                value = option
            }
        }
        value?.let { minutes ->
            item {
                Row(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space150), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Text(playlistLengthLabel(resources, minutes), Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
                    val step = 5
                    BrinkIconActionGroup(listOf(
                        BrinkIconAction(Icons.Default.Remove, stringResource(R.string.brink_p15_playlist_length_shorter),
                            enabled = minutes > BrinkSmartRules.MIN_PLAYLIST_MINUTES) {
                            feedback(BrinkHaptic.Selection)
                            value = (minutes - step).coerceAtLeast(BrinkSmartRules.MIN_PLAYLIST_MINUTES)
                        },
                        BrinkIconAction(BrinkSymbols.Add, stringResource(R.string.brink_p15_playlist_length_longer),
                            enabled = minutes < BrinkSmartRules.MAX_PLAYLIST_MINUTES) {
                            feedback(BrinkHaptic.Selection)
                            value = (minutes + step).coerceAtMost(BrinkSmartRules.MAX_PLAYLIST_MINUTES)
                        },
                    ))
                }
            }
        }
    }
}

/** iPhone's episode-length presets, in whole seconds; strict bounds sit one second inside so an exact hour is neither. */
internal enum class BrinkDurationPreset(val label: Int, val minSec: Int, val maxSec: Int?) {
    Any(R.string.brink_p15_duration_any, 0, null),
    Short(R.string.brink_p15_duration_short, 0, 20 * 60 - 1),
    Medium(R.string.brink_p15_duration_medium, 20 * 60, 40 * 60),
    Long(R.string.brink_p15_duration_long, 40 * 60 + 1, null),
    UnderAnHour(R.string.brink_p15_duration_under_hour, 0, 60 * 60 - 1),
    OverAnHour(R.string.brink_p15_duration_over_hour, 60 * 60 + 1, null),
}

@Composable
private fun SmartFolderPicker(folders: List<BrinkFolder>, selected: String?, change: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val candidates = remember(folders, query) {
        val term = query.trim().lowercase(Locale.ROOT)
        folders.asSequence().filter { term.isEmpty() || it.name.lowercase(Locale.ROOT).contains(term) }.take(50).toList()
    }
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_folders_c4d6bb), onDismiss, headerIcon = BrinkSymbols.Folder, itemSpacing = ListItemDefaults.SegmentedGap, fullHeight = true) { dismiss ->
        item {
            BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_folders_b2132d),
                Modifier.padding(bottom = BrinkSpacing.space150)) { query = it.take(120) }
        }
        item {
            BrinkSheetChoice(stringResource(R.string.brink_ui_any_folder_2d5692), selected == null, 0, candidates.size + 1) {
                change(null)
                dismiss()
            }
        }
        itemsIndexed(candidates, key = { _, folder -> folder.id }) { index, folder ->
            BrinkSheetChoice(folder.name, selected == folder.id, index + 1, candidates.size + 1) {
                feedback(BrinkHaptic.Selection)
                change(folder.id)
                dismiss()
            }
        }
        if (folders.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_library_no_folders), stringResource(R.string.brink_ui_create_a_folder_in_library_first_215743),
                icon = BrinkSymbols.Folder, compact = true)
        } else if (candidates.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_library_no_matches), "", icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = true) {
                BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
            }
        }
        if (candidates.size == 50) item { Text(stringResource(R.string.brink_ui_search_to_find_more_folders_82a8d3), style = MaterialTheme.typography.bodySmall) }
    }
}

internal fun smartStatusLabel(value: BrinkSmartStatus): String = when (value) {
    BrinkSmartStatus.Any -> "Any status"; BrinkSmartStatus.Unfinished -> "Unfinished episodes"; BrinkSmartStatus.Unplayed -> "Unplayed"
    BrinkSmartStatus.InProgress -> "In progress"; BrinkSmartStatus.Completed -> "Played"
}
internal fun smartDownloadLabel(value: BrinkSmartDownload): String = when (value) {
    BrinkSmartDownload.Any -> "Any download status"; BrinkSmartDownload.Downloaded -> "Downloaded"
    BrinkSmartDownload.NotDownloaded -> "Not downloaded"
}
internal fun smartSortLabel(value: BrinkSmartSort): String = when (value) {
    BrinkSmartSort.Newest -> "Newest first"; BrinkSmartSort.Oldest -> "Oldest first"
    BrinkSmartSort.Shortest -> "Shortest first"; BrinkSmartSort.Longest -> "Longest first"
    BrinkSmartSort.TitleAscending -> "Title A–Z"; BrinkSmartSort.TitleDescending -> "Title Z–A"
}
