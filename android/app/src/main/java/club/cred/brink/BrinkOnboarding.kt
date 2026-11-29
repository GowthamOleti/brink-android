@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Composable
internal fun BrinkPersonalizationDialog(model: BrinkViewModel, state: BrinkState, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(
        dismissOnBackPress = false, dismissOnClickOutside = false,
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        OnboardingScreen(model, state, onComplete = onClose, onDismiss = onClose)
    }
}

@Composable
internal fun OnboardingScreen(
    model: BrinkViewModel,
    library: BrinkState,
    onComplete: () -> Unit = {},
    onDismiss: (() -> Unit)? = null,
) {
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val profile by extras.state.collectAsStateWithLifecycle()
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    val focus = LocalFocusManager.current
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val replay = onDismiss != null
    val flow = BrinkOnboardingPolicy
    var page by rememberSaveable { mutableStateOf(flow.firstPage(replay)) }
    var name by rememberSaveable { mutableStateOf(profile.displayName) }
    var topics by rememberSaveable {
        mutableStateOf(ArrayList(flow.topics.map(BrinkOnboardingTopic::name).filter { replay && it in profile.topics }))
    }
    var picks by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var importFromSuggestions by rememberSaveable { mutableStateOf(false) }
    var showingScreenshots by rememberSaveable { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    var followFailure by rememberSaveable { mutableStateOf(false) }
    val stage by model.onboardingImport.collectAsStateWithLifecycle()
    val displayPage = if (importFromSuggestions) BrinkOnboardingPage.Import else page
    val busy = stage is BrinkOnboardingImport.Reading || stage is BrinkOnboardingImport.ReadingScreenshots ||
        stage is BrinkOnboardingImport.Applying || finishing
    val ready = library.loaded && !library.restoring && !library.loadFailed && !profile.loading
    val followed by produceState(emptySet<String>(), page, library.followed, busy) {
        if (page == BrinkOnboardingPage.Suggestions && !busy) value = model.onboardingFollowedFeeds()
    }

    fun go(next: BrinkOnboardingPage) {
        haptic(false)
        focus.clearFocus()
        showingScreenshots = false
        page = next
    }

    fun finish() {
        if (finishing || !ready) return
        finishing = true
        haptic(true)
        extras.completeOnboarding(name, flow.mergeTopics(profile.topics, topics, replay), onComplete)
    }

    fun back() {
        when {
            busy -> Unit
            stage != BrinkOnboardingImport.Idle -> model.cancelOnboardingImport()
            showingScreenshots -> showingScreenshots = false
            importFromSuggestions -> importFromSuggestions = false
            else -> flow.back(page, replay)?.let(::go) ?: onDismiss?.invoke()
        }
    }

    val cloud by BrinkGoogleSync.status.collectAsStateWithLifecycle()
    val signIn = rememberBrinkGoogleSignIn("onboarding") { google ->
        if (name.isBlank()) name = google.firstName.take(60)
    }
    val drive: BrinkDriveViewModel = viewModel()
    val driveState by drive.state.collectAsStateWithLifecycle()
    val cloudConnected = driveState.account?.let { it.equals(account.account?.email, ignoreCase = true) } == true
    val checkingCloud = cloudConnected && (cloud == BrinkGoogleSyncPhase.Checking || cloud == BrinkGoogleSyncPhase.Waiting)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::readOnboardingOpml)
    }
    val screenshotPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(BrinkOnboardingScreenshots.ImageLimit),
    ) { images ->
        val selection = images.distinct().take(BrinkOnboardingScreenshots.ImageLimit)
        if (selection.isNotEmpty()) model.readOnboardingScreenshots(selection)
    }
    val chooseOpml = {
        picker.launch(arrayOf("text/xml", "application/xml", "text/x-opml", "application/octet-stream", "text/plain"))
    }
    val done = stage as? BrinkOnboardingImport.Done
    LaunchedEffect(done) {
        val result = done ?: return@LaunchedEffect
        when (result.kind) {
            BrinkOnboardingImportKind.Opml, BrinkOnboardingImportKind.Screenshots -> {
                if (!flow.imported(result.progress)) followFailure = true
                else if (importFromSuggestions) {
                    showingScreenshots = false
                    importFromSuggestions = false
                }
                else finish()
            }
            BrinkOnboardingImportKind.CurrentLibrary -> finish()
            BrinkOnboardingImportKind.Picks -> {
                val persisted = model.onboardingFollowedFeeds()
                picks = ArrayList(picks.filterNot { it in persisted })
                if (persisted.size >= flow.Minimum) go(BrinkOnboardingPage.Setup)
                else followFailure = true
            }
        }
        model.cancelOnboardingImport()
    }
    LaunchedEffect(profile.error) {
        if (profile.error != null) finishing = false
    }
    val showBack = displayPage != BrinkOnboardingPage.Welcome && displayPage != BrinkOnboardingPage.Setup
    BackHandler(enabled = showBack || busy) { back() }

    val darkColors = remember { monochromeColors(true).copy(background = Color.Black, surface = Color.Black) }
    val welcomeColors = monochromeColors(false)
    val showingWelcome = displayPage == BrinkOnboardingPage.Welcome
    val colors = if (showingWelcome) welcomeColors else darkColors
    val welcomePager = rememberBrinkWelcomePager()
    val animateWelcome = rememberBrinkWelcomeMotion(showingWelcome && decorative)
    val welcomeBackground = if (showingWelcome) Modifier.drawBehind {
        drawRect(brinkWelcomeBackdrop(welcomePager, animateWelcome))
    } else Modifier
    BrinkSystemBars(if (showingWelcome) brinkWelcomeBackdrop(welcomePager) else colors.background)
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = if (showingWelcome) Color.Transparent else colors.background,
            contentColor = colors.onBackground) {
            Box(Modifier.fillMaxSize().then(welcomeBackground), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.safeDrawingPadding().imePadding().brinkReadableWidth(BrinkLayout.ONBOARDING_MAX)) {
                    if (showBack) {
                        OnboardingTopBar(close = replay && page == BrinkOnboardingPage.Topics && !importFromSuggestions,
                            enabled = !busy, onBack = ::back)
                    }

                    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
                    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    AnimatedContent(displayPage, Modifier.weight(1f).fillMaxWidth(), label = "Onboarding page", transitionSpec = {
                        val direction = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
                        (slideInHorizontally(spatial) { direction * it / 6 } + fadeIn(effects)) togetherWith
                            (slideOutHorizontally(spatial) { -direction * it / 6 } + fadeOut(effects))
                    }) { shown ->
                        when (shown) {
                            BrinkOnboardingPage.Welcome -> MaterialTheme(colorScheme = welcomeColors) {
                                CompositionLocalProvider(
                                    LocalBrinkDarkTheme provides false,
                                    LocalContentColor provides welcomeColors.onBackground,
                                ) {
                                    OnboardingWelcome(
                                        account = account,
                                        onSignIn = signIn,
                                        onStartAppleSignIn = accounts::dismissMessage,
                                        cloud = cloud.takeIf { cloudConnected },
                                        checkingCloud = checkingCloud,
                                        pager = welcomePager,
                                        animateArtwork = animateWelcome,
                                    ) {
                                        if (name.isBlank()) name = account.account?.firstName.orEmpty().take(60)
                                        go(BrinkOnboardingPage.Intro)
                                    }
                                }
                            }
                            BrinkOnboardingPage.Intro -> OnboardingIntro(decorative) { go(BrinkOnboardingPage.Import) }
                            BrinkOnboardingPage.Import -> BrinkOnboardingImportScreen(
                                stage = stage,
                                progress = library.subscriptionImport,
                                ready = ready,
                                showingScreenshots = showingScreenshots,
                                chooseOpml = { followFailure = false; chooseOpml() },
                                openScreenshots = {
                                    model.cancelOnboardingImport()
                                    followFailure = false
                                    showingScreenshots = true
                                },
                                chooseScreenshots = {
                                    followFailure = false
                                    screenshotPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                                cancel = model::cancelOnboardingImport,
                                apply = model::saveOnboardingFollows,
                                skip = {
                                    model.cancelOnboardingImport()
                                    followFailure = false
                                    showingScreenshots = false
                                    if (importFromSuggestions) importFromSuggestions = false else go(BrinkOnboardingPage.Topics)
                                },
                                returning = importFromSuggestions,
                            )
                            BrinkOnboardingPage.Topics -> OnboardingTopics(model, topics, decorative, onToggle = { topic ->
                                haptic(false)
                                topics = ArrayList(if (topic in topics) topics - topic else topics + topic)
                            }) { go(BrinkOnboardingPage.Suggestions) }
                            BrinkOnboardingPage.Suggestions -> OnboardingSuggestions(
                                model = model,
                                topics = topics,
                                followed = followed,
                                picks = picks,
                                enabled = ready && !busy,
                                saving = stage is BrinkOnboardingImport.Applying,
                                progress = library.subscriptionImport,
                                onToggle = { url ->
                                    haptic(false)
                                    picks = ArrayList(if (url in picks) picks - url else picks + url)
                                    followFailure = false
                                },
                                onImport = {
                                    focus.clearFocus()
                                    followFailure = false
                                    importFromSuggestions = true
                                },
                                onSave = {
                                    val urls = picks.filterNot { it in followed }
                                    followFailure = false
                                    if (urls.isEmpty()) go(BrinkOnboardingPage.Setup)
                                    else model.saveOnboardingFollows(urls, BrinkOnboardingImportKind.Picks)
                                },
                                onLeave = {
                                    val urls = picks.filterNot { it in followed }
                                    if (urls.isEmpty()) finish()
                                    else model.saveOnboardingFollows(urls, BrinkOnboardingImportKind.CurrentLibrary)
                                },
                                onCancel = model::cancelOnboardingImport,
                            )
                            BrinkOnboardingPage.Setup -> OnboardingSetup(library, decorative, ::finish)
                        }
                    }
                    val stageError = stage as? BrinkOnboardingImport.Failed
                    val errorText = profile.error ?: stageError?.let { it.detail ?: stringResource(R.string.brink_onboarding_error) }
                        ?: if (followFailure) stringResource(R.string.brink_onboarding_no_feeds_saved) else null
                    if (errorText != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Text(errorText, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = { followFailure = false; model.cancelOnboardingImport() }) {
                                Icon(Icons.Default.Close, stringResource(R.string.brink_onboarding_dismiss))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingTopBar(close: Boolean, enabled: Boolean, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = BrinkSpacing.large),
        verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = onBack, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
            Icon(if (close) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                stringResource(if (close) R.string.brink_onboarding_dismiss else R.string.brink_ui_back_76900f))
        }
    }
}

@Composable
private fun OnboardingWelcome(
    account: AccountState,
    onSignIn: () -> Unit,
    onStartAppleSignIn: () -> Unit,
    cloud: BrinkGoogleSyncPhase?,
    checkingCloud: Boolean,
    pager: PagerState,
    animateArtwork: Boolean,
    onContinue: () -> Unit,
) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    val applePending = appleState.busy || appleState.waitingForBrowser
    val canSwitch = !account.busy && !applePending
    val showGoogle = account.account == null && !appleState.signedIn && !checkingCloud
    val connectProviders = showGoogle && !appleState.waitingForBrowser
    val pressedShape = RoundedCornerShape(16.dp)
    // Google comes first on Android; Apple follows for people moving from Brink on iPhone.
    val googleShapes = if (connectProviders) {
        ButtonDefaults.shapes(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 8.dp, bottomEnd = 8.dp), pressedShape)
    } else ButtonDefaults.shapes()
    val appleShapes = if (connectProviders) {
        ButtonDefaults.shapes(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 26.dp, bottomEnd = 26.dp), pressedShape)
    } else ButtonDefaults.shapes()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val viewportHeight = maxHeight
        Column(
            Modifier.widthIn(max = 432.dp).fillMaxSize().verticalScroll(rememberScrollState())
                .heightIn(min = viewportHeight).padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // The Apple reason line needs about two lines below the buttons. Below ~880 dp take that room from the
            // space above the artwork, so Continue as guest still fits without scrolling down to ~740 dp.
            val reasonRoom = if (connectProviders) (880.dp - viewportHeight).coerceIn(0.dp, 40.dp) else 0.dp
            val upperInset = (((viewportHeight - 530.dp) / 4).coerceIn(0.dp, 84.dp) - reasonRoom).coerceAtLeast(0.dp)
            Column(
                Modifier.fillMaxWidth().padding(top = upperInset),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                BrinkWelcomeCarousel(
                    pager,
                    maxCoverSize = (viewportHeight * .37f).coerceIn(124.dp, 272.dp),
                    animate = animateArtwork,
                    autoAdvance = canSwitch && showGoogle,
                )
                Column(
                    Modifier.padding(horizontal = 24.dp).widthIn(max = 336.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        BrinkAppMark(36.dp)
                        Text(stringResource(R.string.brink_design_welcome), Modifier.weight(1f, fill = false).semantics { heading() },
                            style = MaterialTheme.typography.headlineLargeEmphasized.copy(fontWeight = FontWeight.Bold),
                            textAlign = TextAlign.Center)
                    }
                    Text(stringResource(R.string.brink_design_welcome_detail), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
            Column(
                Modifier.padding(start = 24.dp, top = 24.dp, end = 24.dp).widthIn(max = 336.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small),
            ) {
                account.account?.let { google ->
                    Text(google.name.ifBlank { google.email }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    if (google.name.isNotBlank()) {
                        Text(google.email, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                }
                account.message?.takeUnless { applePending || appleState.signedIn }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center)
                }
                if (cloud != null) {
                    if (checkingCloud) BrinkLoadingIndicator()
                    Text(stringResource(cloud.label), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
                Column(verticalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    if (showGoogle) {
                        BrinkGoogleSignInButton(Modifier.fillMaxWidth(),
                            label = stringResource(if (account.busy) R.string.brink_onboarding_signing_in else R.string.brink_onboarding_google),
                            enabled = canSwitch, minHeight = 52.dp, shapes = googleShapes,
                            textStyle = MaterialTheme.typography.labelLargeEmphasized,
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White,
                                contentColor = MaterialTheme.colorScheme.onSurface),
                            onClick = onSignIn)
                    }
                    BrinkAppleAccessControls(Modifier.fillMaxWidth(), enabled = !account.busy, signInOnly = true,
                        signInButtonShapes = appleShapes, onSignInStarted = onStartAppleSignIn)
                }
                // Apple on an Android phone needs a reason: it carries Brink+ and the library over from iPhone.
                if (connectProviders) {
                    Text(stringResource(R.string.brink_apple_access_reason), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                when {
                    checkingCloud -> TextButton(onClick = onContinue, enabled = canSwitch, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_sync_continue_offline), textAlign = TextAlign.Center)
                    }
                    !showGoogle -> OnboardingContinue(enabled = canSwitch, onClick = onContinue)
                    else -> TextButton(onClick = onContinue, enabled = canSwitch,
                        modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_onboarding_guest), textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingIntro(decorative: Boolean, onContinue: () -> Unit) {
    val title = stringResource(R.string.brink_onboarding_intro_title)
    val detail = stringResource(R.string.brink_onboarding_intro_detail)
    val script = "$title\n\n$detail"
    val tapToContinue = stringResource(R.string.brink_onboarding_tap_to_continue)
    var typed by rememberSaveable(script) { mutableIntStateOf(if (decorative) 0 else script.length) }
    LaunchedEffect(script, decorative) {
        if (!decorative || (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) == 0f) typed = script.length
        while (typed < script.length) {
            delay(16)
            typed = (typed + 2).coerceAtMost(script.length)
        }
    }
    val typingComplete = typed == script.length
    val introStyle = MaterialTheme.typography.displaySmallEmphasized.copy(fontSize = 42.sp, lineHeight = 46.sp)
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().clickable(enabled = typingComplete, role = Role.Button,
            onClickLabel = tapToContinue, onClick = onContinue).verticalScroll(rememberScrollState()).padding(BrinkSpacing.gutter),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.gutter)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                BrinkAppMark(28.dp)
                Text(stringResource(R.string.brink_onboarding_brand), style = MaterialTheme.typography.titleSmall)
            }
            Column(Modifier.clearAndSetSemantics { contentDescription = script; heading() },
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                Text(title.take(typed.coerceAtMost(title.length)), style = introStyle)
                Text(detail.take((typed - title.length - 2).coerceIn(0, detail.length)), style = introStyle)
            }
        }
        if (typingComplete) TextButton(onClick = onContinue, shapes = ButtonDefaults.shapes(),
            modifier = Modifier.padding(start = BrinkSpacing.large, bottom = BrinkSpacing.medium)) {
            Text(tapToContinue)
            Spacer(Modifier.width(BrinkSpacing.medium))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun OnboardingImportProgress(title: String, progress: BrinkSubscriptionImportProgress?, cancel: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            if (progress?.running == true && progress.total > 0) {
                LinearWavyProgressIndicator(progress = { progress.processed.toFloat() / progress.total }, Modifier.fillMaxWidth())
                Text(stringResource(R.string.brink_onboarding_import_progress, progress.processed, progress.total))
                Text(stringResource(R.string.brink_onboarding_import_summary, progress.added, progress.alreadyFollowed, progress.failed),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            } else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        OnboardingActions { OutlinedButton(onClick = cancel, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.brink_onboarding_cancel))
        } }
    }
}

@Composable
private fun OnboardingTopics(model: BrinkViewModel, topics: List<String>, decorative: Boolean, onToggle: (String) -> Unit, onContinue: () -> Unit) {
    val permits = remember { Semaphore(2) }
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = if (maxWidth < 336.dp || LocalDensity.current.fontScale >= 1.4f) 1 else 2
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), contentPadding = PaddingValues(BrinkSpacing.large),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnboardingHeading(stringResource(R.string.brink_onboarding_topics), stringResource(R.string.brink_onboarding_topics_detail))
                }
                items(BrinkOnboardingPolicy.topics, key = BrinkOnboardingTopic::name) { topic ->
                    val covers by produceState(emptyList<Show>(), topic, decorative) {
                        if (decorative) value = permits.withPermit { model.onboardingTopicShows(topic).take(3) }
                    }
                    val selected = topic.name in topics
                    val colors = MaterialTheme.colorScheme
                    Surface(selected = selected, onClick = { onToggle(topic.name) }, shape = MaterialTheme.shapes.extraLarge,
                        color = if (selected) colors.inverseSurface else colors.surfaceContainer,
                        contentColor = if (selected) colors.inverseOnSurface else colors.onSurface) {
                        Column(Modifier.fillMaxWidth().heightIn(min = 116.dp).padding(BrinkSpacing.large),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                                Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.CenterStart) {
                                    if (covers.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(-BrinkSpacing.medium)) {
                                        covers.forEachIndexed { index, show ->
                                            OnboardingCover(show, Modifier.size(34.dp).graphicsLayer { rotationZ = (index - 1) * 9f })
                                        }
                                    } else Icon(Icons.Default.Headphones, null, Modifier.size(27.dp))
                                }
                                if (selected) Icon(Icons.Default.Check, null, Modifier.align(Alignment.Top).size(18.dp))
                            }
                            Text(topic.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        val remaining = (BrinkOnboardingPolicy.Minimum - topics.size).coerceAtLeast(0)
        OnboardingActions {
            OnboardingContinue(
                label = if (remaining != 0) pluralStringResource(R.plurals.brink_onboarding_pick_more, remaining, remaining)
                    else stringResource(R.string.brink_ui_continue_31fbef),
                enabled = remaining == 0, onClick = onContinue)
        }
    }
}

@Composable
private fun OnboardingSuggestions(
    model: BrinkViewModel,
    topics: List<String>,
    followed: Set<String>,
    picks: List<String>,
    enabled: Boolean,
    saving: Boolean,
    progress: BrinkSubscriptionImportProgress,
    onToggle: (String) -> Unit,
    onImport: () -> Unit,
    onSave: () -> Unit,
    onLeave: () -> Unit,
    onCancel: () -> Unit,
) {
    if (saving) {
        OnboardingImportProgress(stringResource(R.string.brink_onboarding_saving), progress, onCancel)
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedTopics = remember(topics) { BrinkOnboardingPolicy.topics.filter { it.name in topics } }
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
                    async { shelves[topic.name] = model.onboardingTopicShows(topic) }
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
        results = try { model.searchOnboardingShows(term) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
        searching = false
    }

    val remaining = BrinkOnboardingPolicy.remaining(followed, picks)
    val chartCandidates by remember { derivedStateOf { shelves.values.flatten() } }
    val leave = BrinkOnboardingPolicy.canContinueWithCurrentLibrary(loading || searching, followed, chartCandidates + results, picks)
    val selected = remember(followed, picks) { followed + picks }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(BrinkSpacing.large),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
            item("heading") {
                OnboardingTextAndAction(text = { modifier ->
                    OnboardingHeading(stringResource(R.string.brink_onboarding_suggestions),
                        stringResource(R.string.brink_onboarding_suggestions_detail), modifier)
                }) {
                    TextButton(onClick = onImport, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_onboarding_import_action))
                    }
                }
            }
            item("search") {
                OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    label = { Text(stringResource(R.string.brink_onboarding_search)) },
                    trailingIcon = if (query.isBlank()) null else { {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.brink_onboarding_clear_search)) }
                    } })
            }
            if (query.trim().length >= 2) {
                if (offline) item("search-offline") { BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true) }
                else if (searching) item("search-progress") { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
                else if (results.isEmpty()) item("search-empty") {
                    EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4),
                        Icons.Default.Search, BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_onboarding_clear_search)) { query = "" }
                    }
                }
                else item("search-results") {
                    OnboardingShelf(stringResource(R.string.brink_onboarding_results), results, followed, selected, enabled, onToggle)
                }
            }
            items(selectedTopics, key = BrinkOnboardingTopic::name) { topic ->
                val shows = shelves[topic.name]
                if (!shows.isNullOrEmpty()) {
                    OnboardingShelf(stringResource(R.string.brink_onboarding_top_chart, topic.name), shows, followed, selected, enabled,
                        onToggle, onMore = { expanded = topic.name })
                }
            }
            if (loading) item("suggestions-progress") { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
            if (leave && query.trim().length < 2) item("suggestions-empty") {
                if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true)
                else EmptyCollection(stringResource(R.string.brink_empty_onboarding_unavailable),
                    stringResource(R.string.brink_empty_onboarding_support), Icons.Default.Podcasts, compact = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_onboarding_retry), Icons.Default.Refresh) { reload++ }
                }
            }
        }
        OnboardingActions {
            OnboardingContinue(
                label = if (remaining > 0) pluralStringResource(R.plurals.brink_onboarding_follow_more, remaining, remaining)
                    else stringResource(R.string.brink_ui_continue_31fbef),
                enabled = enabled && remaining == 0, onClick = onSave)
            if (leave) TextButton(onClick = onLeave, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (followed.isEmpty()) R.string.brink_onboarding_continue_empty else R.string.brink_onboarding_continue_library),
                    textAlign = TextAlign.Center)
            }
        }
    }
    selectedTopics.firstOrNull { it.name == expanded }?.let { topic ->
        val shows by produceState(shelves[topic.name].orEmpty(), topic) { value = model.onboardingTopicShows(topic, expanded = true) }
        AlertDialog(onDismissRequest = { expanded = null },
            title = { Text(stringResource(R.string.brink_onboarding_top_chart, topic.name)) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    items(shows, key = Show::feedUrl) { show ->
                        ListItem(headlineContent = { Text(show.title) }, supportingContent = { Text(show.publisher) },
                            leadingContent = { OnboardingCover(show, Modifier.size(44.dp)) },
                            trailingContent = { Checkbox(show.feedUrl in selected, onCheckedChange = { onToggle(show.feedUrl) },
                                enabled = enabled && show.feedUrl !in followed) })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { expanded = null }) { Text(stringResource(R.string.brink_onboarding_done)) } })
    }
}

