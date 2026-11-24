@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.cred.brink.thirdparty.PocketMiniPlayer

@Composable
internal fun BrinkApp(model: BrinkViewModel, launchRequest: BrinkShortcutRequest? = null, pictureInPicture: Boolean = false,
    onLaunchConsumed: (String) -> Unit = {}) {
    val state by model.state.collectAsStateWithLifecycle()
    // Collected here but only read by leaves through LocalBrinkPlaybackPosition, so ticks skip the root.
    val playbackPosition = model.playbackPosition.collectAsStateWithLifecycle()
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val extraState by extras.state.collectAsStateWithLifecycle()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(model::exportBackup) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importDocument) }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importAudio) }
    BrinkTheme(state, playbackPosition) {
        // Picture-in-picture shows only the episode video; everything else returns when the window expands.
        if (pictureInPicture) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                if (state.videoWidth > 0 && state.videoHeight > 0) BrinkVideoSurface(state, model)
            }
            return@BrinkTheme
        }
        state.current?.let { BrinkPlayerChapterLoader(it, state, model) }
        val chapterArtwork = rememberPlayerChapterArtworkUrl(state.current, state)
        val playbackColors = state.current?.let { rememberArtworkColors(it.artwork, chapterArtwork ?: it.artworkUrl) }
        RestoreConfirmation(state, model)
        val haptic = LocalBrinkHaptic.current
        var backup by rememberSaveable { mutableStateOf(false) }
        if (!extraState.loaded) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    if (extraState.error == null) BrinkLoadingIndicator()
                    else Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(extraState.error!!)
                        OutlinedButton(enabled = state.loaded, onClick = { import.launch(arrayOf("application/json", "application/octet-stream")) }) { Text(stringResource(R.string.brink_ui_restore_a_library_backup_727877)) }
                    }
                }
            }
            return@BrinkTheme
        }
        if (!extraState.onboardingComplete) {
            val onboardingPages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            BrinkSafeFoldPane { if (backup) {
                BrinkSystemBars(MaterialTheme.colorScheme.background)
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                        Column(Modifier.brinkReadableWidth(BrinkLayout.ONBOARDING_MAX)) {
                            BackHandler { backup = false }
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { backup = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.brink_ui_back_to_welcome_69855b)) }
                                Text(stringResource(R.string.brink_ui_restore_your_library_1e84c7), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp))
                            }
                            if (state.loaded) DriveBackupScreen(model,
                                onExport = { export.launch("Brink-${java.time.LocalDate.now()}.brink-android.json") },
                                onImport = { import.launch(arrayOf("application/json", "application/octet-stream")) })
                            else BrinkLoadingIndicator()
                        }
                    }
                }
            } else onboardingPages.SaveableStateProvider("welcome") {
                OnboardingScreen(onComplete = {}, onRestore = { backup = true }, chartShows = state.discoveryShows,
                    loadChart = { model.loadDiscover() })
            } }
            return@BrinkTheme
        }
        val homeBackdrop = rememberBrinkHomeBackdropState()
        val backdropBlur = rememberBrinkBackdropBlurState()
        CompositionLocalProvider(LocalBrinkHomeBackdrop provides homeBackdrop, LocalBrinkBackdropBlur provides backdropBlur) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var searchReturnTab by rememberSaveable { mutableIntStateOf(0) }
        var showId by rememberSaveable { mutableStateOf<String?>(null) }
        var showHeaderScrolled by remember(showId) { mutableStateOf(false) }
        var episodeId by rememberSaveable { mutableStateOf<String?>(null) }
        var episodeVisit by rememberSaveable { mutableStateOf("") }
        var collection by rememberSaveable { mutableStateOf<String?>(null) }
        var settings by rememberSaveable { mutableStateOf(false) }
        var profile by rememberSaveable { mutableStateOf(false) }
        var player by rememberSaveable { mutableStateOf(false) }
        var pendingPlayerEpisode by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(state.current?.id, pendingPlayerEpisode) {
            if (state.current?.id == pendingPlayerEpisode) pendingPlayerEpisode = null
        }
        val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(rememberTopAppBarState())
        LaunchedEffect(tab, showId, collection, settings, profile, backup) { scrollBehavior.state.heightOffset = 0f }
        LaunchedEffect(Unit) { if (tab !in 0..3) tab = 3 }
        val snackbar = remember { SnackbarHostState() }
        val show = state.shows.find { it.id == showId }
        val showArtworkTheme = show?.let { rememberEdgeArtworkTheme(it.artwork, it.artworkUrl) }
        val showColors = showArtworkTheme?.colors
        val showingShow = show != null && !backup && !profile && !settings
        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
        val route = when {
            backup || state.loadFailed -> "backup"
            settings -> "settings"
            profile -> "profile"
            show != null -> "show:${show.id}"
            collection != null -> "collection:$collection"
            else -> "tab:$tab"
        }
        val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
        val homeHasBackdrop = route == "tab:0" && state.loaded && !smallLibrary
        val homeInk = if (homeBackdrop.darkStatusIcons) Color.Black else Color.White
        val bottomChrome = rememberBrinkBottomChromeState(route,
            forceExpanded = true)
        LaunchedEffect(route) { if (route.startsWith("show:")) model.openShow(route.removePrefix("show:")) else model.closeShowExcept() }
        fun openShow(id: String) { if (id == "__import_audio__") audio.launch(arrayOf("audio/*")) else model.openShow(id)?.let { showId = it } }
        LaunchedEffect(launchRequest?.token, state.loaded, state.connected, state.restoring, state.loadFailed) {
            val request = launchRequest ?: return@LaunchedEffect
            if (!state.loaded || state.restoring) return@LaunchedEffect
            if (request.target == BrinkShortcutTarget.Resume && !state.connected) return@LaunchedEffect
            if (state.loadFailed) { backup = true; return@LaunchedEffect }
            backup = false; settings = false; profile = false; showId = null; episodeId = null; collection = null
            player = false; pendingPlayerEpisode = null
            if (request.voiceQuery != null) { tab = 0; player = model.playFromVoiceSearch(request.voiceQuery) && state.playbackSettings.autoOpenPlayer }
            else when (val target = request.target) {
                BrinkShortcutTarget.UpNext -> tab = 1
                BrinkShortcutTarget.Search -> { searchReturnTab = 0; tab = 3 }
                BrinkShortcutTarget.Downloads -> { tab = 2; collection = "Downloads" }
                BrinkShortcutTarget.Player -> { tab = 0; player = true }
                BrinkShortcutTarget.Resume -> { tab = 0; player = model.resumeFromShortcut() && state.playbackSettings.autoOpenPlayer }
                is BrinkShortcutTarget.Episode -> { tab = 2; episodeVisit = request.token; episodeId = target.episodeId }
                is BrinkShortcutTarget.Link -> { tab = 2; val visit = request.token
                    model.resolveLink(target.request) { id -> episodeVisit = visit; episodeId = id } }
                BrinkShortcutTarget.Bookmarks -> { tab = 2; collection = "Bookmarks" }
                is BrinkShortcutTarget.Show -> {
                    tab = 2
                    if (state.shows.any { it.id == target.showId }) openShow(target.showId)
                    else snackbar.showSnackbar("This show is no longer in your library.")
                }
            }
            onLaunchConsumed(request.token)
        }
        fun back() { when { backup -> backup = false; settings -> settings = false; profile -> profile = false; showId != null -> showId = null; collection != null -> collection = null; tab == 3 -> tab = searchReturnTab; else -> tab = 0 } }
        BackHandler(backup || profile || settings || showId != null || collection != null || tab != 0) { back() }
        LaunchedEffect(state.error) {
            state.error?.let { snackbar.showSnackbar(it); model.dismissError() }
        }
        var miniMenu by rememberSaveable { mutableStateOf(false) }
        var confirmClear by rememberSaveable { mutableStateOf(false) }
        if (miniMenu && state.current != null) BrinkPlaybackModalSheet(state.current!!.title, { miniMenu = false }) { dismiss ->
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_playback_2db1db)) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_mark_as_played_fcbed1), stringResource(R.string.brink_ui_finish_this_episode_and_play_the_next_one_in_up_ne_cbb84c), Icons.Default.CheckCircle,
                    state.connected && !state.restoring) { dismiss(); model.markCurrentPlayed() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_end_playback_021b5d), stringResource(R.string.brink_ui_stop_and_close_this_episode_up_next_stays_adb02b), Icons.Default.Stop,
                    state.connected && !state.restoring) { dismiss(); model.endPlayback() }
                BrinkSettingsAction(stringResource(R.string.brink_ui_clear_up_next_c7598e), "${state.queue.size} waiting episodes", Icons.Default.ClearAll,
                    state.connected && !state.restoring && state.queue.isNotEmpty()) { dismiss(); confirmClear = true }
                BrinkSettingsAction(stringResource(R.string.brink_ui_open_up_next_560237), "", Icons.Default.QueueMusic, true) {
                    dismiss(); tab = 1; showId = null; collection = null; settings = false; profile = false; backup = false }
            } }
        }
        state.streamWarning?.let { warning ->
            BrinkAlertDialog(onDismissRequest = model::dismissStreamWarning, title = { Text(stringResource(R.string.brink_ui_stream_on_mobile_data_ffaa83)) },
                text = { Text("${warning.episode.title} isn't downloaded. Streaming uses mobile data.") },
                confirmButton = { TextButton(onClick = {
                    model.play(warning.episode, warning.positionMs, warning.source, allowMetered = true)
                    pendingPlayerEpisode = warning.episode.id.takeIf { warning.openPlayer }
                    player = warning.openPlayer || state.playbackSettings.autoOpenPlayer
                }) { Text(stringResource(R.string.brink_ui_stream_1eec30)) } },
                dismissButton = { Row {
                    TextButton(onClick = { model.dismissStreamWarning(); model.download(warning.episode) }) { Text(stringResource(R.string.brink_ui_download_d6eafe)) }
                    TextButton(onClick = model::dismissStreamWarning) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
                } })
        }
        if (confirmClear) BrinkClearQueueDialog(state.queue.size, onConfirm = { confirmClear = false; model.clearQueue() }, onDismiss = { confirmClear = false })
        val playFrom: (Episode, BrinkAutoPlaySource) -> Unit = { episode, source -> model.play(episode, source = source)
            pendingPlayerEpisode = null
            player = state.playbackSettings.autoOpenPlayer && model.state.value.streamWarning == null }
        val play: (Episode) -> Unit = { playFrom(it, BrinkAutoPlaySource.None) }
        val screenView = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(screenView, state.playing, state.playbackSettings.keepScreenAwake) {
            screenView.keepScreenOn = state.playing && state.playbackSettings.keepScreenAwake
            onDispose { screenView.keepScreenOn = false }
        }
        val selectedTab = if (profile) BRINK_PROFILE_TAB else tab
        val onSelectTab: (Int) -> Unit = { index ->
            haptic(false)
            settings = false; backup = false
            if (index == BRINK_PROFILE_TAB) profile = true else {
                if (index == 3 && tab != 3) searchReturnTab = tab
                tab = index; showId = null; collection = null; profile = false
            }
        }
        BrinkAdaptiveShell(selectedTab, onSelectTab) { layout ->
        BrinkSystemBars(if (layout.navigation == BrinkNavigation.Bottom && showingShow) showColors!!.background else MaterialTheme.colorScheme.background,
            darkStatusIcons = when {
            layout.navigation != BrinkNavigation.Bottom || layout.paneInsets.top > 0f -> null
            homeHasBackdrop -> homeBackdrop.darkStatusIcons
            showingShow && !showHeaderScrolled -> BrinkArtworkTones.ink(showArtworkTheme!!.top) == Color.Black
            showingShow -> BrinkArtworkTones.ink(showColors!!.background) == Color.Black
            else -> null
        })
        Box(Modifier.fillMaxSize()) {
        if (homeHasBackdrop) BrinkHomeBackdrop(homeBackdrop, LocalBrinkDarkTheme.current, MaterialTheme.colorScheme.background, Modifier.fillMaxSize())
        Scaffold(modifier = Modifier.fillMaxSize()
            .then(if (showingShow) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection))
            .nestedScroll(bottomChrome.nestedScrollConnection),
            containerColor = if (showingShow) showColors!!.background else if (homeHasBackdrop) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = if (showingShow) showColors!!.onBackground else MaterialTheme.colorScheme.onBackground,
            topBar = {
                if (show == null || backup || profile || settings) TopAppBar(modifier = if (homeHasBackdrop) Modifier else Modifier.background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.background.copy(alpha = .85f), MaterialTheme.colorScheme.background.copy(alpha = .65f)))), scrollBehavior = scrollBehavior, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent,
                    titleContentColor = if (homeHasBackdrop) homeInk else MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = if (homeHasBackdrop) homeInk else MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = if (homeHasBackdrop) homeInk else MaterialTheme.colorScheme.onSurface), title = { Text(when { backup -> brinkUiLabel("Library Backup"); settings -> brinkUiLabel("Settings"); profile -> brinkUiLabel("Profile"); collection != null -> collection!!; tab == 1 -> brinkUiLabel("Up Next"); tab == 2 -> brinkUiLabel("Library"); tab == 3 -> brinkUiLabel("Search"); else -> stringResource(R.string.brink_nav_inbox) }, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { if (backup || profile || settings || collection != null) ActionIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f)) { back() } },
                    actions = {
                        if (state.loadFailed && launchRequest?.target is BrinkShortcutTarget.Episode) {
                            TextButton(onClick = { onLaunchConsumed(launchRequest.token) }) { Text(stringResource(R.string.brink_ui_cancel_episode_43d785)) }
                        }
                        if (!settings && !backup && !profile) {
                            ActionIcon(Icons.Default.Settings, brinkUiLabel("Settings")) { haptic(false); settings = true }
                        }
                    })
                else MaterialTheme(colorScheme = showColors ?: MaterialTheme.colorScheme) {
                    val surface = if (showHeaderScrolled) MaterialTheme.colorScheme.background else showArtworkTheme!!.top
                    val chromeInk = BrinkArtworkTones.ink(surface)
                    TopAppBar(modifier = Modifier.background(surface), title = {},
                        navigationIcon = {
                            FilledTonalIconButton(onClick = { haptic(false); showId = null }, shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.padding(start = 12.dp).size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f)) }
                        },
                        actions = { BrinkShowPageActions(show, state, model) },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent,
                            navigationIconContentColor = chromeInk, actionIconContentColor = chromeInk))
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = { Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.BottomCenter) {
                val artwork: @Composable (Boolean) -> Unit = { compact ->
                    state.current?.let { episode ->
                        val size = if (compact) 30.dp else 44.dp
                        Cover(episode.artwork, size = size, cornerRadius = if (compact) 8.dp else 13.dp,
                            artworkUrl = chapterArtwork ?: brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player),
                            fallbackArtworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player),
                            onClick = { openShow(episode.showId) })
                    }
                }
                val open: () -> Unit = { haptic(false); pendingPlayerEpisode = null; player = true }
                val playPause: () -> Unit = { haptic(false); model.togglePlayback() }
                val skip: () -> Unit = { haptic(false); model.skip(state.skipForwardSeconds) }
                val queue: () -> Unit = { onSelectTab(1) }
                val more: () -> Unit = { haptic(true); miniMenu = true }
                val playerColors = playbackColors ?: MaterialTheme.colorScheme
                if (layout.navigation == BrinkNavigation.Bottom) {
                    BrinkBottomChrome(state = bottomChrome, selectedTab = selectedTab, modifier = Modifier.widthIn(max = BrinkLayout.CHROME_MAX),
                        onSelectTab = onSelectTab, episode = state.current, playing = state.playing, buffering = state.buffering,
                        queueCount = state.queue.size, skipForwardSeconds = state.skipForwardSeconds, playerColors = playerColors,
                        artwork = artwork, onOpen = open, onPlayPause = playPause, onSkipForward = skip, onQueue = queue, onMore = more)
                } else state.current?.let { episode ->
                    MaterialTheme(colorScheme = playerColors) {
                        PocketMiniPlayer(episode.title, episode.showTitle, state.playing, state.buffering, state.queue.size,
                            artwork = { artwork(false) }, modifier = Modifier.widthIn(max = BrinkLayout.CHROME_MAX).navigationBarsPadding(),
                            skipForwardSeconds = state.skipForwardSeconds, onOpen = open, onPlayPause = playPause,
                            onSkipForward = skip, onQueue = queue, onLongPress = more)
                    }
                }
            } },
        ) { padding ->
            // Keep the viewport edge-to-edge. Scroll containers use the measured control
            // stack as trailing content padding so their final items clear the overlays.
            // Read Scaffold's live padding on every update: adding/removing the mini-player
            // changes clearance for every destination, including both Library layouts.
            BrinkPageTransition(route, Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(layoutDirection),
                end = padding.calculateEndPadding(layoutDirection))
                .consumeWindowInsets(padding).brinkBackdropSource(backdropBlur)) { destination ->
                val statusInset = (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() - layout.paneInsets.top.dp).coerceAtLeast(0.dp)
                CompositionLocalProvider(LocalBrinkPageTopInset provides (statusInset + 64.dp),
                    LocalBrinkPageBottomInset provides padding.calculateBottomPadding()) {
                val maxWidth = when {
                    smallLibrary -> BrinkLayout.READABLE_MAX
                    destination == "tab:0" -> BrinkLayout.HOME_MAX
                    destination == "tab:2" -> BrinkLayout.LIBRARY_MAX
                    else -> BrinkLayout.READABLE_MAX
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { Box(Modifier.brinkReadableWidth(maxWidth)) {
                when {
                    !state.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() }
                    destination == "backup" -> DriveBackupScreen(model,
                        onExport = { export.launch("Brink-${java.time.LocalDate.now()}.brink-android.json") },
                        onImport = { import.launch(arrayOf("application/json", "application/octet-stream")) })
                    destination == "settings" -> SettingsScreen(state, model, onBackup = { backup = true },
                        onImportOpml = { import.launch(arrayOf("text/xml", "application/xml", "text/x-opml", "application/octet-stream")) },
                        onRestore = { import.launch(arrayOf("application/json", "application/octet-stream")) })
                    destination == "profile" -> ProfileScreen(state, model,
                        onBackup = { backup = true },
                        onRestore = { import.launch(arrayOf("application/json", "application/octet-stream")) },
                        onImport = { import.launch(arrayOf("text/xml", "application/xml", "text/x-opml", "application/octet-stream")) },
                        onSettings = { settings = true },
                        onCollection = { name -> profile = false; tab = 2; showId = null; collection = name })
                    destination.startsWith("show:") -> state.shows.find { it.id == destination.removePrefix("show:") }?.let { destinationShow ->
                        val artworkTheme = showArtworkTheme?.takeIf { show?.id == destinationShow.id }
                            ?: rememberEdgeArtworkTheme(destinationShow.artwork, destinationShow.artworkUrl)
                        val colors = artworkTheme.colors
                        CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme.top) { MaterialTheme(colorScheme = colors) {
                            Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onBackground) {
                                key(destinationShow.id) {
                                    ShowScreen(destinationShow, state, model, openShow = ::openShow,
                                        onHeaderScrolled = { if (showId == destinationShow.id) showHeaderScrolled = it }) {
                                        playFrom(it, BrinkAutoPlaySource.Show(destinationShow.id))
                                    }
                                }
                            }
                        } }
                    }
                    destination.startsWith("collection:") -> destination.removePrefix("collection:").let { name ->
                        CollectionScreen(name, state, model, { playFrom(it, BrinkAutoPlaySource.forCollection(name)) }, ::openShow,
                            { episodeVisit = java.util.UUID.randomUUID().toString(); episodeId = it }, playFrom) }
                    destination == "tab:1" -> BrinkUpNext(state, model, play, ::openShow,
                        { episodeVisit = java.util.UUID.randomUUID().toString(); episodeId = it }, openInbox = { tab = 0 })
                    destination == "tab:2" -> LibraryScreen(state, model, { collection = it }, ::openShow,
                        discover = { searchReturnTab = 2; tab = 3 })
                    destination == "tab:3" -> SearchScreen(state, model, play, ::openShow, onClose = { tab = searchReturnTab },
                        openEpisode = { episodeVisit = java.util.UUID.randomUUID().toString(); episodeId = it },
                        inline = layout.navigation != BrinkNavigation.Bottom || layout.paneInsets != BrinkPaneInsets())
                    else -> HomeScreen(state, model, play, ::openShow, { searchReturnTab = 0; tab = 3 }, { episodeVisit = java.util.UUID.randomUUID().toString(); episodeId = it })
                }
                } }
                }
            }
        }
        }
        }

        val destinationEpisode = episodeId
        val destinationVisit = episodeVisit
        if (destinationEpisode != null && !state.restoring && !state.loadFailed) key(destinationEpisode, destinationVisit) {
            BrinkEpisodeDestination(destinationEpisode, state, model,
                onClose = { if (episodeVisit == destinationVisit) episodeId = null },
                onShow = { if (episodeVisit == destinationVisit) openShow(it) },
                onLibrary = { if (episodeVisit == destinationVisit) { episodeId = null; tab = 2; showId = null; collection = null } }, play = play,
                playAt = { episode, timestamp ->
                    model.play(episode, timestamp, openPlayer = true)
                    if (model.state.value.streamWarning == null) {
                        pendingPlayerEpisode = episode.id
                        player = true
                    }
                })
        }
        if (player && state.current != null && (pendingPlayerEpisode == null || state.current?.id == pendingPlayerEpisode)) {
            val current = requireNotNull(state.current)
            val originalArt = brinkEpisodeArtwork(current, BrinkArtworkSurface.Player)
            val artworkTheme = rememberEdgeArtworkTheme(current.artwork, chapterArtwork ?: originalArt, originalArt, player = true)
            MaterialTheme(colorScheme = artworkTheme.colors) {
                CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme.top) {
                    BrinkFullScreen(onDismiss = { player = false }, spanFold = true) { dismiss ->
                        PlayerScreen(state, model, onClose = dismiss,
                            onShow = { openShow(it); dismiss(); profile = false; backup = false; settings = false },
                            openEpisode = { episodeVisit = java.util.UUID.randomUUID().toString(); episodeId = it; dismiss() })
                    }
                }
            }
        }
        if (state.playlistEpisodeId != null) {
            BrinkFullScreen(onDismiss = { model.requestPlaylist(null) }) { dismiss ->
                PlaylistPicker(state, model, onClose = dismiss)
            }
        }

        }
    }
}

