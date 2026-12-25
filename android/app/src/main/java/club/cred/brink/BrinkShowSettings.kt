@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

/** Unfollow asks first wherever it's offered: show page and Search's featured result. Like iPhone, it also offers to
 * clear this show's downloads and Up Next episodes, counted off the main thread from the small preview rows. */
@Composable
internal fun BrinkUnfollowDialog(show: Show, model: BrinkViewModel, dismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val leftovers by produceState<Pair<Set<String>, List<String>>?>(null, show.id) {
        val state = model.state.value
        val queued = state.queue.toSet()
        val downloaded = state.downloads.keys.asSequence().filter { it !in queued }.take(UNFOLLOW_SCAN_LIMIT).toList()
        val rows = model.readEpisodePreviews((state.queue.take(UNFOLLOW_SCAN_LIMIT) + downloaded))
            .filter { it.showId == show.id }.map { it.id }.toSet()
        value = state.queue.filterTo(LinkedHashSet()) { it in rows && it != state.current?.id } to
            state.downloads.keys.filter { it in rows && it != state.current?.id }.take(100)
    }
    val (queued, downloads) = leftovers ?: (emptySet<String>() to emptyList())
    fun unfollow() {
        dismiss(); feedback(BrinkHaptic.Confirm)
        if (show.id in model.state.value.followed) { model.follow(show.id); model.message(R.string.brink_msg_unfollowed_ca1081, show.title) }
    }
    BrinkAlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.brink_ui_unfollow_805c0b, show.title)) },
        text = { Text(stringResource(R.string.brink_ui_it_leaves_your_library_and_inbox_episode_9d5fc3)) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (queued.isNotEmpty() || downloads.isNotEmpty()) {
                    val resources = androidx.compose.ui.platform.LocalResources.current
                    val parts = listOfNotNull(
                        downloads.size.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.brink_p15_unfollow_downloads, it, it) },
                        queued.size.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.brink_p15_unfollow_up_next, it, it) })
                    TextButton(onClick = {
                        dismiss(); feedback(BrinkHaptic.Confirm)
                        model.unfollowAndClean(show.id, queued, downloads)
                        model.message(R.string.brink_msg_unfollowed_ca1081, show.title)
                    }, shapes = ButtonDefaults.shapes()) {
                        Text(if (parts.size == 2) stringResource(R.string.brink_p15_unfollow_and_remove_both, parts[0], parts[1])
                            else stringResource(R.string.brink_p15_unfollow_and_remove, parts[0]),
                            textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
                TextButton(onClick = ::unfollow, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_unfollow_e3a6fe)) }
            }
        },
        dismissButton = { TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

/** Bounds the preview reads behind the unfollow counts on a very large library. */
private const val UNFOLLOW_SCAN_LIMIT = 1_000

/** The show owns these preferences; opening another show never changes their identity. */
@Composable
internal fun BrinkShowHeaderActions(show: Show, state: BrinkState, model: BrinkViewModel, alignStart: Boolean = false) {
    if (show.id == "local-files") return
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val feedback = LocalBrinkFeedback.current
    val preferences = state.showPreferences[show.id] ?: BrinkShowPreferences()
    val followed = show.id in state.followed
    var settings by rememberSaveable(show.id) { mutableStateOf(false) }
    val sheetSnackbar = if (settings) remember(show.id) { SnackbarHostState() } else null
    val sheetScope = if (sheetSnackbar != null) rememberCoroutineScope() else null
    fun alertsPermitted() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    // Alerts are on by default, but Android can still refuse them: the bell reads on only when they can arrive.
    var permitted by remember { mutableStateOf(alertsPermitted()) }
    val alerts = preferences.notifications && permitted
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        if (granted && show.id in model.state.value.followed) model.updateShowPreferences(show.id) { it.copy(notifications = true) }
        else if (!granted) {
            val message = resources.getString(R.string.brink_ui_allow_notifications_in_android_settings_cc6c18)
            if (sheetSnackbar != null && sheetScope != null) sheetScope.launch { sheetSnackbar.showSnackbar(message) }
            else model.message(message)
        }
    }
    // Following a show turns its alerts on, so that is when Android is asked. A refusal here stays quiet.
    val followPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    val notifications: (Boolean) -> Unit = { enabled ->
        permitted = alertsPermitted()
        if (Build.VERSION.SDK_INT >= 33 && enabled && !permitted) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else model.updateShowPreferences(show.id) { it.copy(notifications = enabled) }
    }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    // Follow shares its entry slot with the connected group after subscription.
    val transition = updateTransition(followed, label = "Show follow controls")
    val progress by transition.animateFloat({ MaterialTheme.motionScheme.defaultSpatialSpec<Float>() }, label = "Follow morph") { if (it) 1f else 0f }
    val p = progress.coerceIn(0f, 1f)
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    val unit = (FollowGroupWidth - gap * 3) / 4
    // Unfollowing was one silent tap on the check mark, and it drops the show's place in a custom Library order.
    var confirmUnfollow by rememberSaveable(show.id) { mutableStateOf(false) }
    val toggleFollow = { if (followed) { feedback(BrinkHaptic.Press); confirmUnfollow = true } else {
        feedback(BrinkHaptic.Confirm); model.follow(show.id)
        // iPhone 12-12: following says whether new-episode alerts will arrive.
        model.message(BrinkNotice.text(R.string.brink_p12_following_status, resources.getString(when {
            !preferences.notifications -> R.string.brink_p12_alerts_off
            !alertsPermitted() -> R.string.brink_p12_alerts_allow
            else -> R.string.brink_p12_alerts_on
        })).withAction(R.string.brink_p15_show_manage) { settings = true })
        if (Build.VERSION.SDK_INT >= 33 && !alertsPermitted()) followPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    } }
    if (confirmUnfollow) BrinkUnfollowDialog(show, model) { confirmUnfollow = false }
    val composeFollowed = transition.currentState || transition.targetState
    val followedActions = listOf(
        BrinkIconAction(if (alerts) BrinkSymbols.NotificationsActive else BrinkSymbols.NotificationsNone,
            stringResource(if (alerts) R.string.brink_ui_turn_off_episode_alerts_e87a78 else R.string.brink_ui_turn_on_episode_alerts_0f0836),
            checked = alerts) { feedback(BrinkHaptic.Selection); notifications(!alerts) },
        BrinkIconAction(BrinkSymbols.Settings, stringResource(R.string.brink_podcast_settings_title)) { feedback(BrinkHaptic.Press); settings = true },
        BrinkIconAction(if (preferences.priority) BrinkSymbols.Star else BrinkSymbols.StarBorder,
            stringResource(if (preferences.priority) R.string.brink_ui_remove_priority_156793 else R.string.brink_ui_make_this_a_priority_show_1fa9b3),
            checked = preferences.priority) { feedback(BrinkHaptic.Selection); model.toggleShowPriority(show.id) })
    // Only the reveal needs custom widths. Once settled, let Material redistribute presses across the four slots.
    Box(Modifier.fillMaxWidth(), contentAlignment = if (alignStart) Alignment.CenterStart else Alignment.Center) {
        if (followed && transition.currentState && !transition.isRunning) {
            BrinkIconActionGroup(listOf(BrinkIconAction(BrinkSymbols.Check,
                stringResource(R.string.brink_ui_following_unfollow_def2df, show.title), onClick = toggleFollow)) + followedActions)
        } else Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = toggleFollow,
                modifier = Modifier.width(lerp(144.dp, unit, p)).fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = BrinkSpacing.space150),
                shapes = if (composeFollowed) ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape) else ButtonDefaults.shapes()) {
                Crossfade(followed, animationSpec = effects, label = "Follow icon") { isFollowed ->
                    Icon(if (isFollowed) BrinkSymbols.Check else BrinkSymbols.Add,
                        if (isFollowed) stringResource(R.string.brink_ui_following_unfollow_def2df, show.title) else null)
                }
                AnimatedVisibility(!followed, enter = fadeIn(effects) + expandHorizontally(spatial, Alignment.Start),
                    exit = fadeOut(effects) + shrinkHorizontally(spatial, Alignment.Start)) {
                    Row { Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_follow_641d1e), maxLines = 1, softWrap = false) }
                }
            }
            if (composeFollowed) followedActions.forEachIndexed { index, action ->
                val last = index == followedActions.lastIndex
                // Later buttons arrive slightly after earlier ones so the row fills in left to right.
                val reveal = ((p - index * .12f) / (1f - followedActions.lastIndex * .12f)).coerceIn(0f, 1f)
                FollowMorphSlot(width = (unit + gap) * p, gap = gap * p, alpha = reveal) {
                    val shape = if (last) ButtonGroupDefaults.connectedTrailingButtonShape else MaterialTheme.shapes.small
                    val pressedShape = if (last) ButtonGroupDefaults.connectedTrailingButtonPressShape else MaterialTheme.shapes.small
                    val checked = action.checked
                    // Alerts and priority are on/off: M3E icon toggles fill with the page ink while on.
                    if (checked != null) FilledTonalIconToggleButton(checked = checked, onCheckedChange = { action.onClick() },
                        enabled = action.enabled,
                        shapes = IconButtonDefaults.toggleableShapes(shape = shape, pressedShape = pressedShape,
                            checkedShape = if (last) pressedShape else MaterialTheme.shapes.medium),
                        // Unchecked defaults to onSurfaceVariant ink, which turns white on dark artwork pages; match the plain tonal buttons.
                        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            checkedContainerColor = MaterialTheme.colorScheme.onSurface,
                            checkedContentColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxSize()) {
                        Icon(action.icon, brinkUiLabel(action.label))
                    }
                    else FilledTonalIconButton(onClick = action.onClick, enabled = action.enabled,
                        shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape),
                        modifier = Modifier.fillMaxSize()) {
                        Icon(action.icon, brinkUiLabel(action.label))
                    }
                }
            }

        }
    }
    if (sheetSnackbar != null) BrinkShowSettingsSheet(show, state.downloadAutomation, preferences, state.playbackSettings, state.showRetention[show.id] ?: BrinkRetentionOverrides(), model, alerts, notifications,
        enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed,
        displayVersion = state.showDisplayVersion, autoQueueVersion = state.autoQueueVersion, followed = show.id in state.followed,
        defaultDailyLimit = state.librarySettings.inbox.dailyReleaseLimit,
        smartPlaylists = state.smartPlaylists, followedShows = state.followed, snackbar = sheetSnackbar) { settings = false }
}

