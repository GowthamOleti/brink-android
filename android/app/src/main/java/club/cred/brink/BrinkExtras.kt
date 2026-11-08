@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { Text("Welcome to Brink", style = MaterialTheme.typography.displaySmall) }
        item { LinearWavyProgressIndicator(progress = { (step + 1) / 3f }, modifier = Modifier.fillMaxWidth()) }
        when (step) {
            0 -> {
                item { Text("Make room for curiosity.", style = MaterialTheme.typography.headlineMedium) }
                item { Text("Podcasts and your next good idea, together. Your library works offline. Back it up to Google Drive to bring it to your next Android phone.") }
                item { OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth()) { Text("Already use Brink? Restore your library") } }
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
fun ProfileScreen(state: BrinkState, model: BrinkViewModel, onBackup: () -> Unit, onRestore: () -> Unit, onImport: () -> Unit, onSettings: () -> Unit) {
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val profile by extras.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalBrinkHaptic.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var topicsOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.AccountCircle, null, Modifier.size(64.dp))
                Text(profile.displayName.ifBlank { "Brink Listener" }, style = MaterialTheme.typography.headlineMedium)
                Text("On this device · backed up with your library")
                TextButton(onClick = { haptic(false); name = profile.displayName; editing = true }) { Text("Edit name") }
            }
        } }
        item { Text("Your listening", style = MaterialTheme.typography.titleLarge) }
        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(Modifier.weight(1f)) { Column(Modifier.padding(16.dp)) { Text("${state.totalListeningMs / 60_000}", style = MaterialTheme.typography.headlineMedium); Text("minutes listened") } }
            Card(Modifier.weight(1f)) { Column(Modifier.padding(16.dp)) { Text("${state.history.size}", style = MaterialTheme.typography.headlineMedium); Text("episodes in history") } }
        } }
        item { Text("${state.followed.size} followed shows · ${state.liked.size} liked episodes · ${state.bookmarks.size} bookmarks") }
        item { ProfileAction("Your interests", profile.topics.sorted().joinToString().ifBlank { "Choose your topics" }, Icons.Default.Interests) { topicsOpen = !topicsOpen } }
        if (topicsOpen) items(brinkTopics.chunked(2)) { row -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { topic -> BrinkSelectionChip(selected = topic in profile.topics, onClick = { extras.setTopics(toggle(profile.topics, topic)) }, label = { Text(topic) }, modifier = Modifier.weight(1f)) } } }
        item { ProfileAction("Import podcasts", "Bring subscriptions from an OPML file", Icons.Default.FileOpen, onImport) }
        item { ProfileAction("Library Backup", "Google Drive backups and portable file copies", Icons.Default.SaveAlt, onBackup) }
        item { ProfileAction("Restore library", "Choose a Brink Android backup", Icons.Default.Restore, onRestore) }
        item { ProfileAction("Settings", "Appearance, haptics and playback", Icons.Default.Settings, onSettings) }
        item { ProfileAction("Personalize again", "Repeat the welcome and topic setup", Icons.Default.AutoAwesome) { extras.resetOnboarding() } }
        item { ProfileAction("Privacy policy", "Read Brink's privacy policy", Icons.Default.PrivacyTip) { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") } }
        item { ProfileAction("About Brink", "Visit the Brink website", Icons.Default.Info) { openBrinkLink(context, "https://www.gowthamoleti.com/brink") } }
        item { Text("Your library works offline. Connect Google Drive in Library Backup to save a recovery copy for another Android phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Your name") },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { haptic(true); extras.updateName(name); editing = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

@Composable
private fun ProfileAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    Card(onClick = { haptic(false); onClick() }, modifier = Modifier.fillMaxWidth()) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(subtitle) }, leadingContent = { Icon(icon, null) })
    }
}
private fun openBrinkLink(context: android.content.Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme !in listOf("http", "https")) return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}
