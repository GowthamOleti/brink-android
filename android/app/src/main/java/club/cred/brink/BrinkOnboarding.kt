@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.icu.text.BreakIterator
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val firstRunGoogleAccount = account.account.takeUnless { replay }
    var page by rememberSaveable { mutableStateOf(flow.firstPage(replay, firstRunGoogleAccount != null)) }
    var name by rememberSaveable {
        mutableStateOf(profile.displayName.ifBlank { firstRunGoogleAccount?.firstName.orEmpty().take(60) })
    }
    var topics by rememberSaveable {
        mutableStateOf(ArrayList(flow.topics.map(BrinkOnboardingTopic::name).filter { replay && it in profile.topics }))
    }
    var picks by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var importFromSuggestions by rememberSaveable { mutableStateOf(false) }
    var showingScreenshots by rememberSaveable { mutableStateOf(false) }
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
        page = next
    }

    fun finish() {
        if (finishing || !ready || !flow.canFinish(replay, followed.size, skippedFollows)) return
        finishing = true
        haptic(true)
        val savedTopics = flow.mergeTopics(profile.topics, topics, replay)
        extras.completeOnboarding(name, savedTopics, onComplete)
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

    val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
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
                else {
                    val persisted = model.onboardingFollowedFeeds()
                    go(if (flow.canFinish(replay, persisted.size)) BrinkOnboardingPage.Setup else BrinkOnboardingPage.Suggestions)
                }
            }
            BrinkOnboardingImportKind.CurrentLibrary -> finish()
            BrinkOnboardingImportKind.Picks -> {
                val persisted = model.onboardingFollowedFeeds()
                picks = ArrayList(picks.filterNot { it in persisted })
                if (persisted.size >= flow.followTarget(replay) || skippedFollows && persisted.isNotEmpty()) go(BrinkOnboardingPage.Setup)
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
    val lightColors = monochromeColors(false)
    val colors = when (displayPage) {
        BrinkOnboardingPage.Welcome, BrinkOnboardingPage.Intro -> lightColors
        else -> darkColors
    }
    BrinkSystemBars(colors.background)
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background,
            contentColor = colors.onBackground) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.safeDrawingPadding().imePadding().brinkReadableWidth(BrinkLayout.ONBOARDING_MAX)) {
                    if (showBack) {
                        OnboardingTopBar(close = replay && page == BrinkOnboardingPage.Topics && !importFromSuggestions,
                            enabled = !busy, onBack = ::back)
                    }

                    val motion = MaterialTheme.motionScheme
                    val offset = with(LocalDensity.current) { 48.dp.roundToPx() }
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    AnimatedContent(displayPage, Modifier.weight(1f).fillMaxWidth(), label = "Onboarding page", transitionSpec = {
                        val direction = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
                        brinkPageSlide(motion, direction * offset)
                    }) { shown ->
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
                                        onRetryBackup = { accounts.retryBackupCheck("onboarding") },
                                    ) {
                                        if (name.isBlank()) name = account.account?.firstName.orEmpty().take(60)
                                        go(BrinkOnboardingPage.Intro)
                                    }
                                }
                            }
                            BrinkOnboardingPage.Intro -> MaterialTheme(colorScheme = lightColors) {
                                CompositionLocalProvider(LocalContentColor provides lightColors.onBackground) {
                                    OnboardingIntro(animate = decorative, active = displayPage == shown) { go(BrinkOnboardingPage.Import) }
                                }
                            }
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
                            BrinkOnboardingPage.Topics -> OnboardingTopics(
                                model = model,
                                topics = topics,
                                decorative = decorative,
                                onToggle = { topic ->
                                    haptic(false)
                                    topics = ArrayList(if (topic in topics) topics - topic else topics + topic)
                                },
                                canSkip = flow.offersTopicSkip(replay),
                                skipEnabled = !busy,
                                onSkip = { topics = arrayListOf(); go(BrinkOnboardingPage.Suggestions) },
                                onContinue = { go(BrinkOnboardingPage.Suggestions) },
                            )
                            BrinkOnboardingPage.Suggestions -> OnboardingSuggestions(
                                model = model,
                                topics = topics,
                                replay = replay,
                                followed = followed,
                                picks = picks,
                                enabled = ready && !busy,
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
                                    if (flow.remaining(followed, picks, flow.followTarget(replay)) != 0) return@OnboardingSuggestions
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
                            BrinkOnboardingPage.Setup -> OnboardingSetup(
                                library, decorative, committed = page == BrinkOnboardingPage.Setup && ready &&
                                    flow.canFinish(replay, followed.size, skippedFollows),
                            ) { finish() }
                        }
                    }
                    val stageError = stage as? BrinkOnboardingImport.Failed
                    val errorText = profile.error?.let { stringResource(it) } ?: stageError?.let { it.notice?.resolve(LocalContext.current) ?: it.detail ?: stringResource(R.string.brink_onboarding_error) }
                        ?: if (followFailure) stringResource(R.string.brink_onboarding_no_feeds_saved) else null
                    if (errorText != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Text(errorText, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = { followFailure = false; model.cancelOnboardingImport() }, shapes = IconButtonDefaults.shapes()) {
                                Icon(BrinkSymbols.Close, stringResource(R.string.brink_onboarding_dismiss))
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
    onRetryBackup: () -> Unit,
    onContinue: () -> Unit,
) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    val applePending = appleState.busy || appleState.waitingForBrowser
    val canSwitch = !account.busy && !applePending
    val checkingCloud = recovery?.pending == true
    val showGoogle = account.account == null && !appleState.signedIn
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
                .heightIn(min = viewportHeight).padding(vertical = BrinkSpacing.gutter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.section, Alignment.CenterVertically),
        ) {
            val markSize = (viewportHeight * .26f).coerceIn(88.dp, 180.dp)
            Image(
                painterResource(R.drawable.brink_welcome_mark), contentDescription = null,
                modifier = Modifier.size(markSize).clip(RoundedCornerShape(markSize * .225f)),
            )
            Column(
                Modifier.padding(horizontal = BrinkSpacing.gutter).widthIn(max = 336.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.brink_design_welcome), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLargeEmphasized.copy(fontWeight = FontWeight.Bold),
                        textAlign = TextAlign.Center)
                    Text(stringResource(R.string.brink_design_welcome_detail), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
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
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White,
                                contentColor = MaterialTheme.colorScheme.onSurface),
                            onClick = onSignIn)
                    }
                    if (account.account == null) {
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
private fun OnboardingIntro(animate: Boolean, active: Boolean, onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.gutter),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.gutter),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                BrinkAppMark(28.dp)
                Text(stringResource(R.string.brink_onboarding_brand), style = MaterialTheme.typography.titleSmall)
            }
            val intro = stringResource(R.string.brink_onboarding_intro_title) + "\n\n" +
                stringResource(R.string.brink_onboarding_intro_detail)
            OnboardingTypedIntro(intro, animate, active)
        }
        OnboardingActions { OnboardingContinue(onClick = onContinue) }
    }
}

