@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.icu.text.BreakIterator
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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

internal data class BrinkOnboardingLanguage(val code: String, val searchName: String, val storefront: String) {
    companion object {
        fun from(locale: java.util.Locale): BrinkOnboardingLanguage {
            // The directory requires a storefront. Infer it solely from language and script,
            // ignoring the device country, network, SIM and Discover preference.
            val language = java.util.Locale.Builder().setLanguage(locale.language).setScript(locale.script).build()
            val likely = android.icu.util.ULocale.addLikelySubtags(android.icu.util.ULocale.forLocale(language))
            val code = language.language.ifEmpty { "en" }
            val name = if (code == "en") "" else language.getDisplayLanguage(java.util.Locale.ENGLISH)
            return BrinkOnboardingLanguage(code, name, BrinkStorefrontCountry.storefront(likely.country) ?: "us")
        }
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
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val language = remember(locale) { BrinkOnboardingLanguage.from(locale) }
    val firstRunGoogleAccount = account.account.takeUnless { replay }
    var page by rememberSaveable { mutableStateOf(flow.firstPage(replay, firstRunGoogleAccount != null)) }
    var name by rememberSaveable {
        mutableStateOf(profile.displayName.ifBlank { firstRunGoogleAccount?.firstName.orEmpty().take(60) })
    }
    var topics by rememberSaveable {
        mutableStateOf<List<String>>(ArrayList(flow.allTopics.map(BrinkOnboardingTopic::name).filter { replay && it in profile.topics }))
    }
    val context = LocalContext.current
    val choices = remember(language, context, profile.topics, topics) {
        flow.topicsFor(language.code, profile.topics + topics).map { topic ->
            topic.copy(query = flow.directoryQuery(topic, language.searchName, brinkTopicLabel(context, topic.name)))
        }
    }
    var picks by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var importFromSuggestions by rememberSaveable { mutableStateOf(false) }
    var showingScreenshots by rememberSaveable { mutableStateOf(false) }
    /** The topic whose full chart Suggestions shows as its own page, over the shelves. */
    var seeAll by rememberSaveable { mutableStateOf<String?>(null) }
    var finishing by remember { mutableStateOf(false) }
    var followFailure by rememberSaveable { mutableStateOf(false) }
    var skippedFollows by rememberSaveable { mutableStateOf(false) }
    val stage by model.onboardingImport.collectAsStateWithLifecycle()
    val savingPicks = when (val save = stage) {
        is BrinkOnboardingImport.Applying -> save.kind == BrinkOnboardingImportKind.Picks
        is BrinkOnboardingImport.Done -> save.kind == BrinkOnboardingImportKind.Picks
        else -> false
    }
    val displayPage = when {
        importFromSuggestions -> BrinkOnboardingPage.Import
        savingPicks -> BrinkOnboardingPage.Setup
        else -> page
    }
    val busy = savingPicks || stage is BrinkOnboardingImport.Reading || stage is BrinkOnboardingImport.ReadingScreenshots ||
        stage is BrinkOnboardingImport.Applying || finishing
    val ready = library.loaded && !library.restoring && !library.loadFailed && !profile.loading
    val followed by produceState(emptySet<String>(), page, library.followed, ready) {
        if (ready && (page == BrinkOnboardingPage.Suggestions || page == BrinkOnboardingPage.Setup)) {
            value = model.onboardingFollowedFeeds()
        }
    }

    fun go(next: BrinkOnboardingPage) {
        haptic(false)
        focus.clearFocus()
        showingScreenshots = false
        seeAll = null
        page = next
    }

    fun finish() {
        if (finishing || !ready || !flow.canFinish(replay, followed.size, skippedFollows)) return
        finishing = true
        haptic(true)
        val savedTopics = flow.mergeTopics(profile.topics, topics, replay, choices)
        extras.completeOnboarding(name, savedTopics, onComplete)
    }

    fun back() {
        when {
            busy -> Unit
            stage != BrinkOnboardingImport.Idle -> model.cancelOnboardingImport()
            showingScreenshots -> showingScreenshots = false
            importFromSuggestions -> importFromSuggestions = false
            seeAll != null && page == BrinkOnboardingPage.Suggestions -> seeAll = null
            else -> flow.back(page, replay)?.let(::go) ?: onDismiss?.invoke()
        }
    }

    val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val topShows by key(language) {
        produceState(emptyList<Show>(), page, offline, library.loaded) {
            if (page == BrinkOnboardingPage.Welcome && library.loaded && !offline) {
                value = try {
                    model.onboardingWelcomeShows(language)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }
    }
    var advanceAfterSignIn by rememberSaveable { mutableStateOf(false) }
    val signIn = rememberBrinkGoogleSignIn("onboarding") { google ->
        if (name.isBlank()) name = google.firstName.take(60)
        advanceAfterSignIn = page == BrinkOnboardingPage.Welcome
    }
    LaunchedEffect(advanceAfterSignIn, recovery, page) {
        if (!advanceAfterSignIn || recovery.pending) return@LaunchedEffect
        advanceAfterSignIn = false
        if (page == BrinkOnboardingPage.Welcome && (recovery == BrinkSignInRecovery.NoBackup ||
                recovery == BrinkSignInRecovery.Current || recovery == BrinkSignInRecovery.Restored)) {
            page = BrinkOnboardingPage.Intro
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::readOnboardingOpml)
    }
    val chooseScreenshots = rememberBrinkScreenshotPicker(model, language)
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
                else {
                    val persisted = model.onboardingFollowedFeeds()
                    go(if (flow.canFinish(replay, persisted.size)) BrinkOnboardingPage.Setup else BrinkOnboardingPage.Suggestions)
                }
            }
            BrinkOnboardingImportKind.CurrentLibrary -> finish()
            BrinkOnboardingImportKind.Picks -> {
                val persisted = model.onboardingFollowedFeeds()
                picks = ArrayList(picks.filterNot { it in persisted })
                if (persisted.isNotEmpty()) go(BrinkOnboardingPage.Setup)
                else followFailure = true
            }
        }
        model.cancelOnboardingImport()
    }
    LaunchedEffect(profile.error) {
        if (profile.error != null) finishing = false
    }
    val showBack = onboardingHasTopBar(displayPage)
    BackHandler(enabled = showBack || busy) { back() }

