@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun rememberBrinkScreenshotPicker(model: BrinkViewModel, language: BrinkOnboardingLanguage): () -> Unit {
    var embedded by rememberSaveable { mutableStateOf(false) }
    val scan: (List<android.net.Uri>) -> Unit = { images ->
        embedded = false
        val selection = images.distinct().take(BrinkOnboardingScreenshots.ImageLimit)
        if (selection.isNotEmpty()) model.readOnboardingScreenshots(selection, language)
    }
    val screenshotPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(BrinkOnboardingScreenshots.ImageLimit), scan,
    )
    val standard = {
        embedded = false
        screenshotPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    if (android.os.Build.VERSION.SDK_INT >= 37 && embedded) {
        BrinkScreenshotGallery(onClose = { embedded = false }, fallback = standard, scan = scan)
    }
    return { if (android.os.Build.VERSION.SDK_INT >= 37) embedded = true else standard() }
}

/** Reuse the scan and review without advancing onboarding or changing personalization. */
@Composable
internal fun BrinkScreenshotImportSheet(model: BrinkViewModel, enabled: Boolean, onDismiss: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val choose = rememberBrinkScreenshotPicker(model, remember(locale) { BrinkOnboardingLanguage.from(locale) })
    val stage by model.onboardingImport.collectAsStateWithLifecycle()
    val close = {
        model.cancelOnboardingImport()
        onDismiss()
    }
    BrinkSheet(onDismiss = close) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(if (brinkWindowSizeDp().height < 480) 1f else .88f)) {
            BrinkSheetHeader(stringResource(R.string.brink_ui_import_podcasts_1449e5), dismiss, headerIcon = BrinkSymbols.ImportExport)
            when (val scan = stage) {
                BrinkOnboardingImport.ReadingScreenshots -> OnboardingImportProgress(
                    stringResource(R.string.brink_onboarding_screenshot_scanning), null, close)
                is BrinkOnboardingImport.ReviewScreenshots -> OnboardingScreenshotReview(
                    scan.result, enabled, chooseAgain = choose,
                ) { selected ->
                    // The normal library importer owns progress, duplicate detection and cancellation.
                    model.importSubscriptionList(selected)
                    close()
                }
                else -> {
                    if (scan is BrinkOnboardingImport.Failed) {
                        Text(scan.notice?.resolve(LocalContext.current) ?: stringResource(R.string.brink_onboarding_error),
                            Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                    OnboardingScreenshotInstructions(enabled, choose)
                }
            }
        }
    }
}

@Composable
internal fun BrinkOnboardingImportScreen(
    stage: BrinkOnboardingImport,
    progress: BrinkSubscriptionImportProgress,
    ready: Boolean,
    showingScreenshots: Boolean,
    chooseOpml: () -> Unit,
    openScreenshots: () -> Unit,
    chooseScreenshots: () -> Unit,
    cancel: () -> Unit,
    apply: (List<String>, BrinkOnboardingImportKind) -> Unit,
    skip: () -> Unit,
    returning: Boolean,
) {
    when (stage) {
        BrinkOnboardingImport.Reading -> OnboardingImportProgress(stringResource(R.string.brink_onboarding_reading), null, cancel)
        BrinkOnboardingImport.ReadingScreenshots -> OnboardingImportProgress(
            stringResource(R.string.brink_onboarding_screenshot_scanning), null, cancel)
        is BrinkOnboardingImport.Applying -> OnboardingImportProgress(
            stringResource(R.string.brink_onboarding_importing), progress, cancel)
        is BrinkOnboardingImport.Review -> OnboardingOpmlReview(stage, ready, chooseAgain = { cancel(); chooseOpml() }) {
            apply(it, BrinkOnboardingImportKind.Opml)
        }
        is BrinkOnboardingImport.ReviewScreenshots -> OnboardingScreenshotReview(
            stage.result, ready, chooseAgain = { cancel(); chooseScreenshots() },
        ) { apply(it, BrinkOnboardingImportKind.Screenshots) }
        else -> if (showingScreenshots) OnboardingScreenshotInstructions(ready, chooseScreenshots)
            else OnboardingImportHub(ready, chooseOpml, openScreenshots, skip, returning)
    }
}

