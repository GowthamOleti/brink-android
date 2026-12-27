@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.activity.compose.ReportDrawnWhen

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.cred.brink.thirdparty.PocketMiniPlayer

@Composable
internal fun BrinkApp(model: BrinkViewModel, launchRequest: BrinkShortcutRequest? = null, pictureInPicture: Boolean = false,
    onLaunchConsumed: (String) -> Unit = {}) {
    BrinkGoogleAuthorizationHost()
    if (!pictureInPicture) BrinkShakeToSendFeedback(model::sendFeedback)
    val liveState by model.state.collectAsStateWithLifecycle()
    // Bulk work (archiving even one episode) disables row actions everywhere. A short one dimmed every visible
    // button and undimmed it a moment later; the UI shows it only once it has run for a beat. Model actions still
    // refuse to start during bulk work, so an early tap is ignored rather than racing it.
    val bulkShown = rememberBrinkSettledBulkWork(liveState.bulkWorking)
    val state = remember(liveState, bulkShown) {
        if (liveState.bulkWorking == bulkShown) liveState else liveState.copy(bulkWorking = bulkShown)
    }
    // Collected here but only read by leaves through LocalBrinkPlaybackPosition, so ticks skip the root.
    val playbackPosition = model.playbackPosition.collectAsStateWithLifecycle()
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val extraState by extras.state.collectAsStateWithLifecycle()
    ReportDrawnWhen { extraState.loaded && (!extraState.onboardingComplete || state.loaded) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(model::exportBackup) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importDocument) }
    val pickOpml: () -> Unit = { import.launch(arrayOf("text/xml", "application/xml", "text/x-opml", "application/octet-stream")) }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importAudio) }
    val mainUi = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // One Brink+ paywall for the whole app: locked features, Settings and Profile all open it here, above the player.
    var plusPaywallOpen by rememberSaveable { mutableStateOf(false) }
    var plusPaywallFeature by rememberSaveable { mutableStateOf<BrinkPlusFeature?>(null) }
    val openPlusPaywall: (BrinkPlusFeature?) -> Unit = remember {
        { feature -> if (brinkPlayPaywall != null) { plusPaywallFeature = feature; plusPaywallOpen = true } }
    }
    brinkPlusAccessMonitor?.invoke()
    BrinkTheme(state, playbackPosition) {
        // Keep the episode visible if its video track ends or is disabled while the window is pinned.
        if (pictureInPicture) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                if (!state.playbackSettings.videoAsAudio && state.videoWidth > 0 && state.videoHeight > 0) {
                    BrinkVideoSurface(state, model)
                } else {
                    val current = state.current
                    Cover(current?.artwork ?: R.drawable.brink_podcast_placeholder,
                        size = minOf(maxWidth, maxHeight), cornerRadius = 0.dp,
                        artworkUrl = current?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Player) }.orEmpty())
                }
            }
            return@BrinkTheme
        }
        CompositionLocalProvider(LocalBrinkPlusPaywall provides openPlusPaywall) {
        mainUi.SaveableStateProvider("main") {
        state.current?.let { episode ->
            BrinkPlayerChapterLoader(episode, model)
            LaunchedEffect(episode.id, episode.chaptersUrl) {
                BrinkConnectivity.networkRestored.collect { model.ensureChapters(episode, reconnected = true) }
            }
        }
        val chapterArtwork = rememberPlayerChapterArtworkUrl(state.current, state)
        val playbackPalette = state.current?.let {
            rememberStripPalette(it.artwork, chapterArtwork ?: brinkEpisodeArtwork(it, BrinkArtworkSurface.Player), cacheOnly = true, holdKey = it.id)
        }
        val playbackColors = playbackPalette?.colors
        BrinkRestoreConfirmation(state, model)
        BrinkAppleImportAfterSignIn(state, model)
        val haptic = LocalBrinkHaptic.current
        var backup by rememberSaveable { mutableStateOf(false) }
        if (!extraState.loaded) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    if (extraState.error == null) BrinkStartupSkeleton("tab:0", usePageInsets = false)
                    else Column(Modifier.padding(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                        Text(stringResource(extraState.error!!))
                        OutlinedButton(enabled = state.loaded, onClick = { import.launch(arrayOf("application/json", "application/octet-stream")) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_restore_a_library_backup_727877)) }
                    }
                }
            }
            return@SaveableStateProvider
        }
        if (!extraState.onboardingComplete) {
            BrinkSafeFoldPane { OnboardingScreen(model, state) }
            return@SaveableStateProvider
        }
        val homeBackdrop = if (rememberBrinkDeviceProfile().decorativeEffects) rememberBrinkHomeBackdropState() else null
        val backdropBlur = rememberBrinkBackdropBlurState()
        val posterLaunch = remember { BrinkPosterLaunch() }
        CompositionLocalProvider(LocalBrinkPosterLaunch provides posterLaunch, LocalBrinkHomeBackdrop provides homeBackdrop, LocalBrinkBackdropBlur provides backdropBlur) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var chartGenre by rememberSaveable { mutableStateOf<Int?>(null) }
        var browsingNetworks by rememberSaveable { mutableStateOf(false) }
        var networkId by rememberSaveable { mutableStateOf<String?>(null) }
        var searchReturnTab by rememberSaveable { mutableIntStateOf(0) }
        var desktopSearchRequest by remember { mutableStateOf<Any?>(null) }
        var showId by rememberSaveable { mutableStateOf<String?>(null) }
        var episodeId by rememberSaveable { mutableStateOf<String?>(null) }
        var episodeVisit by rememberSaveable { mutableStateOf("") }
        var episodeHandoffPosition by rememberSaveable { mutableStateOf<Long?>(null) }
        var collection by rememberSaveable { mutableStateOf<String?>(null) }
        // Bumped by each fresh open of a collection, so it starts at its list instead of the playlist last left open.
        var collectionOpening by rememberSaveable { mutableIntStateOf(0) }
        var playlistsOpening by rememberSaveable { mutableIntStateOf(0) }
        fun enterCollection(name: String) { if (collection != name) collectionOpening++; collection = name }
        var collectionFromProfile by rememberSaveable { mutableStateOf(false) }
        var settingsCategory by rememberSaveable { mutableStateOf<String?>(null) }
        var settings by rememberSaveable { mutableStateOf(false) }
        var scheduleOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var scheduleOpening by rememberSaveable { mutableIntStateOf(0) }
        var profileScheduleShow by rememberSaveable { mutableStateOf<String?>(null) }
        var profile by rememberSaveable { mutableStateOf(false) }
        var profileOpening by rememberSaveable { mutableIntStateOf(0) }
        var profileAccountOpening by rememberSaveable { mutableIntStateOf(0) }
        var player by rememberSaveable { mutableStateOf(false) }
        // The episode page is its own window, so opening its show closes it. Back from that show reopens it.
        var returnEpisodeId by rememberSaveable { mutableStateOf<String?>(null) }
        var returnShowId by rememberSaveable { mutableStateOf<String?>(null) }
        var returnUnderShowId by rememberSaveable { mutableStateOf<String?>(null) }
        fun recordEpisodeReturn(value: BrinkEpisodeReturn?) {
            returnEpisodeId = value?.episodeId; returnShowId = value?.showId; returnUnderShowId = value?.underShowId
        }
        // Read when called, not captured: pages keep the back() of the composition that built them.
        fun episodeReturn() = returnEpisodeId?.let { id -> returnShowId?.let { BrinkEpisodeReturn(id, it, returnUnderShowId) } }
        LaunchedEffect(showId) {
            val recorded = episodeReturn()
            if (BrinkBackPolicy.keep(recorded, showId) != recorded) recordEpisodeReturn(null)
            if (profileScheduleShow != showId) profileScheduleShow = null
        }
        val playerZoomAnchor = remember { BrinkPlayerZoomAnchor() }
        var zoomFromMiniPlayer by remember { mutableStateOf(false) }
        val pullSpring = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        val playerPull = remember(state.current?.id, pullSpring) {
            BrinkPlayerPull(pullSpring) { player = false; zoomFromMiniPlayer = false }
        }
        // The strip's cover entrance plays once per episode; rotation or a remount of the strip does not replay it.
        var stripRevealedEpisodeId by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(state.current?.id, state.connected) {
            if (state.connected && state.current == null) stripRevealedEpisodeId = null
        }
        // The player is drawn in this window over the page (see BrinkFullScreen inWindow): it owns the bars,
        // and the page underneath leaves the accessibility tree and keyboard focus while it is shown.
        val playerCovering = (player || playerPull.active) && state.current != null
        LaunchedEffect(Unit) { if (BrinkTab.primary.none { it.id == tab }) tab = BrinkTab.Search.id }
        // "Open Brink to": applied once per process start, and only while the app is still on its default page,
        // so a shortcut, a notification or a restored page wins.
        var launchTabApplied by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(state.loaded) {
            if (!state.loaded || launchTabApplied) return@LaunchedEffect
            launchTabApplied = true
            val wanted = state.librarySettings.launchTab
            if (tab == BrinkTab.Inbox.id && wanted != tab && showId == null && episodeId == null && collection == null &&
                !settings && !profile && !player) tab = wanted
        }
        val snackbar = remember { SnackbarHostState() }
        val show = state.shows.find { it.id == showId }
        val showArtworkTheme = show?.let { rememberEdgeArtworkTheme(it.artwork, it.artworkUrl, holdKey = it.id) }
        val showColors = showArtworkTheme?.colors
        var showToolbarScrolled by remember(showId) { mutableStateOf(false) }
        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
        val collectionRoute = collection?.let { "collection:$it" }
        val baseRoute = when {
            backup || state.loadFailed -> "backup"
            settings -> "settings"
            profile -> "profile"
            show != null -> "show:${show.id}"
            collectionRoute != null -> collectionRoute
            chartGenre != null -> "chart:$chartGenre"
            tab == BrinkTab.Search.id && networkId != null -> "network:$networkId"
            tab == BrinkTab.Search.id && browsingNetworks -> "networks"
            else -> "tab:$tab"
        }
        val expectedReleases = scheduleOrigin == baseRoute
        val route = if (expectedReleases) "schedule" else baseRoute
        val showingShow = route.startsWith("show:")
        val coverShows = !rememberBrinkDeviceProfile().constrained
        val pageUnderShow = collectionRoute ?: chartGenre?.let { "chart:$it" } ?: "tab:$tab"
        val overlayShow = route.takeIf { coverShows && showingShow && scheduleOrigin == null && pageUnderShow == "tab:0" }
        val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
        val activeHomeBackdrop = homeBackdrop?.takeIf { (route == "tab:0" || overlayShow != null) && state.loaded && !smallLibrary }
        // Settings › Appearance › Minimise tab bar on scroll (iPhone default on; existing Android phones keep it off).
        val minimiseTabBar = rememberBrinkExperience().value.minimiseTabBar
        val bottomChrome = rememberBrinkBottomChromeState(route,
            forceExpanded = !minimiseTabBar || state.restoring || state.pendingRestore != null)
        val backPreview = remember { BrinkPageBackPreview() }
        LaunchedEffect(route) {
            backPreview.retire(route)
            if (route.startsWith("show:")) model.openShow(route.removePrefix("show:")) else model.closeShowExcept()
        }
        fun showEpisode(id: String, visit: String = java.util.UUID.randomUUID().toString(), handoffPosition: Long? = null) {
            posterLaunch.source = posterLaunch.pending
            posterLaunch.pending = null
            episodeVisit = visit
            episodeHandoffPosition = handoffPosition
            episodeId = id
        }
        fun openEpisode(id: String) {
            model.cancelEpisodeResolution()
            showEpisode(id)
        }
        fun openDirectoryShow(id: String, directoryShow: Show?) {
            model.cancelEpisodeResolution()
            if (id == "__import_audio__") audio.launch(arrayOf("audio/*"))
            else model.openShow(id, directoryShow)?.let { showId = it }
        }
        fun openShow(id: String) = openDirectoryShow(id, null)
        fun openShowReturningToProfile(id: String) {
            openShow(id)
            if (profile && showId == id) {
                profileScheduleShow = id
                profile = false
            }
        }
        fun openSchedule(origin: String) {
            if (route != origin) return
            model.cancelEpisodeResolution()
            scheduleOpening++
            scheduleOrigin = origin
        }
        val releaseSchedule = rememberBrinkExpectedReleases(state, model, enabled = route == "tab:0" || expectedReleases)
        // Keep the calendar in the back stack while inspecting a show.
        LaunchedEffect(baseRoute) {
            if (!showingShow && baseRoute != scheduleOrigin) scheduleOrigin = null
        }
        val appResources = androidx.compose.ui.platform.LocalResources.current
        val widgetContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        LaunchedEffect(state.loaded, state.restoring, state.catalogVersion, state.followed, state.archived,
            state.completed, state.librarySettings.inbox) {
            BrinkHomeWidgets.refresh(widgetContext)
            BrinkRecentWidgets.refresh(widgetContext)
        }
        LaunchedEffect(launchRequest?.token, state.loaded, state.connected, state.restoring, state.loadFailed) {
            val request = launchRequest ?: return@LaunchedEffect
            model.cancelEpisodeResolution()
            if (!state.loaded || state.restoring) return@LaunchedEffect
            if ((request.target == BrinkShortcutTarget.Resume || request.target is BrinkShortcutTarget.WidgetPlay) && !state.connected) return@LaunchedEffect
            if (state.loadFailed) { backup = true; return@LaunchedEffect }
            chartGenre = null
            browsingNetworks = false
            networkId = null
            backup = false; settings = false; profile = false; showId = null; episodeId = null; collection = null; scheduleOrigin = null
            collectionFromProfile = false
            player = false; zoomFromMiniPlayer = false
            if (request.voiceQuery != null) { tab = 0; player = model.playFromVoiceSearch(request.voiceQuery) && state.playbackSettings.autoOpenPlayer }
            else when (val target = request.target) {
                BrinkShortcutTarget.Inbox -> tab = 0
                is BrinkShortcutTarget.WidgetPlay -> {
                    tab = 0
                    model.episodePreview(target.id)?.let { episode ->
                        val eligible = if (target.recent) state.history.any { it.episodeId == episode.id }
                        else episode.showId in state.followed && episode.id !in state.archived && episode.id !in state.completed
                        if (eligible) {
                            model.play(episode)
                        }
                    }
                }
                BrinkShortcutTarget.UpNext -> tab = 1
                BrinkShortcutTarget.Search -> { searchReturnTab = 0; tab = 3 }
                BrinkShortcutTarget.Downloads -> { tab = 2; enterCollection("Downloads") }
                BrinkShortcutTarget.Player -> { tab = 0; player = true }
                BrinkShortcutTarget.Resume -> { tab = 0; player = model.resumeFromShortcut() && state.playbackSettings.autoOpenPlayer }
                is BrinkShortcutTarget.Episode -> { tab = 2; showEpisode(target.episodeId, request.token, request.handoffPositionMs) }
                is BrinkShortcutTarget.Link -> { tab = 2; val visit = request.token
                    model.resolveLink(target.request, openShow = ::openShow) { id -> showEpisode(id, visit) } }
                BrinkShortcutTarget.Bookmarks -> { tab = 2; enterCollection("Bookmarks") }
                is BrinkShortcutTarget.Show -> {
                    tab = 2
                    if (state.shows.any { it.id == target.showId }) openShow(target.showId)
                    else snackbar.showSnackbar(appResources.getString(R.string.brink_ui_this_show_is_no_longer_in_your_library_1bde5a))
                }
            }
            onLaunchConsumed(request.token)
        }
        fun back() {
            val step = BrinkBackPolicy.step(model.openingEpisode, pageAboveShow = backup || settings || expectedReleases || profile, showId, episodeReturn())
            model.cancelEpisodeResolution()
            when (step) {
                // Back while a tapped search result is loading used to cancel it and leave Search for the Inbox.
                BrinkBackPolicy.Step.CancelEpisodeOpen -> return
                is BrinkBackPolicy.Step.ReturnToEpisode -> {
                    recordEpisodeReturn(null)
                    if (showId == profileScheduleShow) profile = true
                    showId = step.underShowId
                    showEpisode(step.episodeId)
                    return
                }
                BrinkBackPolicy.Step.PopPage -> Unit
            }
            when {
                backup -> backup = false
                settings -> settings = false
                expectedReleases -> scheduleOrigin = null
                profile -> profile = false
                showId != null -> {
                    profile = showId == profileScheduleShow
                    showId = null
                }
                collection != null -> {
                    collection = null
                    profile = collectionFromProfile
                    collectionFromProfile = false
                }
                chartGenre != null -> chartGenre = null
                tab == BrinkTab.Search.id && networkId != null -> networkId = null
                tab == BrinkTab.Search.id && browsingNetworks -> browsingNetworks = false
                tab == 3 -> tab = searchReturnTab
                else -> tab = 0
            }
        }
        val pageScope = rememberCoroutineScope()
        val backSettle = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        PredictiveBackHandler(!playerCovering && episodeId == null &&
            (backup || expectedReleases || profile || settings || showId != null || collection != null || chartGenre != null || tab != 0)) { events ->
            // Back during a pending episode open only cancels it, so the page does not preview leaving.
            val stay = model.openingEpisode
            val animate = !stay && (kotlin.coroutines.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
            try {
                events.collect { event ->
                    if (animate) {
                        val direction = if (event.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
                        backPreview.track(route, event.progress * direction)
                    }
                }
                if (!stay) backPreview.commit(route)
                back()
            } catch (cancelled: CancellationException) {
                pageScope.launch { backPreview.cancel(route, backSettle) }
                throw cancelled
            }
        }
        val noticeContext = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(state.notice) {
            state.notice?.let { notice -> snackbar.showNotice(notice, noticeContext); model.dismissNotice() }
        }
        LaunchedEffect(state.error) {
            state.error?.let { snackbar.showSnackbar(it); model.dismissError() }
        }
        val undoItem by model.undo.collectAsStateWithLifecycle()
        LaunchedEffect(undoItem) {
            val item = undoItem ?: return@LaunchedEffect
            val result = showUndoSnackbar(snackbar, noticeContext, appResources.getString(item.message), appResources.getString(R.string.brink_ui_undo_39fc72))
            model.finishUndo(item, result == SnackbarResult.ActionPerformed)
        }
        val inboxArchive by model.inboxArchive.collectAsStateWithLifecycle()
        LaunchedEffect(inboxArchive) {
            val receipt = inboxArchive ?: return@LaunchedEffect
            val message = if (receipt.ids.size == 1) appResources.getString(R.string.brink_msg_episode_archived_e0ad04)
                else appResources.getQuantityString(R.plurals.brink_msg_episodes_archived_5adcaf, receipt.ids.size, receipt.ids.size)
            val result = showUndoSnackbar(snackbar, noticeContext, message, appResources.getString(R.string.brink_ui_undo_39fc72))
            model.finishInboxArchive(receipt, result == SnackbarResult.ActionPerformed)
        }
        var miniMenu by rememberSaveable { mutableStateOf(false) }
        var confirmClear by rememberSaveable { mutableStateOf(false) }
        if (miniMenu && state.current != null) BrinkPlaybackModalSheet(state.current!!.title, { miniMenu = false }, headerIcon = BrinkSymbols.PlayCircleOutline) { dismiss ->
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_playback_2db1db)) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_go_to_show_7a36ae), state.current!!.showTitle, BrinkSymbols.Podcasts, literal = true) {
                    val showId = state.current!!.showId
                    dismiss()
                    openShow(showId)
                }
                BrinkSettingsAction(stringResource(R.string.brink_ui_mark_as_played_fcbed1), stringResource(R.string.brink_ui_finish_this_episode_and_play_the_next_one_in_up_ne_cbb84c), BrinkSymbols.CheckCircle,
                    state.connected && !state.restoring) { dismiss(); model.markCurrentPlayed() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_end_playback_021b5d), stringResource(R.string.brink_ui_stop_and_close_this_episode_up_next_stays_adb02b), BrinkSymbols.Stop,
                    state.connected && !state.restoring) { dismiss(); model.endPlayback() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_clear_up_next_c7598e), pluralStringResource(R.plurals.brink_ui_waiting_episodes_58d030, state.queue.size, state.queue.size), BrinkSymbols.ClearAll,
                    state.connected && !state.restoring && state.queue.isNotEmpty()) { dismiss(); confirmClear = true }
                BrinkSettingsAction(stringResource(R.string.brink_ui_open_up_next_560237), "", BrinkSymbols.UpNext, true) {
                    dismiss(); model.cancelEpisodeResolution(); tab = 1; showId = null; collection = null; settings = false; profile = false; backup = false }
            } }
        }
        state.streamWarning?.let { warning ->
            BrinkAlertDialog(onDismissRequest = model::dismissStreamWarning, title = { Text(stringResource(R.string.brink_ui_stream_on_mobile_data_ffaa83)) },
                text = { Text(stringResource(R.string.brink_label_isn_t_downloaded_streaming_uses_mobile_data, warning.episode.title)) },
                confirmButton = { TextButton(onClick = { model.confirmStreamWarning(warning) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_ui_stream_1eec30))
                } },
                dismissButton = { Row {
                    if (BrinkPublisherVideo.canDownload(warning.episode)) {
                        TextButton(onClick = { model.dismissStreamWarning(); model.download(warning.episode) }, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_ui_download_d6eafe))
                        }
                    }
                    TextButton(onClick = model::dismissStreamWarning, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
                } })
        }
        if (confirmClear) BrinkClearQueueDialog(state.queue.size, onConfirm = { confirmClear = false; model.clearQueue() }, onDismiss = { confirmClear = false })
        val playFrom: (Episode, BrinkAutoPlaySource) -> Unit = { episode, source ->
            model.cancelEpisodeResolution()
            model.play(episode, source = source)
            player = false
        }
        val play: (Episode) -> Unit = { playFrom(it, BrinkAutoPlaySource.None) }
        val screenView = androidx.compose.ui.platform.LocalView.current
        // Keep screen awake holds only while the full player is open and playing, as on iPhone.
        val fullPlayerOpen = player && state.current != null
        DisposableEffect(screenView, state.playing, state.playbackSettings.keepScreenAwake, fullPlayerOpen) {
            screenView.keepScreenOn = fullPlayerOpen && state.playing && state.playbackSettings.keepScreenAwake
            onDispose { screenView.keepScreenOn = false }
        }
        val selectedTab = if (profile || collection != null && collectionFromProfile) BrinkTab.Profile.id else tab
        val onSelectTab: (Int) -> Unit = { index ->
            model.cancelEpisodeResolution()
            haptic(false)
            scheduleOrigin = null
            val alreadyOnSearch = index == 3 && route == "tab:3"
            settings = false; backup = false
            if (index == BrinkTab.Profile.id) {
                if (collectionFromProfile) { showId = null; collection = null; collectionFromProfile = false }
                profile = true
            } else {
                chartGenre = null
                browsingNetworks = false
                networkId = null
                if (index == 3 && tab != 3) searchReturnTab = tab
                tab = index; showId = null; collection = null; profile = false; collectionFromProfile = false
                if (alreadyOnSearch) desktopSearchRequest = Any()
            }
        }
        val shortcutRouter = LocalBrinkDesktopShortcuts.current
        val shortcutHandler by rememberUpdatedState<(BrinkDesktopCommand) -> Boolean> { command ->
            if (!state.loaded || state.loadFailed || state.restoring || state.pendingRestore != null ||
                state.iphoneBackupPreparing || state.streamWarning != null || state.youtubePlayback != null ||
                episodeId != null || player || miniMenu || confirmClear || backup) {
                false
            } else {
                if (route != command.tab.route) onSelectTab(command.tab.id)
                if (command.focusSearch) desktopSearchRequest = Any()
                true
            }
        }
        DisposableEffect(shortcutRouter) {
            val handler: (BrinkDesktopCommand) -> Boolean = { shortcutHandler(it) }
            shortcutRouter?.route = handler
            onDispose { if (shortcutRouter != null && shortcutRouter.route === handler) shortcutRouter.route = null }
        }
        BrinkAdaptiveShell(selectedTab, onSelectTab, hideNavigation = route.startsWith("show:")) { layout ->
        val window = brinkWindowSizeDp()
        val book = layout.showBook
        val showControls = if (book == null) Modifier else Modifier.padding(start = (book.first + book.gap).dp)
        val stripEpisode = state.current?.takeIf {
            state.loaded && brinkUsesPlayerStrip(state.librarySettings.bottomPlayerStyle, layout.navigation,
                window.width, window.height, folded = LocalBrinkFoldingFeature.current != null,
                gestureNavigation = brinkHasGestureNavigation())
        }
        var stripCoversNavigation by remember(stripEpisode != null) { mutableStateOf(false) }
        // A show page has the whole screen with its own Back, on every width; only the mini player stays.
        val showNavigation = !route.startsWith("show:")
        val chromePlacement = if (layout.navigation == BrinkNavigation.Bottom) {
            rememberBrinkChromePlacement(showNavigation && bottomChrome.compact,
                inlinePlayer = state.current != null && stripEpisode == null)
        } else null
        // safeDrawing's top without the IME: reading safeDrawing here subscribed the whole shell to the
        // keyboard inset, so it recomposed on every frame of each keyboard show and hide.
        val safeTop = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        val topInset = (safeTop.calculateTopPadding() - layout.paneInsets.top.dp).coerceAtLeast(0.dp)
        val bottomInset = (WindowInsets.navigationBars.union(WindowInsets.displayCutout).asPaddingValues()
            .calculateBottomPadding() - layout.paneInsets.bottom.dp).coerceAtLeast(0.dp)
        val pageColor = MaterialTheme.colorScheme.background
        BrinkSystemBars(if (layout.navigation == BrinkNavigation.Bottom && showingShow) showColors!!.background else MaterialTheme.colorScheme.background,
            darkStatusIcons = when {
            layout.navigation != BrinkNavigation.Bottom || layout.paneInsets.top > 0f -> null
            activeHomeBackdrop != null && !showingShow -> activeHomeBackdrop.darkStatusIcons
            showingShow && !showToolbarScrolled -> BrinkArtworkTones.ink(showArtworkTheme!!.top) == Color.Black
            showingShow -> BrinkArtworkTones.ink(showColors!!.background) == Color.Black
            else -> null
        }, darkNavigationIcons = if (stripCoversNavigation) false else null, suspended = playerCovering)
        Box(Modifier.fillMaxSize()) {
        val showHomeBackdrop = activeHomeBackdrop != null && !state.librarySettings.inbox.carouselVisible
        if (showHomeBackdrop) {
            BrinkHomeBackdrop(activeHomeBackdrop, LocalBrinkDarkTheme.current, MaterialTheme.colorScheme.background, Modifier.fillMaxSize())
        }
        BrinkQueueDragHost(state, model, snackbar) {
        Scaffold(modifier = Modifier.fillMaxSize()
            .then(if (playerCovering) Modifier.clearAndSetSemantics { } else Modifier)
            .focusProperties { onEnter = { if (playerCovering) cancelFocusChange() } }.focusGroup()
            .nestedScroll(bottomChrome.nestedScrollConnection),
            containerColor = if (showHomeBackdrop) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = {
                if (!state.loaded) {
                    TopAppBar(
                        modifier = Modifier.background(Brush.verticalGradient(listOf(
                            MaterialTheme.colorScheme.background.copy(alpha = .85f),
                            MaterialTheme.colorScheme.background.copy(alpha = .65f),
                        ))),
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                        title = {
                            val title = when {
                                route == "backup" -> brinkUiLabel("Library Backup")
                                collection != null -> brinkUiLabel(collection.orEmpty())
                                tab == 1 -> brinkUiLabel("Up Next")
                                tab == BrinkTab.Playlists.id -> stringResource(R.string.brink_ui_playlists_dcd0a4)
                                tab == 2 -> brinkUiLabel("Library")
                                tab == 3 -> brinkUiLabel("Search")
                                else -> stringResource(R.string.brink_nav_inbox)
                            }
                            Text(title, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        navigationIcon = {
                            if (route == "backup" || collection != null) {
                                ActionIcon(BrinkSymbols.ArrowBack, stringResource(R.string.brink_ui_back_76900f)) { back() }
                            }
                        },
                        actions = {
                            if (state.loadFailed && launchRequest?.target is BrinkShortcutTarget.Episode) {
                                TextButton(onClick = { onLaunchConsumed(launchRequest.token) }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.brink_ui_cancel_episode_43d785))
                                }
                            }
                        },
                    )
                }
            },
            snackbarHost = { BrinkSnackbarHost(snackbar, showControls) },
            bottomBar = { CompositionLocalProvider(LocalPlayerPull provides playerPull) { Box(showControls.fillMaxWidth().then(if (layout.navigation != BrinkNavigation.Bottom)
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)) else Modifier),
                contentAlignment = Alignment.BottomCenter) {
                val artwork: @Composable () -> Unit = {
                    state.current?.let { episode ->
                        // Within one episode a chapter image change keeps the last cover up until it loads.
                        key(episode.id) { Cover(episode.artwork, size = 44.dp, cornerRadius = 13.dp,
                            artworkUrl = chapterArtwork ?: brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player),
                            fallbackArtworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player),
                            onClick = { openShow(episode.showId) }, holdPreviousArtwork = true) }
                    }
                }
                val audioZoom = state.playbackSettings.videoAsAudio ||
                    (state.current?.let(BrinkMediaTypePolicy::isVideo) == false && state.videoWidth == 0 && state.videoHeight == 0)
                val open: () -> Unit = {
                    model.cancelEpisodeResolution()
                    haptic(false)
                    // SurfaceView video is composed independently of the rounded zoom layer.
                    zoomFromMiniPlayer = audioZoom
                    player = true
                }
                val playPause: () -> Unit = { haptic(false); model.togglePlayback() }
                val more: () -> Unit = { haptic(true); miniMenu = true }
                val classicBase = playbackColors ?: MaterialTheme.colorScheme
                val playerColors = remember(classicBase, playbackPalette?.dominant) {
                    val playFill = BrinkArtworkTones.miniPlayerFill(classicBase.surfaceContainerHigh,
                        playbackPalette?.dominant ?: classicBase.primary, classicBase.primary)
                    classicBase.copy(primary = playFill, onPrimary = BrinkArtworkTones.ink(playFill))
                }
                val pullGesture = playerPull.gesture(Modifier,
                    audioZoom && rememberBrinkDeviceProfile().decorativeEffects && LocalBrinkSpatialChrome.current == null,
                    open)
                if (layout.navigation == BrinkNavigation.Bottom) {
                    val strip: (@Composable () -> Unit)? = if (stripEpisode == null) null else {
                        {
                            val originalArt = brinkEpisodeArtwork(stripEpisode, BrinkArtworkSurface.Player)
                            val playColor = remember(playbackColors) {
                                val neutral = BrinkArtworkTones.neutral
                                brinkPlayerContrastAccent(playbackColors?.primary ?: neutral.accent, playbackColors?.background ?: neutral.background)
                            }
                            BrinkPlayerStrip(stripEpisode, state, model, playColor = playColor,
                                glowColor = playbackPalette?.dominant?.takeUnless { playerCovering || miniMenu || episodeId != null },
                                artworkUrl = chapterArtwork ?: originalArt, fallbackArtworkUrl = originalArt,
                                modifier = with(playerZoomAnchor) { pullGesture.zoomAnchor() }, revealedEpisodeId = stripRevealedEpisodeId,
                                onRevealed = { stripRevealedEpisodeId = it }, onOpen = open, onMore = more)
                        }
                    }
                    BrinkBottomPlayerLayout(strip, onNavigationCovered = { stripCoversNavigation = it }) {
                        BrinkBottomChrome(state = bottomChrome, placement = checkNotNull(chromePlacement), selectedTab = tab, modifier = Modifier.widthIn(max = BrinkLayout.CHROME_MAX),
                            onSelectTab = onSelectTab, episode = state.current.takeIf { stripEpisode == null }, playing = state.playing,
                            buffering = state.buffering,
                            playerColors = playerColors, playerZoomAnchor = playerZoomAnchor, pullGesture = pullGesture, artwork = artwork, onOpen = open,
                            onPlayPause = playPause, onMore = more, onClose = model::endPlayback,
                            showNavigation = showNavigation, dockedToPlayerStrip = strip != null)
                    }
                } else state.current?.let { episode ->
                    val miniPlayer: @Composable () -> Unit = {
                        MaterialTheme(colorScheme = playerColors) {
                            PocketMiniPlayer(episode.title, episode.showTitle, state.playing, state.buffering,
                                artwork = artwork, modifier = Modifier.widthIn(max = BrinkLayout.CHROME_MAX).navigationBarsPadding(),
                                zoomAnchor = with(playerZoomAnchor) { pullGesture.zoomAnchor() }.queueDropTarget(),
                                onOpen = open, onPlayPause = playPause,
                                onLongPress = more, onClose = model::endPlayback)
                        }
                    }
                    val spatialChrome = LocalBrinkSpatialChrome.current
                    if (spatialChrome != null) spatialChrome.player(miniPlayer) else miniPlayer()
                }
            } } },
        ) { padding ->
            // Keep the viewport edge-to-edge. Scroll containers use the measured control
            // stack as trailing content padding so their final items clear the overlays.
            // Read Scaffold's live padding on every update: adding/removing the mini-player
            // changes clearance for every destination, including both Library layouts.
            // Show pages opened from the Inbox are drawn over it on phones with memory to spare (BrinkCoveredPage):
            // the Inbox stays composed, frozen and undrawn underneath, so Back no longer rebuilds it.
            val showTransition = updateTransition(overlayShow, label = "Show page")
            val page: @Composable (String) -> Unit = { destination ->
                // A page sliding out keeps what it last showed. Updates landing mid-transition (the chrome
                // changing the bottom inset, the closed show's refresh, Up Next) otherwise recomposed and
                // re-laid-out the whole outgoing page in the same frames the incoming page is built.
                val leaving = destination != route
                val coveredHome = destination == "tab:0" && showTransition.currentState != null
                val frozen = leaving || coveredHome
                val state = rememberHeldWhile(frozen, state)
                val pageTopInset = rememberHeldWhile(frozen, topInset)
                val pageBottomInset = rememberHeldWhile(frozen, maxOf(bottomInset, padding.calculateBottomPadding()))
                // Keep the outgoing page's button still when navigation resets the bar to expanded.
                val measuredChrome = pageBottomInset - bottomInset
                val createButtonDrop: () -> androidx.compose.ui.unit.Dp = remember(frozen, chromePlacement, measuredChrome) {
                    if (frozen) {
                        val held = chromePlacement?.createButtonDrop(measuredChrome) ?: BrinkSpacing.space0
                        ({ held })
                    } else ({ chromePlacement?.createButtonDrop(measuredChrome) ?: BrinkSpacing.space0 })
                }
                DisposableEffect(destination) { onDispose { backPreview.retire(destination) } }
                CompositionLocalProvider(LocalBrinkPageTopInset provides pageTopInset,
                    LocalBrinkPageBottomInset provides pageBottomInset,
                    LocalBrinkCreateButtonDrop provides createButtonDrop) {
                val widthCap = when {
                    book != null && destination.startsWith("show:") -> androidx.compose.ui.unit.Dp.Infinity
                    smallLibrary && destination == "tab:0" -> BrinkLayout.READABLE_MAX
                    destination == "tab:0" -> BrinkLayout.HOME_MAX
                    destination == "tab:2" || destination == BrinkTab.Playlists.route -> BrinkLayout.LIBRARY_MAX
                    destination == "settings" -> BrinkLayout.SETTINGS_MAX
                    destination.startsWith("show:") || destination.startsWith("network:") ||
                        destination.startsWith("chart:") || destination == "networks" -> BrinkLayout.LIBRARY_MAX
                    else -> BrinkLayout.READABLE_MAX
                }
                val topFade = if (state.loaded && !destination.startsWith("show:") && destination != "tab:0")
                    Modifier.brinkPageTopFade(topInset) { pageColor } else Modifier
                // Tab pages scroll under the status bar with no floating bar of their own, so they blur there.
                val statusBlur = if (state.loaded && (destination.startsWith("tab:") ||
                    (tab == 0 && destination.startsWith("chart:")))) Modifier.brinkStatusBarBlur(topInset) else Modifier
                BoxWithConstraints(Modifier.fillMaxSize().brinkBackPreview(backPreview, destination).then(topFade).then(statusBlur),
                    contentAlignment = Alignment.TopCenter) {
                    val margin = if (destination.startsWith("show:")) BrinkSpacing.space0
                        else BrinkAdaptivePolicy.widthClass(maxWidth.value).extraMargin
                    val pageWidth = minOf(widthCap, maxWidth - margin * 2)
                    val pageHeight = maxHeight
                    Box(Modifier.padding(horizontal = margin).brinkReadableWidth(widthCap)) {
                val openProfile: (() -> Unit)? = if (layout.navigation == BrinkNavigation.Bottom) {
                    { model.cancelEpisodeResolution(); haptic(false); if (!profile) profileOpening++; profile = true }
                } else null
                when {
                    !state.loaded -> CompositionLocalProvider(
                        LocalBrinkPageTopInset provides maxOf(pageTopInset, padding.calculateTopPadding()),
                    ) { BrinkStartupSkeleton(destination) }
                    destination == "backup" -> DriveBackupScreen(model,
                        onBack = ::back, title = brinkUiLabel("Library Backup"),
                        onExport = { export.launch("Brink-${java.time.LocalDate.now()}.brink-android.json") },
                        onImport = { import.launch(arrayOf("application/json", "application/octet-stream")) })
                    destination == "settings" -> key(settingsCategory) {
                        SettingsScreen(state, model, onBack = ::back, initialCategory = settingsCategory, onBackup = { backup = true },
                            openMix = { onSelectTab(BrinkTab.UpNext.id) },
                            onImportOpml = pickOpml,
                            onRestore = { import.launch(arrayOf("application/json", "application/octet-stream")) })
                    }
                    destination == "schedule" -> {
                        val releases = rememberHeldWhile(frozen, releaseSchedule)
                        // A fresh visit starts today. Back from a show restores the chosen day and scroll.
                        key(scheduleOpening, releases.schedule?.day) {
                            BrinkExpectedReleasesPage(releases, state.followed.isNotEmpty(), onBack = ::back,
                                openShow = ::openShowReturningToProfile, openEpisode = ::openEpisode, play = play,
                                enqueue = { episode, next -> model.enqueue(episode, next) },
                                playlistEntry = { id, close -> brinkPlaylistMenuEntry(id, state, model, close) })
                        }
                    }
                    destination == "profile" -> ProfileScreen(state, model, onImportOpml = pickOpml,
                        onBack = ::back,
                        onSettings = { category -> settingsCategory = category?.name; settings = true },
                        onBackup = { backup = true },
                        onExpectedReleases = { openSchedule("profile") },
                        onCollection = { name -> profile = false; showId = null; enterCollection(name); collectionFromProfile = true },
                        opening = profileOpening, accountOpening = profileAccountOpening)
                    destination.startsWith("show:") -> state.shows.find { it.id == destination.removePrefix("show:") }?.let { destinationShow ->
                        // The page keeps its own theme. Back clears the open show first, and rebuilding the
                        // theme for the page on its way out (a new colour scheme, then the confirmed swatch)
                        // recomposed every toolbar button, chip and row twice during the exit.
                        val liveTheme = showArtworkTheme?.takeIf { show?.id == destinationShow.id }
                        val pageTheme = remember(destinationShow.id) { BrinkHeld(liveTheme) }
                        if (liveTheme != null) pageTheme.value = liveTheme
                        val artworkTheme = liveTheme ?: pageTheme.value
                            ?: rememberEdgeArtworkTheme(destinationShow.artwork, destinationShow.artworkUrl, holdKey = destinationShow.id)
                        BrinkArtworkTheme(artworkTheme) { shown ->
                            val colors = shown.colors
                            CompositionLocalProvider(LocalBrinkCoverTop provides shown.top) {
                                Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onBackground) {
                                    key(destinationShow.id) {
                                        ShowScreen(destinationShow, state, model, book, openShow = ::openShow,
                                            onBack = ::back, onToolbarScrolled = { scrolled ->
                                                if (showId == destinationShow.id) showToolbarScrolled = scrolled
                                            }, onOpenEpisode = ::openEpisode) {
                                                playFrom(it, BrinkAutoPlaySource.Show(destinationShow.id))
                                            }
                                    }
                                }
                            }
                        }
                    }
                    destination.startsWith("collection:") -> destination.removePrefix("collection:").let { name ->
                        CollectionScreen(name, state, model, { playFrom(it, BrinkAutoPlaySource.forCollection(name)) }, ::openShow,
                            ::openEpisode, ::back, playFrom, opening = collectionOpening, openInbox = { onSelectTab(0) }, openDownloadSettings = {
                                settingsCategory = BrinkSettingsCategory.AutoDownload.name
                                settings = true
                            }, openSettings = { category ->
                                settingsCategory = category.name
                                settings = true
                            }) }
                    destination == "tab:1" -> BrinkUpNext(state, model, play, ::openShow, ::openEpisode,
                        openInbox = { onSelectTab(0) }, openProfile = openProfile, openUpNextSettings = {
                            settingsCategory = BrinkSettingsCategory.UpNext.name
                            settings = true
                        })
                    destination == BrinkTab.Playlists.route -> PlaylistsScreen(state, model, play, ::openShow,
                        onBack = null, openEpisode = ::openEpisode, playFrom = playFrom,
                        opening = playlistsOpening, onProfile = openProfile)
                    destination == "tab:2" -> LibraryScreen(state, model, {
                        model.cancelEpisodeResolution()
                        collectionFromProfile = false
                        enterCollection(it)
                    }, ::openShow, discover = { onSelectTab(3) }, profile = openProfile,
                        openPlaylists = { playlistsOpening++; onSelectTab(BrinkTab.Playlists.id) },
                        openSettings = { category -> settingsCategory = category.name; settings = true })
                    destination.startsWith("chart:") -> {
                        val category = destination.removePrefix("chart:").toIntOrNull()?.let(BrinkPodcastCharts::category)
                        if (category != null) BrinkCategoryChartPage(category, state.librarySettings.storefront(), model,
                            rememberDiscoverActions(state, model, { openDirectoryShow(it.id, it) }, play) { row ->
                                model.openRemoteEpisode(row) { showEpisode(it) }
                            }, ::back, home = state.takeIf { tab == 0 })
                        else LaunchedEffect(destination) { chartGenre = null }
                    }
                    destination == "networks" -> BrinkNetworkDirectory(back = ::back, open = { networkId = it })
                    destination.startsWith("network:") -> {
                        val network = BrinkPodcastNetworks.network(destination.removePrefix("network:"))
                        if (network != null) BrinkNetworkPage(network, state.librarySettings.storefront(),
                            rememberDiscoverActions(state, model, { openDirectoryShow(it.id, it) }, play), ::back)
                        else LaunchedEffect(destination) { networkId = null }
                    }
                    destination == "tab:3" -> SearchScreen(state, model, play, ::openShow,
                        inlineProfile = pageWidth >= 400.dp,
                        docked = BrinkAdaptivePolicy.dockSearch(pageWidth.value, pageHeight.value),
                        openCategoryChart = { chartGenre = it.genre },
                        openNetwork = { networkId = it }, openNetworks = { browsingNetworks = true },
                        interests = extraState.topics, openChartShow = { openDirectoryShow(it.id, it) },
                        openRemoteEpisode = { row ->
                            model.openRemoteEpisode(row) { showEpisode(it) }
                        },
                        openProfile = openProfile, desktopSearchRequest = desktopSearchRequest,
                        onDesktopSearchFocused = { request ->
                            if (desktopSearchRequest === request) desktopSearchRequest = null
                        }, openEpisode = ::openEpisode)
                    else -> {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val googleName = remember(ctx) {
                            BrinkGoogleAccounts.read(BrinkGoogleAccounts.prefs(ctx))?.name.orEmpty()
                        }
                        HomeScreen(state, model, play, ::openShow, { onSelectTab(3) }, ::openEpisode, snackbar,
                        playerEpisodeId = state.current?.id?.takeIf { playerCovering && !leaving && episodeId == null },
                        openProfile = openProfile, releaseSchedule = releaseSchedule,
                        interests = extraState.topics, openGenre = { model.cancelEpisodeResolution(); haptic(false); chartGenre = it },
                        displayName = extraState.displayName.ifBlank { googleName },
                        openSchedule = { haptic(false); openSchedule("tab:0") },
                        openContinueListening = {
                            model.cancelEpisodeResolution(); haptic(false)
                            collectionFromProfile = false; enterCollection("Continue Listening")
                        })
                    }
                }
                } }
                }
            }
            Box(Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(layoutDirection),
                end = padding.calculateEndPadding(layoutDirection))
                .consumeWindowInsets(padding).brinkBackdropSource(backdropBlur)) {
                BrinkCoveredPage(showTransition, backPreview, enabled = coverShows) {
                    BrinkPageTransition(if (overlayShow != null) pageUnderShow else route, backPreview, Modifier.fillMaxSize(), page)
                }
                if (coverShows) BrinkShowOverlay(showTransition, backPreview, Modifier.fillMaxSize(), page)
            }
        }
        }
        }
        }

        val destinationEpisode = episodeId
        val destinationVisit = episodeVisit
        if (destinationEpisode != null && !state.restoring && !state.loadFailed) key(destinationEpisode, destinationVisit) {
            BrinkEpisodeDestination(destinationEpisode, state, model,
                handoffPosition = episodeHandoffPosition, snackbar = snackbar, poster = posterLaunch.source,
                onClose = { if (episodeVisit == destinationVisit) episodeId = null },
                onShow = { if (episodeVisit == destinationVisit) {
                    val under = showId.takeUnless { profile }
                    openShowReturningToProfile(it)
                    recordEpisodeReturn(BrinkBackPolicy.opened(destinationEpisode, under, showId))
                } },
                onLibrary = { if (episodeVisit == destinationVisit) {
                    episodeId = null; tab = 2; showId = null; collection = null; collectionFromProfile = false; profile = false
                } }, play = play,
                playAt = { episode, timestamp ->
                    model.cancelEpisodeResolution()
                    // Like any other single play: autoplay continues this episode's show, not the last list played.
                    model.play(episode, timestamp, source = BrinkAutoPlaySource.None)
                    player = false
                })
        }
        if (playerCovering) {
            val current = requireNotNull(state.current)
            val originalArt = brinkEpisodeArtwork(current, BrinkArtworkSurface.Player)
            val targetTheme = rememberEdgeArtworkTheme(current.artwork, chapterArtwork ?: originalArt, originalArt, player = true, holdKey = current.id)
            BrinkArtworkTheme(targetTheme) { artworkTheme ->
                CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme.top, LocalPlayerPull provides playerPull) {
                    BrinkFullScreen(
                        pull = playerPull,
                        onDismiss = { player = false; zoomFromMiniPlayer = false },
                        spanFold = true, inWindow = true, paneTitle = current.title,
                        zoomFrom = if (zoomFromMiniPlayer || playerPull.active) { { playerZoomAnchor.bounds(bottomChrome.compact) } } else null,
                    ) { dismiss ->
                        Box(Modifier.fillMaxSize()) {
                            PlayerScreen(state, model, playColor = artworkTheme.playColor, onClose = dismiss,
                                onShow = { openShow(it); dismiss(); profile = false; backup = false; settings = false },
                                openEpisode = { openEpisode(it); dismiss() })
                            // The full player covers the app's snackbar; its messages were hidden while it was open.
                            BrinkSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                        }
                    }
                }
            }
        }
        val youTube = model.youTubeSession?.takeIf { it.playback == state.youtubePlayback }
        if (youTube != null) key(youTube) {
            val episode = youTube.playback.episode
            // The regular player, fed by the embed: same layout and controls, with the video where the artwork goes.
            val youTubeState = state.copy(current = episode, connected = true, playing = youTube.playing,
                buffering = youTube.buffering, durationMs = youTube.durationMs, speed = youTube.speed,
                playbackError = null, videoWidth = 0, videoHeight = 0)
            val originalArt = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player)
            val targetTheme = rememberEdgeArtworkTheme(episode.artwork, originalArt, originalArt, player = true, holdKey = episode.id)
            BrinkArtworkTheme(targetTheme) { artworkTheme ->
                CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme.top,
                    LocalBrinkPlaybackPosition provides youTube.position) {
                    BrinkFullScreen(onDismiss = model::closeYouTube, spanFold = true, inWindow = true, paneTitle = episode.title) { dismiss ->
                        BrinkYouTubePlayerHost(youTube, model) { embed ->
                            Box(Modifier.fillMaxSize()) {
                                PlayerScreen(youTubeState, model, playColor = artworkTheme.playColor, onClose = dismiss,
                                    onShow = { openShow(it); dismiss(); profile = false; backup = false; settings = false },
                                    openEpisode = { openEpisode(it); dismiss() }, youTubeEmbed = embed)
                                BrinkSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                            }
                        }
                    }
                }
            }
        }
        if (state.playlistEpisodeId != null) {
            BrinkFullScreen(onDismiss = { model.requestPlaylist(null) }, paneTitle = stringResource(R.string.brink_p12_manage_playlists)) { dismiss ->
                PlaylistPicker(state, model, onClose = dismiss)
            }
        }
        val playPaywall = brinkPlayPaywall
        if (playPaywall != null && plusPaywallOpen) {
            BrinkFullScreen(onDismiss = { plusPaywallOpen = false }, showTopFade = false, paneTitle = stringResource(R.string.brink_plus)) { dismiss ->
                playPaywall(plusPaywallFeature, dismiss) {
                    // "Use iPhone purchase" opens Profile → Account, where Apple sign-in lives.
                    dismiss(); player = false
                    if (!profile) profileOpening++
                    profileAccountOpening++; profile = true
                }
            }
        }
        }

        }
        }
    }
}

