@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
    onRestore: (() -> Unit)? = null,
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
    var finishing by remember { mutableStateOf(false) }
    var followFailure by rememberSaveable { mutableStateOf(false) }
    val stage by model.onboardingImport.collectAsStateWithLifecycle()
    val displayPage = if (importFromSuggestions) BrinkOnboardingPage.Import else page
    val busy = stage is BrinkOnboardingImport.Reading || stage is BrinkOnboardingImport.Applying || finishing
    val ready = library.loaded && !library.restoring && !library.loadFailed && !profile.loading
    val followed by produceState(emptySet<String>(), page, library.followed, busy) {
        if (page == BrinkOnboardingPage.Suggestions && !busy) value = model.onboardingFollowedFeeds()
    }

    fun go(next: BrinkOnboardingPage) {
        haptic(false)
        focus.clearFocus()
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
            importFromSuggestions -> importFromSuggestions = false
            else -> flow.back(page, replay)?.let(::go) ?: onDismiss?.invoke()
        }
    }

    val signIn = rememberBrinkGoogleSignIn("onboarding") { google ->
        if (name.isBlank()) name = google.firstName.take(60)
        if (page == BrinkOnboardingPage.Welcome) go(BrinkOnboardingPage.Intro)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::readOnboardingOpml)
    }
    val iphoneBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importIphoneBackup)
    }
    val chooseIphoneBackup = { iphoneBackup.launch(arrayOf("*/*")) }
    var appliedIphoneImport by rememberSaveable { mutableLongStateOf(library.iphoneImportRevision) }
    LaunchedEffect(library.iphoneImportRevision, ready) {
        if (ready && !replay && library.iphoneImportRevision != appliedIphoneImport) {
            appliedIphoneImport = library.iphoneImportRevision
            finish()
        }
    }
    val chooseOpml = {
        picker.launch(arrayOf("text/xml", "application/xml", "text/x-opml", "application/octet-stream", "text/plain"))
    }
    val done = stage as? BrinkOnboardingImport.Done
    LaunchedEffect(done) {
        val result = done ?: return@LaunchedEffect
        when (result.kind) {
            BrinkOnboardingImportKind.Opml -> {
                if (!flow.imported(result.progress)) followFailure = true
                else if (importFromSuggestions) importFromSuggestions = false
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

    val welcome = displayPage == BrinkOnboardingPage.Welcome
    val colors = remember { monochromeColors(true).copy(background = Color.Black, surface = Color.Black) }
    LaunchedEffect(welcome, decorative) {
        if (welcome && decorative && library.discoveryShows.isEmpty()) model.loadDiscover()
    }
    BrinkSystemBars(colors.background)
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onBackground) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                if (welcome && decorative) BrinkWelcomeCoverWall(library.discoveryShows)
                Column(Modifier.safeDrawingPadding().imePadding().brinkReadableWidth(BrinkLayout.ONBOARDING_MAX)) {
                    if (showBack) {
                        OnboardingTopBar(displayPage, replay, close = replay && page == BrinkOnboardingPage.Topics,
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
                            BrinkOnboardingPage.Welcome -> OnboardingWelcome(account, signIn, onRestore, chooseIphoneBackup, ready) {
                                if (name.isBlank()) name = account.account?.firstName.orEmpty().take(60)
                                go(BrinkOnboardingPage.Intro)
                            }
                            BrinkOnboardingPage.Intro -> OnboardingIntro(decorative) { go(BrinkOnboardingPage.Import) }
                            BrinkOnboardingPage.Import -> OnboardingOpml(
                                stage = stage,
                                progress = library.subscriptionImport,
                                ready = ready,
                                choose = { followFailure = false; chooseOpml() },
                                cancel = model::cancelOnboardingImport,
                                apply = { model.saveOnboardingFollows(it, BrinkOnboardingImportKind.Opml) },
                                skip = {
                                    model.cancelOnboardingImport()
                                    followFailure = false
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
private fun OnboardingTopBar(page: BrinkOnboardingPage, replay: Boolean, close: Boolean, enabled: Boolean, onBack: () -> Unit) {
    val base = if (replay) BrinkOnboardingPage.Topics.ordinal else BrinkOnboardingPage.Intro.ordinal
    val total = BrinkOnboardingPage.Suggestions.ordinal - base + 1
    val step = (page.ordinal - base + 1).coerceIn(1, total)
    val progress by animateFloatAsState(step.toFloat() / total, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Onboarding progress")
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = BrinkSpacing.large),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        IconButton(onClick = onBack, enabled = enabled) {
            Icon(if (close) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                stringResource(if (close) R.string.brink_onboarding_dismiss else R.string.brink_ui_back_76900f))
        }
        LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.brink_onboarding_step_progress, step, total),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun OnboardingWelcome(
    account: AccountState,
    onSignIn: () -> Unit,
    onRestore: (() -> Unit)?,
    onIphoneBackup: () -> Unit,
    libraryReady: Boolean,
    onContinue: () -> Unit,
) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium, Alignment.CenterVertically)) {
            OnboardingMark()
            Text(stringResource(R.string.brink_design_welcome), Modifier.semantics { heading() },
                style = MaterialTheme.typography.displaySmallEmphasized, textAlign = TextAlign.Center)
            Text(stringResource(R.string.brink_design_welcome_detail), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            account.account?.let { google ->
                Text(google.name.ifBlank { google.email }, style = MaterialTheme.typography.titleMedium)
                if (google.name.isNotBlank()) Text(google.email, style = MaterialTheme.typography.bodyMedium)
            }
            account.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            BrinkAppleAccessControls(Modifier.fillMaxWidth(), enabled = !account.busy)
            TextButton(onClick = onIphoneBackup, enabled = libraryReady, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_iphone_backup_import))
            }
        }

        OnboardingActions {
            if (account.account != null || appleState.signedIn) OnboardingContinue(onClick = onContinue)
            else {
                BrinkGoogleSignInButton(Modifier.fillMaxWidth(),
                    label = stringResource(if (account.busy) R.string.brink_onboarding_signing_in else R.string.brink_onboarding_google),
                    enabled = !account.busy, minHeight = 56.dp, onClick = onSignIn)
                TextButton(onClick = onContinue, enabled = !account.busy, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_onboarding_guest))
                }
            }
            if (onRestore != null) TextButton(onClick = onRestore, enabled = !account.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_already_use_brink_restore_your_library_bfdea5), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun OnboardingIntro(decorative: Boolean, onContinue: () -> Unit) {
    val title = stringResource(R.string.brink_onboarding_intro_title)
    val detail = stringResource(R.string.brink_onboarding_intro_detail)
    val script = "$title\n\n$detail"
    var typed by rememberSaveable(script) { mutableIntStateOf(if (decorative) 0 else script.length) }
    LaunchedEffect(script, decorative) {
        if (!decorative || (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) == 0f) typed = script.length
        while (typed < script.length) {
            delay(16)
            typed = (typed + 2).coerceAtMost(script.length)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.gutter)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(28.dp))
                Text(stringResource(R.string.brink_onboarding_brand), style = MaterialTheme.typography.titleSmall)
            }
            Column(Modifier.clearAndSetSemantics { contentDescription = script; heading() },
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                Text(title.take(typed.coerceAtMost(title.length)), style = MaterialTheme.typography.displaySmallEmphasized)
                Text(detail.take((typed - title.length - 2).coerceIn(0, detail.length)), style = MaterialTheme.typography.displaySmallEmphasized)
            }
        }
        OnboardingActions { OnboardingContinue(onClick = onContinue) }
    }
}