@Composable
private fun OnboardingImportHub(ready: Boolean, chooseOpml: () -> Unit, openScreenshots: () -> Unit, skip: () -> Unit, returning: Boolean) {
    var help by rememberSaveable { mutableStateOf(false) }
    val openHelp = { help = true }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = BrinkSpacing.space300),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300),
        ) {
            OnboardingImportHero()
            OnboardingImportHeading(
                stringResource(R.string.brink_onboarding_import_title),
                stringResource(R.string.brink_onboarding_import_detail),
                alignStart = true,
            )
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                OnboardingImportAction(BrinkSymbols.Description, stringResource(R.string.brink_onboarding_choose),
                    stringResource(R.string.brink_onboarding_opml_card_detail), ready, chooseOpml)
                OnboardingImportAction(BrinkSymbols.PhotoLibrary, stringResource(R.string.brink_onboarding_screenshot_title),
                    stringResource(R.string.brink_onboarding_screenshot_card_detail), ready, openScreenshots)
            }
            TextButton(onClick = openHelp, shapes = ButtonDefaults.shapes()) {
                Icon(BrinkSymbols.Info, null, Modifier.size(16.dp))
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_onboarding_opml_help))
            }
        }
        OnboardingActions {
            // The same size as Continue on the other onboarding pages.
            OutlinedButton(onClick = skip, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (returning) R.string.brink_onboarding_return_to_picks else R.string.brink_onboarding_import_skip))
            }
        }
    }
    if (help) OnboardingOpmlHelp(onClose = { help = false }, chooseOpml = chooseOpml.takeIf { ready })
}

@Composable
private fun OnboardingImportHero() {
    BoxWithConstraints(Modifier.fillMaxWidth().height(156.dp), contentAlignment = Alignment.Center) {
        val scale = (maxWidth / 224.dp).coerceAtMost(1f)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100 * scale)) {
            OnboardingPocketCastsIcon(68.dp * scale)
            Row(verticalAlignment = Alignment.CenterVertically) {
                repeat(3) { position ->
                    Icon(BrinkSymbols.KeyboardArrowRight, null, Modifier.size(18.dp * scale),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .30f + position * .25f))
                }
            }
            BrinkAppMark(84.dp * scale)
        }
    }
}

@Composable
private fun OnboardingPocketCastsIcon(size: Dp) {
    Image(painterResource(R.drawable.brink_onboarding_pocket_casts), null,
        Modifier.size(size).clip(RoundedCornerShape(size * .225f)))
}

@Composable
private fun OnboardingImportHeading(title: String, detail: String, alignStart: Boolean = false) {
    val textAlign = if (alignStart) TextAlign.Start else TextAlign.Center
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (alignStart) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
    ) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = textAlign)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = textAlign)
    }
}

