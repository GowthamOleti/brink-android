@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage

private const val OnboardingSteps = 3

/**
 * Three short steps: welcome (optional Google sign-in and name), interests, ready. Content scrolls on
 * short phones while the primary action stays pinned above the navigation bar and keyboard.
 */
@Composable
fun OnboardingScreen(onComplete: () -> Unit, onRestore: () -> Unit) {
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val state by extras.state.collectAsStateWithLifecycle()
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    val focus = LocalFocusManager.current
    // Saved across rotation and process death; "Personalize again" starts from the current profile.
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(state.displayName) }
    var topics by rememberSaveable { mutableStateOf(brinkTopics.filter { it in state.topics }) }
    val signIn = rememberBrinkGoogleSignIn { google -> if (name.isBlank()) name = google.firstName.take(60) }
    fun go(to: Int) { focus.clearFocus(); step = to.coerceIn(0, OnboardingSteps - 1) }
    BackHandler(enabled = step > 0) { haptic(false); go(step - 1) }

    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.fillMaxSize()) {
        OnboardingTopBar(step, onBack = { haptic(false); go(step - 1) })
        AnimatedContent(step, Modifier.weight(1f).fillMaxWidth(), label = "Onboarding step", transitionSpec = {
            // A short shared-axis nudge: forward moves content toward the start edge, back reverses it.
            val sign = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
            (slideInHorizontally(spatial) { sign * it / 5 } + fadeIn(effects)) togetherWith
                (slideOutHorizontally(spatial) { -sign * it / 5 } + fadeOut(effects))
        }) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (page) {
                    0 -> WelcomeStep(name, { name = it.take(60) }, account, signIn, onDone = { focus.clearFocus() })
                    1 -> InterestsStep(name, topics) { topic -> topics = brinkTopics.filter { it in toggle(topics.toSet(), topic) } }
                    else -> ReadyStep(name, signedIn = account.account != null)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (step) {
                0 -> {
                    PrimaryAction("Continue", Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth()) { go(1) }
                    TextButton(onClick = { haptic(false); focus.clearFocus(); onRestore() }, shapes = ButtonDefaults.shapes()) {
                        Text("Already use Brink? Restore your library")
                    }
                }
                1 -> PrimaryAction(if (topics.isEmpty()) "Skip for now" else "Continue", Icons.AutoMirrored.Filled.ArrowForward,
                    Modifier.fillMaxWidth()) { go(2) }
                else -> PrimaryAction("Start listening", Icons.Default.Headphones, Modifier.fillMaxWidth(), enabled = !state.loading) {
                    haptic(true); extras.completeOnboarding(name, topics.toSet()); onComplete()
                }
            }
        }
    }
}

@Composable
private fun OnboardingTopBar(step: Int, onBack: () -> Unit) {
    val progress by animateFloatAsState((step + 1f) / OnboardingSteps, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Onboarding progress")
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // A fixed slot keeps the progress bar from shifting when Back appears.
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (step > 0) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }
        LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("${step + 1} of $OnboardingSteps", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 16.dp))
    }
}

@Composable
private fun WelcomeStep(name: String, onName: (String) -> Unit, account: AccountState, signIn: () -> Unit, onDone: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    OnboardingHero(Icons.Default.Podcasts, BrinkShapes.StatusBadge)
    OnboardingHeading("Welcome to Brink", "Make room for curiosity. Follow shows, line up your next listen and keep everything offline.")
    val google = account.account
    if (google != null) SignedInAccount(google)
    else if (account.available) {
        BrinkGoogleSignInButton(Modifier.fillMaxWidth(), label = if (account.busy) "Signing in…" else "Continue with Google",
            enabled = !account.busy, onClick = signIn)
        Text("Optional. Personalizes your profile and makes Google Drive backup a single step.",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
    account.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.error) }
    OutlinedTextField(value = name, onValueChange = onName, label = { Text("What should we call you?") }, singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }), modifier = Modifier.fillMaxWidth())
}

@Composable
private fun InterestsStep(name: String, topics: List<String>, onToggle: (String) -> Unit) {
    val first = name.trim().substringBefore(' ')
    OnboardingHeading(if (first.isNotEmpty()) "What do you love, $first?" else "What do you love?",
        "Pick a few to personalize Discover. You can change them anytime in Profile.")
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        brinkTopics.forEach { topic ->
            // Filled vs tonal carries the state; no check icon, so chips keep their width and rows never reflow.
            BrinkSelectionChip(selected = topic in topics, onClick = { onToggle(topic) }, label = { Text(topic) })
        }
    }
    Text(if (topics.isEmpty()) "Nothing picked yet" else "${topics.size} picked", style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReadyStep(name: String, signedIn: Boolean) {
    val first = name.trim().substringBefore(' ')
    OnboardingHero(Icons.Default.Headphones, BrinkShapes.Avatar)
    OnboardingHeading(if (first.isNotEmpty()) "You're all set, $first" else "You're all set", "Here's where to begin.")
    Column {
        OnboardingTip(Icons.Default.Search, "Find shows", "Search for podcasts and follow the ones you love.")
        OnboardingTip(Icons.Default.FileUpload, "Bring your subscriptions", "Import an OPML file in Settings, under Import & export.")
        OnboardingTip(Icons.Default.CloudUpload, "Keep a backup",
            if (signedIn) "Turn on Google Drive backup in Settings, under Import & export."
            else "Back up to Google Drive from Settings, under Import & export.")
    }
}

/** Monochrome hero shape; it morphs in once and stays static on low-RAM devices. */
@Composable
private fun OnboardingHero(icon: ImageVector, shape: androidx.graphics.shapes.RoundedPolygon) {
    val scheme = MaterialTheme.colorScheme
    BrinkMorphingBadge(MaterialShapes.Circle, shape, scheme.primary, size = 96.dp, modifier = Modifier.padding(top = 8.dp)) {
        Icon(icon, null, Modifier.size(40.dp), tint = scheme.onPrimary)
    }
}

@Composable
private fun OnboardingHeading(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun OnboardingTip(icon: ImageVector, title: String, body: String) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(body) },
        leadingContent = { BrinkShapedIcon(icon, BrinkShapes.EmptyState, MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer, size = 40.dp) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun SignedInAccount(google: BrinkGoogleAccount) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Text((google.name.ifBlank { google.email }).first().uppercase(), style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSecondaryContainer)
                google.photoUrl?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Column(Modifier.weight(1f)) {
                Text(google.name.ifBlank { "Signed in" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(google.email, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.CheckCircle, contentDescription = "Signed in with Google", tint = scheme.primary)
        }
    }
}