@Composable
internal fun BrinkRestoreConfirmation(state: BrinkState, model: BrinkViewModel, minActionHeight: androidx.compose.ui.unit.Dp = 0.dp) {
    val actionSize = Modifier.heightIn(min = minActionHeight)
    if (state.iphoneBackupPreparing) {
        BrinkAlertDialog(onDismissRequest = model::cancelIphoneBackupPreparation,
            title = { Text(stringResource(R.string.brink_iphone_backup_reading)) },
            text = { BrinkLoadingIndicator() },
            confirmButton = {
                TextButton(onClick = model::cancelIphoneBackupPreparation, modifier = actionSize, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_ui_cancel_19766e))
                }
            })
        return
    }
    if (state.restoring) {
        BrinkDialog(onDismissRequest = {}, dismissOnClickOutside = false) {
            // Centred, monochrome card: the expressive indicator sits in a scalloped badge above a headline and a line
            // saying what is coming back, so a wait of up to a minute reads as progress rather than a stalled spinner.
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.widthIn(min = 280.dp, max = 360.dp)
                    .semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space400),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    BrinkShapedBadge(androidx.compose.material3.MaterialShapes.Cookie9Sided,
                        MaterialTheme.colorScheme.surfaceContainerHighest, size = 96.dp) {
                        BrinkLoadingIndicator(Modifier.size(56.dp))
                    }
                    Spacer(Modifier.height(BrinkSpacing.space300))
                    Text(stringResource(R.string.brink_ui_restoring_your_library_61bde3),
                        style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_ui2_restoring_library_detail),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
    state.pendingRestore?.let { preview ->
        val date = if (preview.createdAt > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(preview.createdAt)) else stringResource(R.string.brink_msg_an_earlier_brink_version_b60485)
        BrinkAlertDialog(onDismissRequest = model::cancelRestore,
            title = { Text(when {
                preview.fromIphone -> stringResource(R.string.brink_iphone_backup_confirm)
                preview.recovery -> stringResource(R.string.brink_msg_recover_previous_library_c1b200)
                else -> stringResource(R.string.brink_msg_replace_this_library_cf0d81)
            }) },
            text = { Text(if (preview.fromIphone) stringResource(R.string.brink_iphone_backup_summary,
                preview.shows, preview.episodes, preview.playlists, preview.bookmarks)
                else if (preview.recovery) stringResource(R.string.brink_msg_this_will_bring_back_the_library_from_be_a0aef8)
                else stringResource(R.string.brink_msg_the_backup_from_contains_and_with_your_l_e26adc, date,
                    if (preview.followed >= 0) pluralStringResource(R.plurals.brink_msg_followed_podcasts_d85a72, preview.followed, preview.followed)
                    else pluralStringResource(R.plurals.brink_msg_shows_6d8dbb, preview.shows, preview.shows),
                    pluralStringResource(R.plurals.brink_msg_playlists_35311e, preview.playlists, preview.playlists),
                    pluralStringResource(R.plurals.brink_msg_bookmarks_03c6f2, preview.bookmarks, preview.bookmarks))) },
            confirmButton = { TextButton(onClick = model::confirmRestore, modifier = actionSize, shapes = ButtonDefaults.shapes()) { Text(when {
                preview.fromIphone -> stringResource(R.string.brink_iphone_backup_import)
                preview.recovery -> stringResource(R.string.brink_msg_recover_4addbf)
                else -> stringResource(R.string.brink_msg_replace_library_d569e7)
            }) } },
            dismissButton = { TextButton(onClick = model::cancelRestore, modifier = actionSize, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

/** Tablet and landscape widths. Phones (under 600dp wide) are never constrained by these. */
internal object BrinkLayout {
    val READABLE_MAX = 760.dp
    val HOME_MAX = 920.dp
    val LIBRARY_MAX = 1240.dp
    val SETTINGS_MAX = 1120.dp
    val CHROME_MAX = 640.dp
    val ONBOARDING_MAX = 560.dp
}
internal fun Modifier.brinkReadableWidth(max: androidx.compose.ui.unit.Dp = BrinkLayout.READABLE_MAX): Modifier = fillMaxHeight().widthIn(max = max).fillMaxWidth()

/** [working] once it has been true for [BULK_SETTLE_MS]; false as soon as it ends. */
@Composable
private fun rememberBrinkSettledBulkWork(working: Boolean): Boolean {
    var shown by remember { mutableStateOf(working) }
    LaunchedEffect(working) {
        if (working) { kotlinx.coroutines.delay(BULK_SETTLE_MS); shown = true } else shown = false
    }
    return shown && working
}
private const val BULK_SETTLE_MS = 400L

/** A plain holder: reading or updating it never schedules a recomposition. */
private class BrinkHeld<T>(var value: T)

/** [value] while [held] is false; the last such value while it is true. */
@Composable
private fun <T> rememberHeldWhile(held: Boolean, value: T): T {
    val last = remember { BrinkHeld(value) }
    if (!held) last.value = value
    return last.value
}

/** Use the same accessibility window as the playback service. */
internal suspend fun showUndoSnackbar(host: SnackbarHostState, context: android.content.Context, message: String, action: String): SnackbarResult {
    val window = BrinkAssistiveTiming.undoWindowMs(context, 10_000)
    if (window <= 10_000) return host.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Long)
    return host.showSnackbar(BrinkUndoVisuals(message, action, window))
}