private val IntroEmphasis = Regex("\\b(podcasts|listen|better|save important moments|discover)\\b", RegexOption.IGNORE_CASE)

@Composable
private fun OnboardingTypedIntro(copy: String, animate: Boolean, active: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val touchExploration = LocalContext.current.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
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
        style = MaterialTheme.typography.displayMediumEmphasized.copy(fontSize = 42.sp, lineHeight = 50.sp, fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun OnboardingImportProgress(title: String, progress: BrinkSubscriptionImportProgress?, cancel: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMediumEmphasized)
            if (progress?.running == true && progress.total > 0) {
                // The shared progress keeps the wave off on low-RAM phones, as everywhere else in the app.
                BrinkLinearProgress(Modifier.fillMaxWidth(), progress = { progress.processed.toFloat() / progress.total })
                Text(stringResource(R.string.brink_onboarding_import_progress, progress.processed, progress.total))
                Text(stringResource(R.string.brink_onboarding_import_summary, progress.added, progress.alreadyFollowed, progress.failed),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            } else BrinkLinearProgress(Modifier.fillMaxWidth())
        }
        OnboardingActions { OutlinedButton(onClick = cancel, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.brink_onboarding_cancel))
        } }
    }
}

@Composable
private fun OnboardingTopics(
    model: BrinkViewModel,
    topics: List<String>,
    decorative: Boolean,
    onToggle: (String) -> Unit,
    canSkip: Boolean,
    skipEnabled: Boolean,
    onSkip: () -> Unit,
    onContinue: () -> Unit,
) {
    val permits = remember { Semaphore(2) }
    OnboardingPicker(actions = {
        val remaining = (BrinkOnboardingPolicy.MinimumTopics - topics.size).coerceAtLeast(0)
        OnboardingContinue(
            label = if (remaining != 0) pluralStringResource(R.plurals.brink_onboarding_pick_more, remaining, remaining)
                else stringResource(R.string.brink_ui_continue_31fbef),
            enabled = remaining == 0, onClick = onContinue)
        if (canSkip) TextButton(onClick = onSkip, enabled = skipEnabled, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_onboarding_import_skip), textAlign = TextAlign.Center)
        }
    }) { modifier, padding ->
        BoxWithConstraints(modifier) {
            val columns = if (maxWidth < 336.dp || LocalDensity.current.fontScale >= 1.4f) 1 else 2
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), contentPadding = padding,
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
                    FilledTonalToggleButton(
                        checked = selected,
                        onCheckedChange = { onToggle(topic.name) },
                        modifier = Modifier.fillMaxWidth(),
                        shapes = FilledTonalToggleButtonDefaults.shapesFor(116.dp).copy(
                            shape = MaterialTheme.shapes.large,
                            pressedShape = MaterialTheme.shapes.medium,
                            checkedShape = MaterialTheme.shapes.extraLarge,
                        ),
                        colors = FilledTonalToggleButtonDefaults.colors(
                            containerColor = colors.surfaceContainer,
                            contentColor = colors.onSurface,
                            checkedContainerColor = colors.inverseSurface,
                            checkedContentColor = colors.inverseOnSurface,
                        ),
                        contentPadding = PaddingValues(BrinkSpacing.large),
                    ) {
                        Column(Modifier.fillMaxWidth().heightIn(min = 84.dp),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                                Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.CenterStart) {
                                    if (covers.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(-BrinkSpacing.medium)) {
                                        covers.forEachIndexed { index, show ->
                                            OnboardingCover(show, Modifier.size(34.dp).graphicsLayer { rotationZ = (index - 1) * 9f })
                                        }
                                    } else Icon(BrinkSymbols.Headphones, null, Modifier.size(27.dp))
                                }
                                if (selected) Icon(BrinkSymbols.Check, null, Modifier.align(Alignment.Top).size(18.dp))
                            }
                            Text(brinkTopicLabel(topic.name), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingPicker(
    actions: @Composable ColumnScope.() -> Unit,
    content: @Composable (Modifier, PaddingValues) -> Unit,
) {
    val density = LocalDensity.current
    var actionsHeight by remember { mutableIntStateOf(0) }
    val actionsInset = with(density) { actionsHeight.toDp() }
    val canBlur = Build.VERSION.SDK_INT >= 33 && rememberBrinkDeviceProfile().decorativeEffects
    val blur = if (canBlur) Modifier.blur {
        if (actionsInset > 0.dp && size.height > 0.dp) {
            val start = (1f - actionsInset / size.height).coerceIn(.01f, .99f)
            blurRadiusSpec = BlurRadiusSpec.verticalGradient(listOf(BlurStop(0f, 0.dp), BlurStop(start, 0.dp), BlurStop(1f, 18.dp)))
        }
    } else Modifier
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize()) {
        content(Modifier.fillMaxSize().then(blur), PaddingValues(
            start = BrinkSpacing.large, top = BrinkSpacing.large, end = BrinkSpacing.large,
            bottom = actionsInset + BrinkSpacing.large,
        ))
        // Fade the grid out above the actions, then stay opaque behind them. The scrim used to reach full colour only
        // at the bottom, so a disabled (translucent) Continue showed the tile labels underneath through its text.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { actionsHeight = it.height }
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, background.copy(alpha = .9f), background),
                    startY = 0f, endY = BrinkSpacing.gutter.toPx()))
            }
            .padding(top = BrinkSpacing.gutter)) {
            OnboardingActions(actions)
        }
    }
}