@Composable
private fun OnboardingOpml(
    stage: BrinkOnboardingImport,
    progress: BrinkSubscriptionImportProgress,
    ready: Boolean,
    choose: () -> Unit,
    cancel: () -> Unit,
    apply: (List<String>) -> Unit,
    skip: () -> Unit,
    returning: Boolean,
) {
    when (stage) {
        is BrinkOnboardingImport.Reading -> OnboardingImportProgress(stringResource(R.string.brink_onboarding_reading), null, cancel)
        is BrinkOnboardingImport.Applying -> OnboardingImportProgress(stringResource(R.string.brink_onboarding_importing), progress, cancel)
        is BrinkOnboardingImport.Review -> {
            var excluded by rememberSaveable(stage.urls) { mutableStateOf(intArrayOf()) }
            val unchecked = remember(excluded) { excluded.toHashSet() }
            val count = stage.urls.size - unchecked.size
            Column(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(BrinkSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    item {
                        OnboardingHeading(stringResource(R.string.brink_onboarding_review),
                            pluralStringResource(R.plurals.brink_onboarding_review_count, stage.urls.size, stage.urls.size))
                    }
                    itemsIndexed(stage.urls, key = { index, _ -> index }) { index, url ->
                        val title = stage.titles[url]
                        ListItem(headlineContent = { Text(title ?: url, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (title == null) null else { {
                                Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            } },
                            leadingContent = {
                                Checkbox(index !in unchecked, onCheckedChange = {
                                    excluded = if (it) excluded.filterNot { item -> item == index }.toIntArray() else excluded + index
                                })
                            })
                    }
                }
                OnboardingActions {
                    PrimaryAction(pluralStringResource(R.plurals.brink_onboarding_import_count, count, count),
                        Icons.Default.FileUpload, Modifier.fillMaxWidth(), enabled = count > 0 && ready) {
                        apply(stage.urls.filterIndexed { index, _ -> index !in unchecked })
                    }
                    TextButton(onClick = { cancel(); choose() }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_onboarding_choose_different))
                    }
                }
            }
        }
        else -> Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.large),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                OnboardingHeading(stringResource(R.string.brink_onboarding_import_title), stringResource(R.string.brink_onboarding_import_detail))
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.fillMaxWidth().padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Image(painterResource(R.drawable.brink_onboarding_pocket_casts), null, Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)))
                            Text(stringResource(R.string.brink_onboarding_pocket_casts), style = MaterialTheme.typography.titleLarge)
                        }
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                            OnboardingInstruction(1, stringResource(R.string.brink_onboarding_pocket_profile))
                            OnboardingInstruction(2, stringResource(R.string.brink_onboarding_pocket_settings))
                            OnboardingInstruction(3, stringResource(R.string.brink_onboarding_pocket_opml))
                            OnboardingInstruction(4, stringResource(R.string.brink_onboarding_pocket_save))
                        }
                    }
                }
            }
            OnboardingActions {
                PrimaryAction(stringResource(R.string.brink_onboarding_choose), Icons.Default.FileUpload,
                    Modifier.fillMaxWidth(), enabled = ready, onClick = choose)
                TextButton(onClick = skip, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(if (returning) R.string.brink_onboarding_return_to_picks else R.string.brink_onboarding_import_skip))
                }
            }
        }
    }
}