    // Onboarding is light throughout, whatever the system theme.
    val lightColors = monochromeColors(false)
    val colors = lightColors
    BrinkSystemBars(colors.background)
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalBrinkDarkTheme provides false) {
            Surface(Modifier.fillMaxSize(), color = colors.background,
                contentColor = colors.onBackground) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val stageError = stage as? BrinkOnboardingImport.Failed
                    val errorText = profile.error?.let { stringResource(it) } ?: stageError?.let { it.notice?.resolve(LocalContext.current) ?: stringResource(R.string.brink_onboarding_error) }
                        ?: if (followFailure) stringResource(R.string.brink_onboarding_no_feeds_saved) else null
                    // The window is the column's parent so the two pickers can scroll edge to edge; the other pages
                    // and the error row keep to the centred onboarding column.
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                    val gutter = ((maxWidth - BrinkLayout.ONBOARDING_MAX) / 2).coerceAtLeast(0.dp)
                    val column = Modifier.wrapContentWidth().widthIn(max = BrinkLayout.ONBOARDING_MAX).fillMaxWidth()
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        val offset = with(LocalDensity.current) { BrinkTransitionMotion.SlideDistance.roundToPx() }
                        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        // The error row below takes the bottom inset while it shows.
                        val pageInsets = if (errorText == null) Modifier
                            else Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                        val simpleNavigation = rememberBrinkDeviceProfile().simpleNavigation
                        val pageMotion = brinkPageMotion()
                        AnimatedContent(displayPage, Modifier.weight(1f).fillMaxWidth().then(pageInsets), label = "Onboarding page", transitionSpec = {
                            val direction = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
                            if (simpleNavigation) brinkSimplePage(direction) else brinkPageSlide(pageMotion, direction * offset)
                        }) { shown ->
                            // Each page keeps to the safe area below the floating back button, except the two pickers, which
                            // scroll edge to edge under the system bars and the back button and pad themselves.
                            val belowBar = if (onboardingHasTopBar(shown)) OnboardingTopBarHeight else 0.dp
                            val edgeToEdge = shown == BrinkOnboardingPage.Topics || shown == BrinkOnboardingPage.Suggestions
                            Box(if (edgeToEdge) Modifier.fillMaxSize()
                                else Modifier.fillMaxSize().then(column).safeDrawingPadding().padding(top = belowBar)) {
                            CompositionLocalProvider(LocalOnboardingGutter provides if (edgeToEdge) gutter else 0.dp) {
                            when (shown) {
                                BrinkOnboardingPage.Welcome -> MaterialTheme(colorScheme = lightColors) {
                                    CompositionLocalProvider(
                                        LocalBrinkDarkTheme provides false,
                                        LocalContentColor provides lightColors.onBackground,
                                    ) {
                                        OnboardingWelcome(
                                            account = account,
                                            onSignIn = signIn,
                                            onStartAppleSignIn = accounts::dismissMessage,
                                            recovery = recovery.takeUnless { it == BrinkSignInRecovery.Off || account.account == null },
                                            topShows = topShows,
                                            onRetryBackup = { accounts.retryBackupCheck("onboarding") },
                                        ) {
                                            if (name.isBlank()) name = account.account?.firstName.orEmpty().take(60)
                                            go(BrinkOnboardingPage.Intro)
                                        }
                                    }
                                }
                                BrinkOnboardingPage.Intro -> MaterialTheme(colorScheme = lightColors) {
                                    CompositionLocalProvider(LocalContentColor provides lightColors.onBackground) {
                                        // iPhone: the intro offers the feature walkthrough, except on foldables and wide windows.
                                        val narrow = LocalBrinkFoldingFeature.current == null &&
                                            brinkWindowSizeDp().width < 600
                                        var walkthrough by rememberSaveable { mutableStateOf(false) }
                                        OnboardingIntro(animate = decorative, active = displayPage == shown,
                                            onWalkthrough = if (narrow && !replay) ({ walkthrough = true }) else null) { go(BrinkOnboardingPage.Import) }
                                        if (walkthrough) BrinkOnboardingWalkthrough { walkthrough = false }
                                    }
                                }
                                BrinkOnboardingPage.Import -> MaterialTheme(colorScheme = lightColors) {
                                    CompositionLocalProvider(
                                        LocalBrinkDarkTheme provides false,
                                        LocalContentColor provides lightColors.onBackground,
                                    ) {
                                        BrinkOnboardingImportScreen(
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
                                                chooseScreenshots()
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
                                    }
                                }
                                BrinkOnboardingPage.Topics -> MaterialTheme(colorScheme = lightColors) {
                                    CompositionLocalProvider(
                                        LocalBrinkDarkTheme provides false,
                                        LocalContentColor provides lightColors.onBackground,
                                    ) {
                                        OnboardingTopics(
                                            language = language,
                                            choices = choices,
                                            model = model,
                                            topics = topics,
                                            decorative = decorative,
                                            onToggle = { topic ->
                                                haptic(false)
                                                topics = ArrayList(if (topic in topics) topics - topic else topics + topic)
                                            },
                                            onContinue = { go(BrinkOnboardingPage.Suggestions) },
                                        )
                                    }
                                }
                                BrinkOnboardingPage.Suggestions -> key(language) {
                                    OnboardingSuggestions(
                                        language = language,
                                        choices = choices,
                                        model = model,
                                        topics = topics,
                                        replay = replay,
                                        followed = followed,
                                        picks = picks,
                                        enabled = ready && !busy,
                                        seeAll = seeAll,
                                        onSeeAll = { seeAll = it },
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
                                            focus.clearFocus()
                                            followFailure = false
                                            if (urls.isEmpty()) go(BrinkOnboardingPage.Setup)
                                            else model.saveOnboardingFollows(urls, BrinkOnboardingImportKind.Picks)
                                        },
                                        onLeave = if (replay) ({
                                            val urls = picks.filterNot { it in followed }
                                            if (urls.isEmpty()) finish()
                                            else model.saveOnboardingFollows(urls, BrinkOnboardingImportKind.CurrentLibrary)
                                        }) else null,
                                        onSkipFollows = {
                                            followFailure = false
                                            skippedFollows = true
                                            val urls = picks.filterNot { it in followed }
                                            if (urls.isEmpty()) go(BrinkOnboardingPage.Setup)
                                            else model.saveOnboardingFollows(urls, BrinkOnboardingImportKind.Picks)
                                        },
                                    )
                                }
                                BrinkOnboardingPage.Setup -> OnboardingSetup(
                                    library, language.code, decorative, committed = page == BrinkOnboardingPage.Setup && ready &&
                                        flow.canFinish(replay, followed.size, skippedFollows),
                                ) { finish() }
                            }
                            }
                            }
                        }
                        if (errorText != null) {
                            Row(column
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                                .padding(horizontal = BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                Text(errorText, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                                IconButton(onClick = { followFailure = false; model.cancelOnboardingImport() }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(BrinkSymbols.Close, stringResource(R.string.brink_onboarding_dismiss))
                                }
                            }
                        }
                    }
                    }
                    if (showBack) {
                        OnboardingTopBar(close = replay && page == BrinkOnboardingPage.Topics && !importFromSuggestions,
                            enabled = !busy, onBack = ::back,
                            modifier = Modifier.widthIn(max = BrinkLayout.ONBOARDING_MAX).fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)))
                    }
                }
            }
        }
    }
}