@Composable
private fun RestoreConfirmation(state: BrinkState, model: BrinkViewModel) {
    if (state.restoring) {
        BrinkDialog(onDismissRequest = {}, dismissOnClickOutside = false) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    BrinkLoadingIndicator()
                    Text(stringResource(R.string.brink_ui_restoring_your_library_3400af))
                }
            }
        }
    }
    state.pendingRestore?.let { preview ->
        val date = if (preview.createdAt > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(preview.createdAt)) else "an earlier Brink version"
        BrinkAlertDialog(onDismissRequest = model::cancelRestore,
            title = { Text(if (preview.recovery) "Recover previous library?" else "Replace this library?") },
            text = { Text(if (preview.recovery)
                "This will bring back the library from before your last restore. Your current library will be kept as a recovery copy."
                else "The backup from $date contains ${preview.shows} shows, ${preview.episodes} episodes, ${preview.playlists} playlists and ${preview.bookmarks} bookmarks. It will replace your library, profile and preferences. Your current library will be kept as a recovery copy. Audio files stay on this phone.") },
            confirmButton = { TextButton(onClick = model::confirmRestore) { Text(if (preview.recovery) "Recover" else "Replace library") } },
            dismissButton = { TextButton(onClick = model::cancelRestore) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

/** Tablet and landscape widths. Phones (under 600dp wide) are never constrained by these. */
internal object BrinkLayout {
    val READABLE_MAX = 760.dp
    val HOME_MAX = 920.dp
    val LIBRARY_MAX = 1240.dp
    val CHROME_MAX = 640.dp
    val ONBOARDING_MAX = 560.dp
}
internal fun Modifier.brinkReadableWidth(max: androidx.compose.ui.unit.Dp = BrinkLayout.READABLE_MAX): Modifier = fillMaxHeight().widthIn(max = max).fillMaxWidth()