/** Show Settings opened from outside the show page (the player's More sheet), with the same alert permission flow. */
@Composable
internal fun BrinkShowSettingsHost(show: Show, state: BrinkState, model: BrinkViewModel, startPage: PodcastSettingsPage? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val preferences = state.showPreferences[show.id] ?: BrinkShowPreferences()
    val snackbar = remember(show.id) { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun alertsPermitted() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var permitted by remember { mutableStateOf(alertsPermitted()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        if (granted && show.id in model.state.value.followed) model.updateShowPreferences(show.id) { it.copy(notifications = true) }
        else if (!granted) scope.launch { snackbar.showSnackbar(resources.getString(R.string.brink_ui_allow_notifications_in_android_settings_cc6c18)) }
    }
    val notifications: (Boolean) -> Unit = { enabled ->
        permitted = alertsPermitted()
        if (Build.VERSION.SDK_INT >= 33 && enabled && !permitted) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else model.updateShowPreferences(show.id) { it.copy(notifications = enabled) }
    }
    BrinkShowSettingsSheet(show, state.downloadAutomation, preferences, state.playbackSettings, state.showRetention[show.id] ?: BrinkRetentionOverrides(), model,
        preferences.notifications && permitted, notifications,
        enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed,
        displayVersion = state.showDisplayVersion, autoQueueVersion = state.autoQueueVersion, followed = show.id in state.followed,
        defaultDailyLimit = state.librarySettings.inbox.dailyReleaseLimit,
        smartPlaylists = state.smartPlaylists, followedShows = state.followed, snackbar = snackbar, startPage = startPage, onDismiss = onDismiss)
}

/** Matches BrinkIconActionGroup's four-button width so following never changes the row's footprint. */
private val FollowGroupWidth = (4 * 56).dp

/** A connected-group slot whose width, leading gap and opacity are driven by the follow morph. */
@Composable
private fun FollowMorphSlot(width: Dp, gap: Dp, alpha: Float, content: @Composable () -> Unit) {
    Box(Modifier.width(width).fillMaxHeight().clipToBounds().padding(start = gap).alpha(alpha), contentAlignment = Alignment.CenterStart) { content() }
}

internal enum class PodcastSettingsPage(val title: Int, val summary: Int, val icon: ImageVector) {
    Playback(R.string.brink_ui_playback_2db1db, R.string.brink_podcast_settings_playback_summary, BrinkSymbols.Tune),
    Alarm(R.string.brink_alarm, R.string.brink_alarm_help, BrinkSymbols.Schedule),
    Downloads(R.string.brink_ui_downloads_d5fdc1, R.string.brink_podcast_settings_downloads_summary, BrinkSymbols.Download),
    Archive(R.string.brink_ui_auto_archive_eca6b8, R.string.brink_podcast_settings_archive_summary, BrinkSymbols.Archive),
    EpisodeList(R.string.brink_podcast_settings_episode_list, R.string.brink_podcast_settings_display_summary, BrinkSymbols.ViewList),
    Queue(R.string.brink_ui_up_next_f9730e, R.string.brink_podcast_settings_queue_summary, BrinkSymbols.PlaylistAdd),
    Playlists(R.string.brink_ui_smart_playlists_0acc0e, R.string.brink_podcast_settings_playlists_summary, BrinkSymbols.Playlists),
}

@Composable
private fun BrinkShowSettingsSheet(
    show: Show,
    automation: BrinkDownloadAutomationSettings,
    preferences: BrinkShowPreferences,
    global: BrinkPlaybackSettings,
    retention: BrinkRetentionOverrides,
    model: BrinkViewModel,
    alerts: Boolean,
    notifications: (Boolean) -> Unit,
    enabled: Boolean,
    displayVersion: Long,
    autoQueueVersion: Long,
    followed: Boolean,
    defaultDailyLimit: BrinkInboxDailyLimit,
    smartPlaylists: List<BrinkSmartPlaylist>,
    followedShows: Set<String>,
    snackbar: SnackbarHostState,
    startPage: PodcastSettingsPage? = null,
    onDismiss: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val pinScope = rememberCoroutineScope()
    var pinning by remember { mutableStateOf(false) }
    var page by rememberSaveable(show.id) { mutableStateOf(startPage) }
    val overviewState = rememberLazyListState()
    val selected = page
    val listState = if (selected == null) overviewState else key(selected) { rememberLazyListState() }
    fun update(transform: (BrinkShowPreferences) -> BrinkShowPreferences) {
        model.updateShowPreferences(show.id, transform)
    }
    val back = {
        feedback(BrinkHaptic.Press)
        page = null
    }

    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        CompositionLocalProvider(LocalBrinkSettingsAccents provides true) {
            BrinkPlaybackModalSheet(
                stringResource(selected?.title ?: R.string.brink_podcast_settings_title),
                onDismiss,
                headerIcon = selected?.icon ?: BrinkSymbols.Settings,
                itemSpacing = if (selected == PodcastSettingsPage.Playlists) BrinkSpacing.space50 else BrinkSpacing.space200,
                listState = listState,
                onBack = back.takeIf { selected != null },
                fullHeight = selected != null,
                floatingActions = if (selected == null) ({ dismiss ->
                    Button(
                        onClick = { feedback(BrinkHaptic.Press); dismiss() },
                        modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().heightIn(min = 56.dp),
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.brink_ui_done_11a676)) }
                }) else null,
                snackbar = snackbar,
            ) {
                when (selected) {
                    null -> {
                        item("podcast") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space50),
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Cover(show.artwork, artworkUrl = show.artworkUrl, size = 52.dp, cornerRadius = 16.dp,
                                    showPlaceholder = true)
                                Text(
                                    show.title, style = MaterialTheme.typography.titleLargeEmphasized,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        item("alerts") {
                            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                                BrinkSettingsSwitch(
                                    stringResource(R.string.brink_podcast_settings_alerts), "",
                                    alerts, enabled, leading = { BrinkSettingsGlyph(BrinkSymbols.NotificationsActive, MaterialShapes.Gem, 2) },
                                    change = notifications,
                                )
                            }
                        }
                        item("pages") {
                            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                                PodcastSettingsPage.entries.forEach { destination ->
                                    if (destination == PodcastSettingsPage.Alarm && BrinkYouTubeFeedUrl.isFeedUrl(show.feedUrl)) return@forEach
                                    if (destination != PodcastSettingsPage.Playlists || smartPlaylists.isNotEmpty()) {
                                        BrinkPodcastSettingsPageRow(destination) {
                                            feedback(BrinkHaptic.Press)
                                            page = destination
                                        }
                                    }
                                }
                            }
                        }
                        item("inbox") {
                            BrinkSettingsSection(stringResource(R.string.brink_nav_inbox), bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.Inbox) {
                                BrinkInboxDailyLimitChoice(preferences.inboxDailyReleaseLimit, defaultDailyLimit, enabled) { limit ->
                                    update { it.copy(inboxDailyReleaseLimit = limit) }
                                }
                            }
                        }
                        item("home") {
                            BrinkSettingsSection(stringResource(R.string.brink_ui_home_3a7869), bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.Dashboard) {
                                BrinkSettingsSwitch(
                                    stringResource(R.string.brink_podcast_settings_priority),
                                    stringResource(R.string.brink_ui_prefer_this_podcast_in_the_home_carousel_a31f5a),
                                    preferences.priority, enabled,
                                ) { priority -> update { it.copy(priority = priority) } }
                                BrinkSettingsAction(
                                    stringResource(R.string.brink_podcast_settings_pin),
                                    stringResource(R.string.brink_podcast_settings_pin_summary),
                                    BrinkSymbols.AddToHomeScreen, enabled && !pinning,
                                ) {
                                    pinning = true
                                    pinScope.launch {
                                        val accepted = BrinkLauncherShortcuts.requestShowPin(context, show)
                                        pinning = false
                                        val message = resources.getString(if (accepted) R.string.brink_ui_confirm_the_podcast_shortcut_on_your_hom_c41941
                                        else R.string.brink_ui_your_launcher_couldn_t_add_this_shortcut_40e98f)
                                        snackbar.showSnackbar(message)
                                    }
                                }
                            }
                        }
                    }
                    PodcastSettingsPage.Alarm -> item("podcast-alarm") {
                        BrinkShowAlarmPage(show, model, enabled)
                    }
                    PodcastSettingsPage.Playback -> {
                        brinkPodcastPlaybackSections(preferences, global, enabled, ::update)
                        // iPhone shows the app-wide ad skip here too, labelled as covering every podcast.
                        item("smart-skip") {
                            val paywall = LocalBrinkPlusPaywall.current
                            BrinkSettingsSection(stringResource(R.string.brink_p15_show_smart_skip), bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.SkipNext) {
                                BrinkSettingsSwitch(stringResource(R.string.brink_p15_show_skip_ads_all),
                                    stringResource(R.string.brink_publisher_ad_auto_help), global.skipPublisherAds, enabled,
                                ) { value -> if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.AdSkipping))
                                    model.updatePlaybackSettings { it.copy(skipPublisherAds = value) } }
                            }
                        }
                    }
                    PodcastSettingsPage.Downloads -> item {
                        BrinkSettingsSection(
                            stringResource(R.string.brink_ui_auto_download_7bfee2),
                            stringResource(R.string.brink_ui_save_new_releases_automatically_existing_episodes__24cb2f),
                            bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.Download,
                        ) {
                            // With automatic downloads off app-wide, this switch did nothing and didn't say why.
                            BrinkSettingsSwitch(
                                stringResource(R.string.brink_ui_download_new_episodes_648c76),
                                if (automation.enabled) stringResource(R.string.brink_ui_uses_your_automatic_download_network_and_battery_s_97f06c)
                                else stringResource(R.string.brink_ui_automatic_downloads_are_off_in_settings_b9f625),
                                // With All followed shows on, a show downloads without its own switch, so read the effective state.
                                BrinkAutoDownloadShows.isActive(show.id, followedShows, preferences,
                                    automation, BrinkAutoDownloadPlus.allowed()) || (!followed && preferences.autoDownload),
                                enabled,
                            // A show's own switch is free on iPhone; only All followed shows and playlist downloads are Brink+.
                            ) { download -> model.setShowAutoDownload(show.id, download, BrinkAutoDownloadPlus.allowed()) }
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_ui_episode_limit_a8e22c), preferences.autoDownloadLimit,
                                listOf<Int?>(null, 1, 2, 3, 5, 10),
                                { if (it == null) resources.getString(R.string.brink_ui_use_app_default_b42026) else resources.getQuantityString(R.plurals.brink_queue_episodes, it, it) }, enabled,
                            ) { limit -> update { it.copy(autoDownloadLimit = limit) } }
                            BrinkSettingsSwitch(
                                stringResource(R.string.brink_p15_show_remove_after_finish),
                                stringResource(R.string.brink_p15_show_remove_after_finish_help),
                                preferences.removeDownloadAfterFinish, enabled,
                            ) { remove -> update { it.copy(removeDownloadAfterFinish = remove) } }
                        }
                    }
                    PodcastSettingsPage.Archive -> item {
                        BrinkSettingsSection(
                            stringResource(R.string.brink_podcast_settings_archive_rules),
                            stringResource(R.string.brink_ui_use_app_defaults_or_choose_rules_for_this_show_7bd5d7),
                            bottomSpacing = BrinkSpacing.space0, icon = BrinkSymbols.Archive,
                        ) {
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_ui_archive_played_episodes_1f3ea4), retention.played,
                                listOf<BrinkArchivePlayed?>(null) + BrinkArchivePlayed.entries,
                                { it?.let(::brinkPlayedRetentionLabel) ?: resources.getString(R.string.brink_ui_use_app_default_b42026) }, enabled,
                            ) { played -> model.updateShowRetention(show.id) { it.copy(played = played) } }
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_ui_archive_inactive_episodes_0140ff), retention.inactive,
                                listOf<BrinkArchiveInactive?>(null) + BrinkArchiveInactive.entries,
                                { it?.let(::brinkInactiveRetentionLabel) ?: resources.getString(R.string.brink_ui_use_app_default_b42026) }, enabled,
                            ) { inactive -> model.updateShowRetention(show.id) { it.copy(inactive = inactive) } }
                            val unfinishedLabel: (Boolean?) -> String = { value ->
                                when (value) {
                                    null -> resources.getString(R.string.brink_ui_use_app_default_b42026)
                                    true -> resources.getString(R.string.brink_archive_option_on)
                                    false -> resources.getString(R.string.brink_archive_option_off)
                                }
                            }
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_archive_unfinished_on_switch_title), retention.unfinishedOnSwitch,
                                listOf<Boolean?>(null, true, false), unfinishedLabel, enabled,
                            ) { value -> model.updateShowRetention(show.id) { it.copy(unfinishedOnSwitch = value) } }
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_archive_unfinished_24h_title), retention.unfinishedAfter24Hours,
                                listOf<Boolean?>(null, true, false), unfinishedLabel, enabled,
                            ) { value -> model.updateShowRetention(show.id) { it.copy(unfinishedAfter24Hours = value) } }
                            BrinkSettingsChoice(
                                stringResource(R.string.brink_ui_keep_latest_episodes_b7ae15), retention.episodeLimit,
                                listOf(0, 1, 2, 5, 10),
                                { if (it == 0) resources.getString(R.string.brink_ui_no_limit_10850b) else resources.getQuantityString(R.plurals.brink_queue_episodes, it, it) }, enabled,
                            ) { limit -> model.updateShowRetention(show.id) { it.copy(episodeLimit = limit) } }
                        }
                        Text(
                            stringResource(R.string.brink_podcast_settings_archive_help),
                            modifier = Modifier.padding(top = BrinkSpacing.space100, start = BrinkSpacing.space50, end = BrinkSpacing.space50),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    PodcastSettingsPage.EpisodeList -> item {
                        BrinkShowDisplaySettingsSection(model, displayVersion, enabled, show.id, preferences.sortOrder)
                    }
                    PodcastSettingsPage.Queue -> item {
                        BrinkShowAutoQueueSettingsSection(show.id, model, autoQueueVersion, enabled && followed)
                    }
                    PodcastSettingsPage.Playlists -> items(smartPlaylists, key = { it.id }) { playlist ->
                        val membership = BrinkSmartPlaylistMembership.of(playlist.rules, show.id)
                        val matchesGenre = BrinkPlaylistGenres.matches(show, playlist.rules.genres)
                        Surface(shape = MaterialTheme.shapes.large) {
                            BrinkSettingsSwitch(
                                playlist.name,
                                when {
                                    !matchesGenre -> stringResource(R.string.brink_composer_show_genre_excluded)
                                    membership == BrinkSmartPlaylistMembership.Folder -> stringResource(R.string.brink_ui_uses_a_folder_edit_the_playlist_to_chang_7e479d)
                                    membership == BrinkSmartPlaylistMembership.AllShows && playlist.rules.genres.isEmpty() ->
                                        stringResource(R.string.brink_ui_includes_all_followed_shows_68f786)
                                    else -> ""
                                },
                                matchesGenre && membership.included, enabled && matchesGenre && membership != BrinkSmartPlaylistMembership.Folder,
                                literal = true,
                            ) { include ->
                                model.saveSmartPlaylist(playlist.id, playlist.name,
                                    BrinkSmartPlaylistMembership.toggle(playlist.rules, show.id, include, followedShows))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkPodcastSettingsPageRow(page: PodcastSettingsPage, onClick: () -> Unit) {
    val (fill, ink) = brinkPastelPair(if (page == PodcastSettingsPage.Alarm) 4 else page.ordinal)
    val shape = when (page) {
        PodcastSettingsPage.Playback -> MaterialShapes.Cookie4Sided
        PodcastSettingsPage.Alarm -> MaterialShapes.Sunny
        PodcastSettingsPage.Downloads -> MaterialShapes.Square
        PodcastSettingsPage.Archive -> MaterialShapes.Gem
        PodcastSettingsPage.EpisodeList -> MaterialShapes.Circle
        PodcastSettingsPage.Queue -> MaterialShapes.Cookie6Sided
        PodcastSettingsPage.Playlists -> MaterialShapes.Clover4Leaf
    }
    ListItem(
        content = { Text(stringResource(page.title), style = MaterialTheme.typography.titleMediumEmphasized) },
        supportingContent = { Text(stringResource(page.summary)) },
        leadingContent = { BrinkShapedIcon(page.icon, shape, fill, ink, size = 40.dp) },
        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
        onClick = onClick,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