internal val OnboardingTopBarHeight = 56.dp

/** Space beside the centred onboarding column on wide windows, for the edge-to-edge picker pages to pad by. */
internal val LocalOnboardingGutter = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

private fun onboardingHasTopBar(page: BrinkOnboardingPage) = page != BrinkOnboardingPage.Welcome && page != BrinkOnboardingPage.Setup

/** Floats over the pages, so it passes touches through everywhere but the button. */
@Composable
private fun OnboardingTopBar(close: Boolean, enabled: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.heightIn(min = OnboardingTopBarHeight).padding(horizontal = BrinkSpacing.space200),
        verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = onBack, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
            Icon(if (close) BrinkSymbols.Close else BrinkSymbols.ArrowBack,
                stringResource(if (close) R.string.brink_onboarding_dismiss else R.string.brink_ui_back_76900f))
        }
    }
}

@Composable
private fun OnboardingWelcome(
    account: AccountState,
    onSignIn: () -> Unit,
    onStartAppleSignIn: () -> Unit,
    recovery: BrinkSignInRecovery?,
    topShows: List<Show>,
    onRetryBackup: () -> Unit,
    onContinue: () -> Unit,
) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    val applePending = BuildConfig.APPLE_SIGN_IN_ENABLED && (appleState.busy || appleState.waitingForBrowser)
    val canSwitch = !account.busy && !applePending
    val checkingCloud = recovery?.pending == true
    val showGoogle = account.account == null && !appleState.signedIn
    val connectProviders = BuildConfig.APPLE_SIGN_IN_ENABLED && showGoogle && !appleState.waitingForBrowser
    val pressedShape = RoundedCornerShape(16.dp)
    // Google comes first on Android; Apple follows for people moving from Brink on iPhone.
    val googleShapes = if (connectProviders) {
        ButtonDefaults.shapes(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 8.dp, bottomEnd = 8.dp), pressedShape)
    } else ButtonDefaults.shapes()
    val appleShapes = if (connectProviders) {
        ButtonDefaults.shapes(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 26.dp, bottomEnd = 26.dp), pressedShape)
    } else ButtonDefaults.shapes()
    Column(Modifier.fillMaxSize().padding(vertical = BrinkSpacing.space300), horizontalAlignment = Alignment.CenterHorizontally) {
        // The covers take the height the copy and buttons leave. On the shortest phones they give way and the copy scrolls.
        BrinkWelcomeCollage(topShows, Modifier.weight(1f).fillMaxWidth())
        Column(
            Modifier.widthIn(max = 432.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = BrinkSpacing.space400),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.padding(horizontal = BrinkSpacing.space300).widthIn(max = 336.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space150),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                ) {
                    Text(stringResource(R.string.brink_design_welcome), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLargeEmphasized,
                        textAlign = TextAlign.Center)
                    Text(stringResource(R.string.brink_design_welcome_detail), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                BrinkLanguageSettings(enabled = canSwitch)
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
                if (recovery != null) {
                    if (checkingCloud) BrinkLoadingIndicator()
                    Text(stringResource(recovery.label), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
                Column(verticalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    if (showGoogle) {
                        BrinkGoogleSignInButton(Modifier.fillMaxWidth(),
                            label = stringResource(if (account.busy) R.string.brink_onboarding_signing_in else R.string.brink_onboarding_google),
                            enabled = canSwitch, minHeight = 52.dp, shapes = googleShapes,
                            textStyle = MaterialTheme.typography.labelLargeEmphasized,
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.Black,
                                contentColor = Color.White),
                            onClick = onSignIn)
                    }
                    if (BuildConfig.APPLE_SIGN_IN_ENABLED && account.account == null) {
                        BrinkAppleAccessControls(Modifier.fillMaxWidth(), enabled = !account.busy, signInOnly = true,
                            signInButtonShapes = appleShapes, onSignInStarted = onStartAppleSignIn)
                    }
                }
                // Apple on an Android phone needs a reason: it carries Brink+ and the library over from iPhone.
                if (connectProviders) {
                    Text(stringResource(R.string.brink_apple_access_reason), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                if (recovery?.canRetry == true) {
                    TextButton(onClick = onRetryBackup, enabled = canSwitch, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_sync_recovery_retry))
                    }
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
private fun OnboardingIntro(animate: Boolean, active: Boolean, onWalkthrough: (() -> Unit)? = null, onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.space300),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                BrinkAppMark(28.dp)
                Text(stringResource(R.string.brink_onboarding_brand), style = MaterialTheme.typography.titleSmall)
            }
            val intro = stringResource(R.string.brink_onboarding_intro_title) + "\n\n" +
                stringResource(R.string.brink_onboarding_intro_detail)
            OnboardingTypedIntro(intro, animate, active)
            if (onWalkthrough != null) TextButton(onClick = onWalkthrough, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_p15_ex_walk_open))
            }
        }
        OnboardingActions { OnboardingContinue(onClick = onContinue) }
    }
}