@Composable
private fun OnboardingInstruction(number: Int, label: String) {
    ListItem(headlineContent = { Text(label) },
        leadingContent = { Text(number.toString(), style = MaterialTheme.typography.labelLarge) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun OnboardingImportProgress(title: String, progress: BrinkSubscriptionImportProgress?, cancel: () -> Unit) {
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
                        Column(Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(BrinkSpacing.large),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium, Alignment.CenterVertically)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                                Text(topic.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                if (selected) Icon(Icons.Default.Check, null, Modifier.size(17.dp))
                            }
                            if (covers.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(-BrinkSpacing.small)) {
                                    covers.forEach { OnboardingCover(it, Modifier.size(30.dp)) }
                                }
                            } else Icon(Icons.Default.Headphones, null, Modifier.size(27.dp))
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
    val context = LocalContext.current
    LaunchedEffect(model, selectedTopics, reload) {
        loading = true
        val network = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (network?.activeNetwork == null) {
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
    LaunchedEffect(query, reload) {
        val term = query.trim()
        results = emptyList()
        searching = term.length >= 2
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
                if (searching) item("search-progress") { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
                else if (results.isEmpty()) item("search-empty") { Text(stringResource(R.string.brink_onboarding_search_empty)) }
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
            if (leave) item("suggestions-empty") {
                OnboardingTextAndAction(text = { modifier ->
                    Text(stringResource(R.string.brink_onboarding_catalog_unavailable), modifier,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }) {
                    TextButton(onClick = { reload++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_onboarding_retry)) }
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
            OnboardingMark()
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
private fun OnboardingMark() {
    Box(Modifier.size(84.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF202020)), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
    }
}

@Composable
private fun OnboardingHeading(title: String, detail: String, modifier: Modifier = Modifier) {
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
private fun OnboardingActions(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small), content = content)
}

@Composable
private fun OnboardingContinue(label: String = stringResource(R.string.brink_ui_continue_31fbef), enabled: Boolean = true, onClick: () -> Unit) {
    PrimaryAction(label, Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth(), enabled, onClick)
}