@Composable
private fun OnboardingShelf(
    title: String, shows: List<Show>, followed: Set<String>, selected: Set<String>, enabled: Boolean,
    onToggle: (String) -> Unit, onMore: (() -> Unit)? = null,
) {
    val largeText = LocalDensity.current.fontScale >= 1.4f
    val cardWidth = if (largeText) 152.dp else 120.dp
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        if (onMore == null) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        } else {
            OnboardingTextAndAction(text = { modifier ->
                Text(title, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            }) {
                TextButton(onClick = onMore, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_onboarding_see_all))
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            items(shows, key = Show::feedUrl) { show ->
                val chosen = show.feedUrl in selected
                Surface(selected = chosen, onClick = { onToggle(show.feedUrl) }, enabled = enabled && show.feedUrl !in followed,
                    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.width(cardWidth).padding(BrinkSpacing.medium), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                        Box {
                            OnboardingCover(show, Modifier.size(cardWidth - BrinkSpacing.large))
                            if (chosen) Surface(Modifier.align(Alignment.BottomEnd).padding(BrinkSpacing.small),
                                shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface,
                                contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
                                Icon(Icons.Default.Check, stringResource(R.string.brink_onboarding_following),
                                    Modifier.padding(BrinkSpacing.small).size(16.dp))
                            }
                        }
                        val titleLines = if (largeText) 3 else 2
                        Text(show.title, maxLines = titleLines, minLines = titleLines,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingSetup(library: BrinkState, decorative: Boolean, onDone: () -> Unit) {
    val finish by rememberUpdatedState(onDone)
    val progress = remember { Animatable(0f) }
    val covers by produceState(emptyList<Show>(), library.followed, decorative) {
        if (decorative) value = withContext(Dispatchers.Default) {
            library.shows.asSequence().filter { it.id in library.followed }.take(BrinkOnboardingPolicy.SetupCoverLimit).toList()
        }
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(decorative) {
        if (decorative && (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f) {
            delay(280)
            progress.animateTo(1f, spatial)
            delay(130)
        }
        finish()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(192.dp), contentAlignment = Alignment.Center) {
            BrinkAppMark()
            covers.forEachIndexed { index, show ->
                val angle = 2.0 * kotlin.math.PI * index / covers.size
                OnboardingCover(show, Modifier.size(44.dp).graphicsLayer {
                    val fraction = 1f - progress.value
                    translationX = kotlin.math.cos(angle).toFloat() * 65.dp.toPx() * fraction
                    translationY = kotlin.math.sin(angle).toFloat() * 65.dp.toPx() * fraction
                    scaleX = fraction
                    scaleY = fraction
                    alpha = fraction
                })
            }
        }
        Text(stringResource(R.string.brink_onboarding_setup), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        TextButton(onClick = finish, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_onboarding_start)) }
    }
}

@Composable
private fun OnboardingCover(show: Show, modifier: Modifier = Modifier) {
    Box(modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center) {
        if (show.artworkUrl.isBlank()) {
            Image(painterResource(show.artwork), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else AsyncImage(show.artworkUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun BrinkAppMark(size: Dp = 84.dp) {
    // The launcher icon's own layers, showing what a launcher shows: the middle 72 dp of the 108 dp canvas.
    Box(Modifier.size(size).clip(RoundedCornerShape(size * .225f)), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.requiredSize(size * 1.5f))
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(size * 1.5f))
    }
}

@Composable
internal fun OnboardingHeading(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun OnboardingTextAndAction(text: @Composable (Modifier) -> Unit, action: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.4f) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                text(Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.End)) { action() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                text(Modifier.weight(1f))
                action()
            }
        }
    }
}

@Composable
internal fun OnboardingActions(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small), content = content)
}

@Composable
private fun OnboardingContinue(label: String = stringResource(R.string.brink_ui_continue_31fbef), enabled: Boolean = true, onClick: () -> Unit) {
    PrimaryAction(label, Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth(), enabled, onClick = onClick)
}