@Composable
private fun OnboardingSuggestions(
    model: BrinkViewModel,
    topics: List<String>,
    replay: Boolean,
    followed: Set<String>,
    picks: List<String>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onImport: () -> Unit,
    onSave: () -> Unit,
    onLeave: (() -> Unit)?,
    onSkipFollows: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedTopics = remember(topics) { BrinkOnboardingPolicy.suggestionTopics(topics) }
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

    val target = BrinkOnboardingPolicy.followTarget(replay)
    val remaining = BrinkOnboardingPolicy.remaining(followed, picks, target)
    val chartCandidates by remember { derivedStateOf { shelves.values.flatten() } }
    val leave = onLeave?.takeIf { BrinkOnboardingPolicy.canContinueWithCurrentLibrary(loading || searching, followed, chartCandidates + results, picks) }
        ?: onSkipFollows.takeIf { remaining > 0 &&
            BrinkOnboardingPolicy.offersFollowSkip(replay, offline, loading || searching, chartCandidates.isNotEmpty() || results.isNotEmpty()) }
    val selected = remember(followed, picks) { followed + picks }
    OnboardingPicker(actions = {
        if (!replay) OnboardingFollowProgress(target - remaining, target)
        OnboardingContinue(
            label = if (replay && remaining > 0) pluralStringResource(R.plurals.brink_onboarding_follow_more, remaining, remaining)
                else stringResource(R.string.brink_ui_continue_31fbef),
            enabled = enabled && remaining == 0, onClick = onSave)
        if (leave != null) TextButton(onClick = leave, enabled = enabled, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(if (followed.isEmpty()) R.string.brink_onboarding_continue_empty else R.string.brink_onboarding_continue_library),
                textAlign = TextAlign.Center)
        }
    }) { modifier, padding ->
        LazyColumn(modifier, contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
            item("heading") {
                OnboardingTextAndAction(text = { modifier ->
                    val detail = if (replay) stringResource(R.string.brink_onboarding_suggestions_detail)
                        else stringResource(R.string.brink_onboarding_follow_requirement, target)
                    OnboardingHeading(stringResource(R.string.brink_onboarding_suggestions), detail, modifier)
                }) {
                    TextButton(onClick = onImport, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_onboarding_import_action))
                    }
                }
            }
            item("search") {
                val searchLabel = stringResource(R.string.brink_onboarding_search)
                TextField(query, { query = it.take(200) }, singleLine = true, shape = CircleShape,
                    leadingIcon = { Icon(BrinkSymbols.Search, null) },
                    placeholder = { Text(searchLabel) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = searchLabel },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    trailingIcon = if (query.isBlank()) null else { {
                        IconButton(onClick = { query = "" }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_onboarding_clear_search)) }
                    } })
            }
            if (query.trim().length >= 2) {
                if (offline) item("search-offline") { BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true) }
                else if (searching) item("search-progress") { BrinkLinearProgress(Modifier.fillMaxWidth()) }
                else if (results.isEmpty()) item("search-empty") {
                    EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4),
                        BrinkSymbols.Search, BrinkEmptyStyle.Search, compact = true) {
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
                    OnboardingShelf(stringResource(R.string.brink_onboarding_top_chart, brinkTopicLabel(topic.name)), shows, followed, selected, enabled,
                        onToggle, onMore = { expanded = topic.name })
                }
            }
            if (loading) item("suggestions-progress") { BrinkLinearProgress(Modifier.fillMaxWidth()) }
            if (!loading && chartCandidates.isEmpty() && remaining > 0 && query.trim().length < 2) item("suggestions-empty") {
                if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_onboarding), compact = true)
                else EmptyCollection(stringResource(R.string.brink_empty_onboarding_unavailable),
                    stringResource(R.string.brink_empty_onboarding_support), BrinkSymbols.Podcasts, compact = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_onboarding_retry), BrinkSymbols.Refresh) { reload++ }
                }
            }
        }
    }
    selectedTopics.firstOrNull { it.name == expanded }?.let { topic ->
        val shows by produceState(shelves[topic.name].orEmpty(), topic) { value = model.onboardingTopicShows(topic, expanded = true) }
        AlertDialog(onDismissRequest = { expanded = null },
            title = { Text(stringResource(R.string.brink_onboarding_top_chart, brinkTopicLabel(topic.name))) },
            text = {
                LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    items(shows, key = Show::feedUrl) { show ->
                        OnboardingPodcastCard(show, show.feedUrl in selected, enabled && show.feedUrl !in followed) {
                            onToggle(show.feedUrl)
                        }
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
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        if (onMore == null) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
        } else {
            OnboardingTextAndAction(text = { modifier ->
                Text(title, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
            }) {
                TextButton(onClick = onMore, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_onboarding_see_all))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardWidth = ((maxWidth - BrinkSpacing.medium * 2) / 2.5f).coerceAtLeast(88.dp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                items(shows, key = Show::feedUrl) { show ->
                    Box(Modifier.width(cardWidth)) {
                        OnboardingPodcastCard(show, show.feedUrl in selected, enabled && show.feedUrl !in followed) {
                            onToggle(show.feedUrl)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingFollowProgress(selected: Int, target: Int) {
    val fraction = selected.toFloat() / target
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    Row(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.small), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Text(stringResource(R.string.brink_onboarding_follow_progress, selected, target),
            style = MaterialTheme.typography.labelLargeEmphasized)
        if (decorative) {
            val progress = animateFloatAsState(fraction, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Podcast picks")
            LinearWavyProgressIndicator(progress = { progress.value.coerceIn(0f, 1f) }, modifier = Modifier.weight(1f).height(10.dp),
                waveSpeed = 0.dp, gapSize = 0.dp, stopSize = 0.dp,
                amplitude = { if (selected == target) .65f else 0f }, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.weight(1f).height(6.dp),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}

@Composable
private fun OnboardingPodcastCard(show: Show, chosen: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action = stringResource(if (chosen) R.string.brink_onboarding_following else R.string.brink_ui_follow_641d1e)
    val titleLines = if (LocalDensity.current.fontScale >= 1.4f) 3 else 2
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large)) {
            OnboardingCover(show, Modifier.fillMaxSize())
            FilledIconToggleButton(
                checked = chosen,
                onCheckedChange = { onToggle() },
                enabled = enabled,
                modifier = Modifier.align(Alignment.BottomEnd).padding(BrinkSpacing.small),
                shapes = IconButtonDefaults.toggleableShapes(
                    shape = CircleShape, pressedShape = MaterialTheme.shapes.small, checkedShape = MaterialTheme.shapes.medium,
                ),
                colors = IconButtonDefaults.filledIconToggleButtonColors(
                    containerColor = colors.surface,
                    contentColor = colors.onSurface,
                    checkedContainerColor = colors.inverseSurface,
                    checkedContentColor = colors.inverseOnSurface,
                ),
            ) {
                Icon(if (chosen) BrinkSymbols.Check else BrinkSymbols.Add, "$action, ${show.title}")
            }
        }
        Text(show.title, maxLines = titleLines, minLines = titleLines, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmallEmphasized)
    }
}

@Composable
private fun OnboardingSetup(library: BrinkState, decorative: Boolean, committed: Boolean, onDone: () -> Unit) {
    val finish by rememberUpdatedState(onDone)
    val progress = remember { Animatable(0f) }
    val covers by produceState(emptyList<Show>(), library.followed, decorative) {
        if (decorative) value = withContext(Dispatchers.Default) {
            library.shows.asSequence().filter { it.id in library.followed }.take(BrinkOnboardingPolicy.SetupCoverLimit).toList()
        }
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(decorative, committed) {
        if (!committed) return@LaunchedEffect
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
            if (decorative) {
                Box(Modifier.size(144.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialShapes.SoftBurst.toShape()))
            }
            BrinkAppMark()
            covers.forEachIndexed { index, show ->
                val angle = 2.0 * kotlin.math.PI * index / covers.size
                OnboardingCover(show, Modifier.size(44.dp).graphicsLayer {
                    val fraction = 1f - progress.value
                    translationX = kotlin.math.cos(angle).toFloat() * 65.dp.toPx() * fraction
                    translationY = kotlin.math.sin(angle).toFloat() * 65.dp.toPx() * fraction
                    scaleX = fraction
                    scaleY = fraction
                    rotationZ = (if (index % 2 == 0) 18f else -18f) * progress.value
                    alpha = fraction
                })
            }
        }
        Text(stringResource(R.string.brink_onboarding_setup), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
        if (committed) TextButton(onClick = finish, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_onboarding_start))
        }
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
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized)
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
    PrimaryAction(label, BrinkSymbols.ArrowForward, Modifier.fillMaxWidth(), enabled, onClick = onClick)
}