@Composable
private fun OnboardingImportAction(icon: ImageVector, title: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(BrinkSymbols.KeyboardArrowRight, null, Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun OnboardingOpmlHelp(onClose: () -> Unit, chooseOpml: (() -> Unit)?) {
    BrinkBottomSheet(stringResource(R.string.brink_onboarding_opml_help_title), onClose) { dismiss ->
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                OnboardingPocketCastsIcon(52.dp)
                Text(stringResource(R.string.brink_onboarding_pocket_casts), style = MaterialTheme.typography.titleLargeEmphasized)
            }
            val steps = listOf(R.string.brink_onboarding_pocket_profile, R.string.brink_onboarding_pocket_settings,
                R.string.brink_onboarding_pocket_opml, R.string.brink_onboarding_pocket_save,
                R.string.brink_onboarding_pocket_return)
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                steps.forEachIndexed { index, step ->
                    ListItem(content = { Text(stringResource(step)) },
                        leadingContent = {
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = CircleShape) {
                                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                    Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
            Text(stringResource(R.string.brink_onboarding_opml_help_footnote),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (chooseOpml != null) {
                // Leave the help sheet mounted beneath the system picker so cancelling returns to the instructions.
                PrimaryAction(stringResource(R.string.brink_onboarding_choose), BrinkSymbols.Description,
                    Modifier.fillMaxWidth(), onClick = chooseOpml)
            }
            TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.brink_ui_done_11a676))
            }
        }
    }
}

@Composable
private fun OnboardingScreenshotInstructions(ready: Boolean, choose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(BrinkSpacing.space300),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
            Surface(Modifier.size(84.dp), color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge) {
                Box(contentAlignment = Alignment.Center) { Icon(BrinkSymbols.PhotoLibrary, null, Modifier.size(42.dp)) }
            }
            OnboardingImportHeading(stringResource(R.string.brink_onboarding_screenshot_heading),
                stringResource(R.string.brink_onboarding_screenshot_instructions))
            val tips = listOf(BrinkSymbols.PhotoLibrary to R.string.brink_onboarding_screenshot_tip_library,
                BrinkSymbols.Scanner to R.string.brink_onboarding_screenshot_tip_names,
                BrinkSymbols.Lock to R.string.brink_onboarding_screenshot_tip_privacy,
                BrinkSymbols.Check to R.string.brink_onboarding_screenshot_tip_review)
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                tips.forEach { (icon, label) ->
                    ListItem(content = { Text(stringResource(label)) }, leadingContent = { Icon(icon, null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
        }
        OnboardingActions {
            PrimaryAction(stringResource(R.string.brink_onboarding_screenshot_choose), BrinkSymbols.PhotoLibrary,
                Modifier.fillMaxWidth(), enabled = ready, onClick = choose)
        }
    }
}

@Composable
private fun OnboardingOpmlReview(stage: BrinkOnboardingImport.Review, ready: Boolean, chooseAgain: () -> Unit, apply: (List<String>) -> Unit) {
    var excluded by rememberSaveable(stage.urls) { mutableStateOf(intArrayOf()) }
    val unchecked = remember(excluded) { excluded.toHashSet() }
    val count = stage.urls.size - unchecked.size
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            item {
                OnboardingHeading(stringResource(R.string.brink_onboarding_review),
                    pluralStringResource(R.plurals.brink_onboarding_review_count, stage.urls.size, stage.urls.size))
                BrinkOpmlSkippedSummary(stage.skipped.duplicates, stage.skipped.invalid)
            }
            itemsIndexed(stage.urls, key = { index, _ -> index }) { index, url ->
                val title = stage.titles[url]
                val checked = index !in unchecked
                ListItem(
                    modifier = Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = {
                        excluded = if (it) excluded.filterNot { item -> item == index }.toIntArray() else excluded + index
                    }),
                    content = { Text(title ?: url, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = if (title == null) null else { { Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                    leadingContent = { Checkbox(checked, onCheckedChange = null) },
                )
            }
        }
        OnboardingActions {
            PrimaryAction(pluralStringResource(R.plurals.brink_onboarding_import_count, count, count),
                BrinkSymbols.Check, Modifier.fillMaxWidth(), enabled = count > 0 && ready) {
                apply(stage.urls.filterIndexed { index, _ -> index !in unchecked })
            }
            TextButton(onClick = chooseAgain, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_onboarding_choose_different))
            }
        }
    }
}

@Composable
private fun OnboardingScreenshotReview(
    review: BrinkScreenshotReview, ready: Boolean, chooseAgain: () -> Unit, apply: (List<String>) -> Unit,
) {
    var selected by rememberSaveable(review.matches) { mutableStateOf<List<String>>(emptyList()) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            item {
                OnboardingHeading(stringResource(R.string.brink_onboarding_screenshot_review),
                    stringResource(R.string.brink_onboarding_screenshot_review_detail))
            }
            if (review.unreadableImages > 0) item {
                Text(pluralStringResource(R.plurals.brink_onboarding_screenshot_skipped, review.unreadableImages, review.unreadableImages),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(review.matches, key = { it.show.feedUrl }) { match ->
                val show = match.show
                val checked = show.feedUrl in selected
                val corrected = !match.detectedTitle.equals(show.title, ignoreCase = true)
                ListItem(
                    modifier = Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = {
                        selected = ArrayList(if (it) selected + show.feedUrl else selected - show.feedUrl)
                    }),
                    content = { Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = if (!corrected && show.publisher.isBlank()) null else { {
                        Column {
                            if (show.publisher.isNotBlank()) Text(show.publisher)
                            if (corrected) Text(stringResource(R.string.brink_onboarding_screenshot_read_as, match.detectedTitle))
                        }
                    } },
                    leadingContent = { Cover(show.artwork, size = 48.dp, artworkUrl = show.artworkUrl, showPlaceholder = true) },
                    trailingContent = { Checkbox(checked, onCheckedChange = null) },
                )
            }
        }
        OnboardingActions {
            PrimaryAction(pluralStringResource(R.plurals.brink_onboarding_import_count, selected.size, selected.size),
                BrinkSymbols.Check, Modifier.fillMaxWidth(), enabled = ready && selected.isNotEmpty()) { apply(selected) }
            TextButton(onClick = chooseAgain, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_onboarding_screenshot_choose_again))
            }
        }
    }
}
