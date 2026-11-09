@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OnboardingScreen(onComplete: () -> Unit, onRestore: () -> Unit) {
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val state by extras.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable(state.displayName) { mutableStateOf(state.displayName) }
    var selected by remember { mutableStateOf(state.topics) }
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val signIn = rememberBrinkGoogleSignIn { google -> if (name.isBlank()) name = google.firstName.take(60) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { Text("Welcome to Brink", style = MaterialTheme.typography.displaySmall) }
        item { LinearWavyProgressIndicator(progress = { (step + 1) / 3f }, modifier = Modifier.fillMaxWidth()) }
        when (step) {
            0 -> {
                item { Text("Make room for curiosity.", style = MaterialTheme.typography.headlineMedium) }
                item { Text("Podcasts and your next good idea, together. Your library works offline. Back it up to Google Drive to bring it to your next Android phone.") }
                item { OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth()) { Text("Already use Brink? Restore your library") } }
                // Optional: Brink stays fully usable without an account.
                val google = account.account
                if (google != null) item { Text("Signed in as ${google.email}", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                else if (account.available) item { BrinkGoogleSignInButton(Modifier.fillMaxWidth(), label = "Continue with Google",
                    enabled = !account.busy, onClick = signIn) }
                account.message?.let { item { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                item { OutlinedTextField(value = name, onValueChange = { name = it.take(60) }, label = { Text("What should we call you?") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                item { PrimaryAction("Continue", Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth()) { step = 1 } }
            }
            1 -> {
                item { Text("Pick what you love", style = MaterialTheme.typography.headlineMedium) }
                item { Text("Pick a few interests, or skip for now. You can change these later.") }
                items(brinkTopics.chunked(2)) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { topic ->
                            BrinkSelectionChip(selected = topic in selected, onClick = { selected = toggle(selected, topic) },
                                label = { Text(topic) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                item { PrimaryAction(if (selected.isEmpty()) "Skip for now" else "Continue · ${selected.size} selected", Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth()) { step = 2 } }
            }
            else -> {
                item { Text("Your next listen awaits", style = MaterialTheme.typography.headlineMedium) }
                item { Text("Find and follow shows in Search, or bring your subscriptions from another app using OPML in Profile. Build playlists and keep your favorite moments in Library.") }
                item { Card { ListItem(headlineContent = { Text("Feel every action") }, supportingContent = { Text("Native haptics follow your system preference. Customize them in Settings.") }, leadingContent = { Icon(Icons.Default.Vibration, null) }) } }
                item { PrimaryAction("Start exploring", Icons.Default.Explore, Modifier.fillMaxWidth(), enabled = !state.loading) { extras.completeOnboarding(name, selected); onComplete() } }
            }
        }
        if (step > 0) item { TextButton(onClick = { haptic(false); step-- }) { Text("Back") } }
    }
}

@Composable
fun ProfileScreen(state: BrinkState, model: BrinkViewModel, onBackup: () -> Unit, onRestore: () -> Unit, onImport: () -> Unit, onSettings: () -> Unit,
    onCollection: (String) -> Unit = {}) {
    var statsOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (statsOpen) BrinkStatsSheet(state, model) { statsOpen = false }
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val profile by extras.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalBrinkHaptic.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var topicsOpen by rememberSaveable { mutableStateOf(false) }
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed && profile.loaded
    val scope = rememberCoroutineScope()
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    var signOut by rememberSaveable { mutableStateOf(false) }
    // Google's name fills an unnamed profile; a name the listener chose is never replaced.
    val signIn = rememberBrinkGoogleSignIn { google -> if (profile.displayName.isBlank() && google.firstName.isNotBlank()) extras.updateName(google.firstName) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
        top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        // Pocket Casts profile: avatar and name, a three-figure stats strip, then library shortcuts and refresh.
        item {
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val google = account.account
                val shownName = profile.displayName.ifBlank { google?.name.orEmpty() }
                val monogram = shownName.trim().firstOrNull()?.uppercaseChar()
                val (avatarColor, avatarInk) = brinkPastelPair(0)
                BrinkShapedBadge(BrinkShapes.Avatar, avatarColor, size = 104.dp) {
                    if (monogram != null) Text(monogram.toString(), style = MaterialTheme.typography.displaySmallEmphasized, color = avatarInk)
                    else Icon(Icons.Default.Person, null, Modifier.size(48.dp), tint = avatarInk)
                    // Google serves a small (~96px) avatar; the monogram stays underneath while it loads or if it fails.
                    google?.photoUrl?.let { photo ->
                        coil3.compose.AsyncImage(model = photo, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(BrinkShapes.Avatar.toShape()))
                    }
                }
                Text(shownName.ifBlank { "Brink Listener" }, style = MaterialTheme.typography.headlineSmallEmphasized)
                google?.let { Text(it.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                TextButton(onClick = { haptic(false); name = shownName; editing = true }, enabled = enabled) { Text("Edit name") }
                if (google == null && account.available) BrinkGoogleSignInButton(enabled = enabled && !account.busy, onClick = signIn)
                account.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        item {
            val stats by produceState<BrinkListeningStats?>(null, state.totalListeningMs / 600_000) { value = runCatching { model.listeningStats() }.getOrNull() }
            BrinkProfileStatsStrip(state.followed.count { it != "local-files" }, stats?.daily?.count { it.value > 0 } ?: 0, stats?.savedMs ?: 0) { statsOpen = true }
        }
        item {
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 24.dp)) {
                BrinkProfileSection.entries.forEach { section ->
                    val (container, content) = brinkPastelPair(section.ordinal + 1)
                    ListItem(onClick = { haptic(false); if (section == BrinkProfileSection.Stats) statsOpen = true else onCollection(section.collection) },
                        content = { Text(section.title) },
                        leadingContent = { BrinkShapedIcon(section.icon, section.shape, container, content, size = 44.dp) },
                        trailingContent = { Icon(Icons.Default.ChevronRight, null) }, modifier = Modifier.heightIn(min = 64.dp),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
                }
            }
        }
        item { BrinkRefreshSection(state, model) }
        item { BrinkSettingsSection("Interests", "Choose topics to personalize discovery") {
            BrinkSettingsAction("Your topics", profile.topics.sorted().joinToString().ifBlank { "Choose your interests" }, Icons.Default.Interests, enabled) { topicsOpen = !topicsOpen }
            if (topicsOpen) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                brinkTopics.forEach { topic -> BrinkSelectionChip(selected = topic in profile.topics,
                    enabled = enabled, onClick = { haptic(false); extras.setTopics(toggle(profile.topics, topic)) }, label = { Text(topic) }) }
            }
        } }
        item { BrinkSettingsSection("App") {
            BrinkSettingsAction("Settings", "Playback, downloads and preferences", Icons.Default.Settings, enabled, onSettings)
            BrinkSettingsAction("Personalize again", "Repeat the welcome and topic setup", Icons.Default.AutoAwesome, enabled) { extras.resetOnboarding() }
            account.account?.let { google ->
                BrinkSettingsAction("Sign out", "Signed in as ${google.email}", Icons.AutoMirrored.Filled.Logout, enabled && !account.busy) { signOut = true }
            }
        } }
        item {
            Text("Your library works offline. Connect Google Drive in Library Backup to save a recovery copy for another Android phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (signOut) AlertDialog(onDismissRequest = { signOut = false }, title = { Text("Sign out of Google?") },
        text = { Text("Automatic Drive backups will stop on this phone. Your library here and your backups in Google Drive are kept.") },
        confirmButton = { TextButton(onClick = { haptic(true); signOut = false; accounts.signOut() }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { signOut = false }) { Text("Cancel") } })
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Your name") },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(enabled = enabled, onClick = { haptic(true); extras.updateName(name); editing = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

@Composable
private fun ProfileAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    Card(onClick = { haptic(false); onClick() }, modifier = Modifier.fillMaxWidth()) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(subtitle) }, leadingContent = { Icon(icon, null) })
    }
}
internal fun openBrinkLink(context: android.content.Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme !in listOf("http", "https")) return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}


/** Settings → Import & export: OPML export of followed podcasts. */
@Composable
internal fun BrinkOpmlExportAction(model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by rememberSaveable { mutableStateOf(false) }
    val canExport by rememberUpdatedState(enabled)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri == null) exporting = false
        else scope.launch {
            try {
                check(canExport) { "Wait for your library to finish loading or restoring, then try exporting again." }
                val count = BrinkOpmlExport.export(context.applicationContext, uri)
                model.message("Exported $count podcast ${if (count == 1) "subscription" else "subscriptions"}.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { model.message(failure.message?.take(180) ?: "Subscriptions could not be exported. Try saving the file again.") }
            finally { exporting = false }
        }
    }
    BrinkSettingsAction(if (exporting) "Exporting podcasts…" else "Export podcasts (OPML)", "Save followed podcast subscriptions as an OPML file",
        Icons.Default.FileUpload, enabled && !exporting) {
        exporting = true
        try { launcher.launch("Brink-subscriptions.opml") } catch (_: Exception) { exporting = false; model.message("The file picker could not open. Please try exporting again.") }
    }
}

internal enum class BrinkProfileSection(val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val collection: String) {
    Stats("Stats", Icons.Default.BarChart, ""), Downloads("Downloads", Icons.Default.Download, "Downloads"),
    Files("Files", Icons.Default.AudioFile, "Files"), Liked("Liked", Icons.Default.FavoriteBorder, "Liked"),
    Bookmarks("Bookmarks", Icons.Default.BookmarkBorder, "Bookmarks"), History("Listening history", Icons.Default.History, "History");

    /** Each shortcut keeps its own library shape, so the list reads at a glance. */
    val shape: androidx.graphics.shapes.RoundedPolygon get() = when (this) {
        Stats -> BrinkShapes.StatsHero; Downloads -> MaterialShapes.Cookie4Sided; Files -> MaterialShapes.Gem
        Liked -> MaterialShapes.Heart; Bookmarks -> MaterialShapes.Clover4Leaf; History -> MaterialShapes.Cookie6Sided
    }
}

/** Podcasts · days listened · time saved, as in the Pocket Casts profile. Tapping opens Stats. */
@Composable
private fun BrinkProfileStatsStrip(podcasts: Int, daysListened: Int, savedMs: Long, onOpen: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val figures = listOf(podcasts.toString() to if (podcasts == 1) "Podcast" else "Podcasts",
        daysListened.toString() to if (daysListened == 1) "Day listened" else "Days listened",
        brinkDuration(savedMs) to "Saved")
    // A connected tonal trio: outer corners large, joined corners tight, each figure in its own container role.
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        figures.forEachIndexed { index, (value, label) ->
            val (container, content) = brinkPastelPair(index)
            val outer = 28.dp; val inner = 6.dp
            val shape = RoundedCornerShape(topStart = if (index == 0) outer else inner, bottomStart = if (index == 0) outer else inner,
                topEnd = if (index == figures.lastIndex) outer else inner, bottomEnd = if (index == figures.lastIndex) outer else inner)
            Surface(onClick = { haptic(false); onOpen() }, shape = shape, color = container, contentColor = content,
                modifier = Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(value, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1)
                    Text(label, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

/** Refresh now with the last refresh time (Pocket Casts profile refresh section). */
@Composable
private fun BrinkRefreshSection(state: BrinkState, model: BrinkViewModel) {
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(when {
            state.refreshing -> "Refreshing…"
            state.lastRefreshAt > 0 -> "Last refreshed " + android.text.format.DateUtils.getRelativeTimeSpanString(state.lastRefreshAt).toString().lowercase()
            else -> "Not refreshed yet"
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(onClick = model::refreshLibrary, enabled = !state.refreshing && state.loaded && !state.restoring,
            shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Refresh now")
        }
    }
}
