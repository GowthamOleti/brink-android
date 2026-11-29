@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
internal fun ProfileScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, onSettings: (BrinkSettingsCategory?) -> Unit,
    onCollection: (String) -> Unit) {
    var statsOpen by rememberSaveable { mutableStateOf(false) }
    var accountOpen by rememberSaveable { mutableStateOf(false) }
    var personalizing by rememberSaveable { mutableStateOf(false) }
    val profileList = rememberLazyListState()
    val accountList = rememberLazyListState()
    if (statsOpen) {
        BrinkStatsScreen(state, model) { statsOpen = false }
        return
    }
    androidx.activity.compose.BackHandler(accountOpen) { accountOpen = false }
    val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
    val profile by extras.state.collectAsStateWithLifecycle()
    val haptic = LocalBrinkHaptic.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var topicsOpen by rememberSaveable { mutableStateOf(false) }
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed && profile.loaded
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    val applePending = appleState.busy || appleState.waitingForBrowser
    var signOut by rememberSaveable { mutableStateOf(false) }
    val signIn = rememberBrinkGoogleSignIn("profile") { google ->
        if (profile.displayName.isBlank() && google.firstName.isNotBlank()) extras.updateName(google.firstName)
    }
    val google = account.account
    val shownName = profile.displayName.ifBlank { google?.name.orEmpty() }
    val context = LocalContext.current
    if (personalizing) {
        BrinkPersonalizationDialog(model, state) { personalizing = false }
    }
    LazyColumn(Modifier.fillMaxSize(), state = if (accountOpen) accountList else profileList,
        contentPadding = PaddingValues(start = BrinkSpacing.large, end = BrinkSpacing.large,
            top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.gutter),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
        item(key = "profile-toolbar") {
            BrinkDetailTopBar(
                title = if (accountOpen) brinkUiLabel("Account") else stringResource(R.string.brink_ui_profile_d696a3),
                onBack = if (accountOpen) ({ accountOpen = false }) else onBack,
            ) {
                if (!accountOpen) FilledTonalIconButton(onClick = { haptic(false); onSettings(null) }, enabled = enabled,
                    shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Settings, stringResource(R.string.brink_ui_settings_74a883))
                }
            }
        }
        if (accountOpen) {
            item(key = "profile-identity") {
                BrinkSettingsSection(brinkUiLabel("Account"), bottomSpacing = 0.dp) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_your_name_2c6b2e), shownName, Icons.Default.Edit, enabled) {
                        name = shownName; editing = true
                    }
                    if (google == null) {
                        Box(Modifier.fillMaxWidth().padding(16.dp)) {
                            BrinkGoogleSignInButton(enabled = enabled && !account.busy && !applePending, onClick = signIn)
                        }
                    } else {
                        BrinkSettingsAction(stringResource(R.string.brink_ui_sign_out_48f0d3), google.email,
                            Icons.AutoMirrored.Filled.Logout, enabled && !account.busy && !applePending) { signOut = true }
                    }
                    account.message?.let {
                        Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item(key = "profile-brink-plus") {
                BrinkAppleAccessControls(Modifier.fillMaxWidth(),
                    enabled = enabled && !account.busy, transferModel = model,
                    transferEnabled = !state.iphoneBackupPreparing)
            }
            item(key = "profile-interests") {
                BrinkSettingsSection(stringResource(R.string.brink_ui_interests_756aae), bottomSpacing = 0.dp) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_your_topics_04f8da),
                        profile.topics.sorted().joinToString(), Icons.Default.Interests, enabled) { topicsOpen = !topicsOpen }
                    if (topicsOpen) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        brinkTopics.forEach { topic ->
                            BrinkSelectionChip(selected = topic in profile.topics, enabled = enabled,
                                onClick = { haptic(false); extras.setTopics(toggle(profile.topics, topic)) }, label = { Text(topic) })
                        }
                    }
                    BrinkSettingsAction(stringResource(R.string.brink_ui_personalize_again_a06941),
                        stringResource(R.string.brink_onboarding_replay_detail),
                        Icons.Default.AutoAwesome, enabled) { personalizing = true }
                }
            }
            return@LazyColumn
        }
        item(key = "profile-overview") {
            Column(Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                val (avatarColor, avatarInk) = brinkPastelPair(0)
                val accountLabel = if (shownName.isBlank()) brinkUiLabel("Account") else "$shownName · ${brinkUiLabel("Account")}"
                FilledTonalIconButton(onClick = { haptic(false); accountOpen = true },
                    shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(84.dp)
                        .semantics { contentDescription = accountLabel }) {
                    BrinkShapedBadge(BrinkShapes.Avatar, avatarColor, size = 76.dp) {
                        val monogram = shownName.trim().firstOrNull()?.uppercaseChar()
                        if (monogram != null) Text(monogram.toString(), style = MaterialTheme.typography.headlineLargeEmphasized, color = avatarInk)
                        else Icon(Icons.Default.Person, null, Modifier.size(36.dp), tint = avatarInk)
                        google?.photoUrl?.let { photo ->
                            coil3.compose.AsyncImage(model = photo, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(BrinkShapes.Avatar.toShape()))
                        }
                    }
                }
                Text(stringResource(R.string.brink_profile_listened_for), Modifier.padding(top = BrinkSpacing.medium),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(brinkDuration(state.totalListeningMs), style = MaterialTheme.typography.displaySmallEmphasized)
                TextButton(onClick = { haptic(false); statsOpen = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_profile_view_stats))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
                }
            }
        }
        item(key = "profile-settings") {
            BrinkSettingsSection(stringResource(R.string.brink_ui_settings_74a883), bottomSpacing = 0.dp) {
                ProfileLink(brinkUiLabel("App Settings"), Icons.Default.Settings, 0, enabled = enabled) { onSettings(null) }
                ProfileLink(brinkUiLabel("Account"), Icons.Default.Person, 2, enabled = enabled) { accountOpen = true }
                ProfileLink(stringResource(R.string.brink_profile_system_notifications), Icons.Default.Notifications, 3, enabled = enabled) {
                    val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                    if (runCatching { context.startActivity(intent) }.isFailure) onSettings(BrinkSettingsCategory.Notifications)
                }
            }
        }
        item(key = "profile-appearance") {
            BrinkSettingsSection(brinkUiLabel("Look and feel"), bottomSpacing = 0.dp) {
                ProfileLink(stringResource(R.string.brink_profile_theme), Icons.Default.Palette, 1,
                    subtitle = brinkUiLabel(state.librarySettings.theme.label), enabled = enabled) {
                    onSettings(BrinkSettingsCategory.Appearance)
                }
            }
        }
        item(key = "profile-library") {
            BrinkSettingsSection(brinkUiLabel("Your Library"), bottomSpacing = 0.dp) {
                BrinkProfileSection.entries.forEach { section ->
                    ProfileLink(brinkUiLabel(section.title), section.icon, section.ordinal + 1, shape = section.shape) {
                        if (section == BrinkProfileSection.Stats) statsOpen = true else onCollection(section.collection)
                    }
                }
            }
        }
        item(key = "profile-help") {
            BrinkSettingsSection(brinkUiLabel("Help & support"), bottomSpacing = 0.dp) {
                ProfileLink(brinkUiLabel("Help & feedback"), Icons.Default.HelpOutline, 2, enabled = enabled) {
                    onSettings(BrinkSettingsCategory.Help)
                }
                ProfileLink(brinkUiLabel("About"), Icons.Default.Info, 4, enabled = enabled) {
                    onSettings(BrinkSettingsCategory.About)
                }
            }
        }
        item(key = "profile-refresh") { BrinkRefreshSection(state, model) }
    }
    if (signOut) BrinkAlertDialog(onDismissRequest = { signOut = false }, title = { Text(stringResource(R.string.brink_ui_sign_out_of_google_c2f02a)) },
        text = { Text(stringResource(R.string.brink_ui_automatic_drive_backups_will_stop_on_this_phone_yo_94eaff)) },
        confirmButton = { TextButton(onClick = { haptic(true); signOut = false; accounts.signOut() }) { Text(stringResource(R.string.brink_ui_sign_out_48f0d3)) } },
        dismissButton = { TextButton(onClick = { signOut = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (editing) BrinkAlertDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.brink_ui_your_name_2c6b2e)) },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_name_dcd1d5)) }) },
        confirmButton = { TextButton(enabled = enabled, onClick = { haptic(true); extras.updateName(name); editing = false }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun ProfileLink(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Int,
    subtitle: String? = null,
    enabled: Boolean = true,
    shape: androidx.graphics.shapes.RoundedPolygon = MaterialShapes.Circle,
    onClick: () -> Unit,
) {
    val (container, content) = brinkPastelPair(accent)
    val feedback = LocalBrinkFeedback.current
    ListItem(
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        content = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { BrinkShapedIcon(icon, shape, container, content, size = 36.dp) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        enabled = enabled,
        modifier = Modifier.heightIn(min = 56.dp),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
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
    Stats("Listening stats", Icons.Default.BarChart, ""), Downloads("Downloads", Icons.Default.Download, "Downloads"),
    Files("Files", Icons.Default.AudioFile, "Files"), Liked("Liked", Icons.Default.FavoriteBorder, "Liked"),
    Bookmarks("Bookmarks", Icons.Default.BookmarkBorder, "Bookmarks"), History("Listening history", Icons.Default.History, "History"),
    Archive("Archive", Icons.Default.Archive, "Archive");

    /** Each shortcut keeps its own library shape, so the list reads at a glance. */
    val shape: androidx.graphics.shapes.RoundedPolygon get() = when (this) {
        Stats -> BrinkShapes.StatsHero; Downloads -> MaterialShapes.Cookie4Sided; Files -> MaterialShapes.Gem
        Liked -> MaterialShapes.Heart; Bookmarks -> MaterialShapes.Clover4Leaf; History -> MaterialShapes.Cookie6Sided
        Archive -> MaterialShapes.Square
    }
}

@Composable
private fun BrinkRefreshSection(state: BrinkState, model: BrinkViewModel) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Text(when {
            state.refreshing -> "Refreshing…"
            state.lastRefreshAt > 0 -> "Last refreshed " + android.text.format.DateUtils.getRelativeTimeSpanString(state.lastRefreshAt).toString().lowercase()
            else -> "Not refreshed yet"
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(onClick = model::refreshLibrary, enabled = !state.refreshing && state.loaded && !state.restoring,
            shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_refresh_now_148677))
        }
    }
}