private val IntroEmphasis = Regex("\\b(podcasts|listen|better|save important moments|discover)\\b", RegexOption.IGNORE_CASE)

@Composable
private fun OnboardingTypedIntro(copy: String, animate: Boolean, active: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val touchExploration = LocalBrinkAssistiveNavigation.current
    val feedback = LocalBrinkFeedback.current
    val characterEnds = remember(copy) {
        val characters = BreakIterator.getCharacterInstance().apply { setText(copy) }
        generateSequence { characters.next().takeUnless { it == BreakIterator.DONE } }.toList()
    }
    var revealed by rememberSaveable(copy) { mutableIntStateOf(0) }
    LaunchedEffect(copy, animate, active, touchExploration, lifecycle) {
        if (!active) return@LaunchedEffect
        val motionScale = coroutineContext[MotionDurationScale]
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (revealed >= characterEnds.size) return@repeatOnLifecycle
            for (index in revealed until characterEnds.size) {
                if (!animate || touchExploration || motionScale?.scaleFactor == 0f) {
                    revealed = characterEnds.size
                    return@repeatOnLifecycle
                }
                val character = copy[characterEnds.getOrElse(index - 1) { 0 }]
                val punctuation = character == '.' || character == ','
                revealed = index + 1
                if (punctuation) feedback(BrinkHaptic.Press)
                else if (index % 6 == 0) feedback(BrinkHaptic.Selection)
                delay(when (character) {
                    ' ' -> 28L
                    '\n' -> 220L
                    '.', ',' -> 180L
                    else -> 34L
                })
            }
            feedback(BrinkHaptic.Confirm)
        }
    }
    val fullCopy = remember(copy) { AnnotatedString(copy) }
    val emphasis = remember(copy) { IntroEmphasis.findAll(copy).map { it.range }.toList() }
    val ink = MaterialTheme.colorScheme.onSurface
    val end = if (animate && !touchExploration) characterEnds.getOrElse(revealed - 1) { 0 } else copy.length
    // Keep the complete text in layout so lines don't reflow during the reveal.
    Text(
        text = buildAnnotatedString {
            append(copy)
            emphasis.forEach { addStyle(SpanStyle(color = ink), it.first, it.last + 1) }
            if (end < copy.length) addStyle(SpanStyle(color = Color.Transparent), end, copy.length)
        },
        modifier = Modifier.clearAndSetSemantics { heading(); text = fullCopy },
        style = MaterialTheme.typography.displayMediumEmphasized,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun OnboardingImportProgress(title: String, progress: BrinkSubscriptionImportProgress?, cancel: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMediumEmphasized)
            if (progress?.running == true && progress.total > 0) {
                // The shared progress keeps the wave off on low-RAM phones, as everywhere else in the app.
                BrinkLinearProgress(Modifier.fillMaxWidth(), progress = { progress.processed.toFloat() / progress.total })
                Text(stringResource(R.string.brink_onboarding_import_progress, progress.processed, progress.total))
                Text(stringResource(R.string.brink_onboarding_import_summary, progress.added, progress.alreadyFollowed, progress.failed),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                BrinkOpmlSkippedSummary(progress.duplicates, progress.invalid)
            } else BrinkLinearProgress(Modifier.fillMaxWidth())
        }
        OnboardingActions { OutlinedButton(onClick = cancel, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.brink_onboarding_cancel))
        } }
    }
}

@Composable
internal fun BrinkOpmlSkippedSummary(duplicates: Int, invalid: Int) {
    if (duplicates > 0) Text(stringResource(R.string.brink_opml_duplicates_skipped, duplicates))
    if (invalid > 0) Text(stringResource(R.string.brink_opml_invalid_skipped, invalid))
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
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized)
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun OnboardingActions(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50), content = content)
}

@Composable
internal fun OnboardingContinue(
    label: String = stringResource(R.string.brink_ui_continue_31fbef),
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    onClick: () -> Unit,
) {
    PrimaryAction(label, BrinkSymbols.ArrowForward, Modifier.fillMaxWidth(), enabled, colors = colors, onClick = onClick)
}
