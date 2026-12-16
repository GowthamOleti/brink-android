@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.net.toUri

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal typealias BrinkPaywallContent = @Composable (feature: BrinkPlusFeature?, onClose: () -> Unit, openAppleAccess: () -> Unit) -> Unit

@Composable
internal fun ProfileScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, onSettings: (BrinkSettingsCategory?) -> Unit,
    onImportOpml: () -> Unit, onBackup: () -> Unit, onExpectedReleases: () -> Unit, onCollection: (String) -> Unit, opening: Int = 0, accountOpening: Int = 0) {
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    if (devicesOpen) BrinkDevicesSheet { devicesOpen = false }
    var statsOpen by rememberSaveable { mutableStateOf(false) }
    var accountOpen by rememberSaveable { mutableStateOf(false) }
    var personalizing by rememberSaveable { mutableStateOf(false) }
    // Pages keep their state while you visit Settings or a collection and come back. A fresh tap on the Profile
    // button (a new [opening]) starts at Profile itself: it used to reopen Account or Stats, wherever you last were.
    var seenOpening by rememberSaveable { mutableIntStateOf(opening) }
    if (seenOpening != opening) {
        seenOpening = opening; statsOpen = false; accountOpen = false; personalizing = false
    }
    // "Use iPhone purchase" on the paywall lands here, on Account, where Apple sign-in lives.
    var seenAccountOpening by rememberSaveable { mutableIntStateOf(accountOpening) }
    if (seenAccountOpening != accountOpening) {
        seenAccountOpening = accountOpening; statsOpen = false; personalizing = false; accountOpen = true
    }
    val profileList = rememberLazyListState()
    val accountList = rememberLazyListState()
    // BrinkApp hosts the paywall, above every page and the player.
    val playPaywall = brinkPlayPaywall
    val openPaywall = LocalBrinkPlusPaywall.current
    val openStats = brinkPlusGate(BrinkPlusFeature.ListeningStats) { statsOpen = true }
    // Listening stats and the account page slide in over the profile like any deeper page.
    BrinkSubpageTransition(statsOpen, depth = { if (it) 1 else 0 }, label = "Profile stats") { showingStats ->
        if (showingStats) {
            BrinkStatsScreen(state, model) { statsOpen = false }
            return@BrinkSubpageTransition
        }
        androidx.activity.compose.BackHandler(accountOpen) { accountOpen = false }
        val extras: BrinkExtrasViewModel = viewModel(key = "brink-extras")
        val profile by extras.state.collectAsStateWithLifecycle()
        val importingPhoto by extras.photoLoading.collectAsStateWithLifecycle()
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
        var deleting by rememberSaveable { mutableStateOf(false) }
        val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
        var saveGoogleName by rememberSaveable { mutableStateOf(false) }
        val signIn = rememberBrinkGoogleSignIn("profile") { saveGoogleName = true }
        LaunchedEffect(saveGoogleName, recovery) {
            if (!saveGoogleName || recovery.pending) return@LaunchedEffect
            saveGoogleName = false
            if (recovery == BrinkSignInRecovery.NoBackup && profile.displayName.isBlank()) {
                account.account?.firstName?.takeIf { it.isNotBlank() }?.let(extras::updateName)
            }
        }
        val google = account.account
        val driveConnected = rememberBrinkDriveConnected()
        val shownName = profile.displayName.ifBlank { google?.name.orEmpty() }
        val context = LocalContext.current
        val photoEnabled = enabled && !profile.loading && !importingPhoto
        val photoFailed = stringResource(R.string.brink_profile_photo_failed)
        val photoPickerFailed = stringResource(R.string.brink_profile_photo_picker_failed)
        var editingPhoto by rememberSaveable { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null && enabled) extras.updatePhoto(uri) { model.message(photoFailed) }
        }
        val choosePhoto = {
            editingPhoto = false
            try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            catch (_: Exception) { model.message(photoPickerFailed) }
        }
        if (personalizing) {
            BrinkPersonalizationDialog(model, state) { personalizing = false }
        }
        BrinkSubpageTransition(accountOpen, depth = { if (it) 1 else 0 }, label = "Profile account") { showingAccount ->
            LazyColumn(Modifier.fillMaxSize(), state = if (showingAccount) accountList else profileList,
                contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                    top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                item(key = "profile-toolbar") {
                    BrinkDetailTopBar(
                        title = if (showingAccount) brinkUiLabel("Account") else stringResource(R.string.brink_ui_profile_d696a3),
                        onBack = if (showingAccount) ({ accountOpen = false }) else onBack,
                    ) {
                        if (!showingAccount) FilledTonalIconButton(onClick = { haptic(false); onSettings(null) }, enabled = enabled,
                            shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                            Icon(BrinkSymbols.Settings, stringResource(R.string.brink_ui_settings_74a883))
                        }
                    }
                }
                if (showingAccount) {
                    item(key = "profile-identity") {
                        BrinkSettingsSection(brinkUiLabel("Account"), bottomSpacing = 0.dp) {
                            BrinkSettingsAction(stringResource(R.string.brink_ui_your_name_2c6b2e), shownName, BrinkSymbols.Edit, enabled, literal = true) {
                                name = shownName; editing = true
                            }
                            if (google == null) {
                                Box(Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
                                    BrinkGoogleSignInButton(enabled = enabled && !account.busy && !applePending, onClick = signIn)
                                }
                            } else {
                                BrinkSettingsAction(stringResource(R.string.brink_ui_sign_out_48f0d3), google.email,
                                    BrinkSymbols.Logout, enabled && !account.busy && !applePending, literal = true) { signOut = true }
                                if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED && recovery != BrinkSignInRecovery.Off) {
                                    Text(stringResource(recovery.label), Modifier.padding(BrinkSpacing.space200),
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED && (recovery.canRetry || recovery == BrinkSignInRecovery.Off)) {
                                    BrinkSettingsAction(stringResource(R.string.brink_sync_recovery_retry), "", BrinkSymbols.Restore,
                                        enabled && !account.busy && !applePending) { accounts.retryBackupCheck("profile") }
                                }
                            }
                            // Play requires deleting the account from the app. Only accounts signed in here can be deleted.
                            if (google != null || appleState.signedIn) {
                                BrinkSettingsAction(stringResource(R.string.brink_account_delete), stringResource(R.string.brink_account_delete_detail),
                                    BrinkSymbols.DeleteOutline, enabled && !account.busy && !applePending) { deleting = true }
                            }
                            account.message?.let {
                                Text(it, Modifier.padding(BrinkSpacing.space200), style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (google != null || !BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED) item(key = "profile-restore") {
                        ProfileLink(stringResource(R.string.brink_ui_library_backup_3bc589), BrinkSymbols.CloudDone, 2,
                            subtitle = stringResource(R.string.brink_profile_backup_account_detail),
                            enabled = enabled && !account.busy, onClick = onBackup)
                    }
                    if (playPaywall != null) item(key = "account-play-billing") {
                        BrinkPlusProfileEntry(enabled) { openPaywall(null) }
                    }
                    if (BuildConfig.APPLE_SIGN_IN_ENABLED || appleState.signedIn) item(key = "profile-brink-plus") {
                        BrinkAppleAccessControls(Modifier.fillMaxWidth(),
                            enabled = enabled && !account.busy, transferModel = model,
                            transferEnabled = !state.iphoneBackupPreparing)
                    }
                    item(key = "profile-interests") {
                        BrinkSettingsSection(stringResource(R.string.brink_ui_interests_756aae), bottomSpacing = 0.dp) {
                            BrinkSettingsAction(stringResource(R.string.brink_ui_your_topics_04f8da),
                                profile.topics.sorted().map { brinkTopicLabel(it) }.joinToString(), BrinkSymbols.Interests, enabled) { topicsOpen = !topicsOpen }
                            if (topicsOpen) FlowRow(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                brinkTopics.forEach { topic ->
                                    BrinkSelectionChip(selected = topic in profile.topics, enabled = enabled,
                                        onClick = { haptic(false); extras.setTopics(toggle(profile.topics, topic)) }, label = { Text(brinkTopicLabel(topic)) })
                                }
                            }
                            BrinkSettingsAction(stringResource(R.string.brink_ui_personalize_again_a06941),
                                stringResource(R.string.brink_onboarding_replay_detail),
                                BrinkSymbols.AutoAwesome, enabled) { personalizing = true }
                        }
                    }
                    return@LazyColumn
                }
                item(key = "profile-overview") {
                    Column(Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkProfileAvatar(shownName, profile.photo, google?.photoUrl, photoEnabled, importingPhoto,
                            openAccount = { haptic(false); accountOpen = true }, edit = {
                                haptic(false)
                                if (profile.photo == null) choosePhoto() else editingPhoto = true
                            })
                        if (shownName.isNotBlank()) Text(shownName, style = MaterialTheme.typography.headlineSmallEmphasized)
                        Text(stringResource(R.string.brink_profile_listened_for), Modifier.padding(top = BrinkSpacing.space100),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val (pill, pillInk) = brinkPastelPair(2)
                        FilledTonalButton(onClick = { haptic(false); openStats() },
                            shapes = ButtonDefaults.shapes(shape = CircleShape),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = pill, contentColor = pillInk),
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
                            // The Stats page this opens counts from its own store, which "Reset listening stats" clears;
                            // the playback total shown here kept the old figure after a reset.
                            // With detailed stats off the stats store stops counting, so Profile follows the listening
                            // history total instead; it froze while you kept listening.
                            val detailed = state.librarySettings.collectDetailedStats
                            val listened by produceState(if (!detailed) state.totalListeningMs else BrinkPageMemory.get<Result<BrinkListeningStats>>(BrinkPageMemory.key("stats"))
                                ?.getOrNull()?.listenedMs ?: state.totalListeningMs, state.totalListeningMs, state.restoring, detailed) {
                                if (state.restoring) return@produceState
                                if (!detailed) { value = state.totalListeningMs; return@produceState }
                                try { value = model.listeningStats().listenedMs }
                                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (_: Exception) { /* Keep the last figure. */ }
                            }
                            BrinkListeningValue(brinkDuration(listened), MaterialTheme.typography.displaySmallEmphasized,
                                order = listened)
                            Spacer(Modifier.width(BrinkSpacing.space100))
                            Icon(BrinkSymbols.KeyboardArrowRight, stringResource(R.string.brink_profile_view_stats))
                        }
                    }
                }
                // Signed in before Drive was granted (or the grant was declined): nothing backs up or syncs until it is.
                if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED && google != null && !driveConnected && !recovery.pending) {
                    item(key = "profile-turn-on-sync") {
                        ProfileLink(stringResource(R.string.brink_ui2_turn_on_sync), BrinkSymbols.CloudOff, 1,
                            subtitle = stringResource(R.string.brink_ui2_turn_on_sync_detail),
                            enabled = enabled && !account.busy && !applePending, shape = MaterialShapes.Cookie9Sided) {
                            accounts.retryBackupCheck("profile")
                        }
                    }
                }
                if (playPaywall != null) item(key = "profile-membership") {
                    BrinkPlusProfileEntry(enabled) { openPaywall(null) }
                }
                item(key = "profile-settings") {
                    BrinkSettingsSection(stringResource(R.string.brink_ui_settings_74a883), bottomSpacing = 0.dp, nativeSegments = true) {
                        BrinkSettingsDestination(stringResource(R.string.brink_settings_all),
                            stringResource(R.string.brink_settings_all_summary), BrinkSymbols.Settings, 0,
                            ListItemDefaults.segmentedShapes(0, 4), enabled = enabled) { onSettings(null) }
                        BrinkSettingsDestination(stringResource(R.string.brink_settings_category_appearance),
                            stringResource(R.string.brink_settings_theme_summary, brinkUiLabel(state.librarySettings.theme.label)),
                            BrinkSymbols.Palette, 1, ListItemDefaults.segmentedShapes(1, 4), enabled = enabled) {
                            onSettings(BrinkSettingsCategory.Appearance)
                        }
                        BrinkSettingsDestination(brinkUiLabel("Account"), stringResource(R.string.brink_settings_account_summary),
                            BrinkSymbols.Person, 2, ListItemDefaults.segmentedShapes(2, 4), enabled = enabled) { accountOpen = true }
                        BrinkSettingsDestination(stringResource(R.string.brink_profile_system_notifications),
                            stringResource(R.string.brink_settings_android_summary), BrinkSymbols.Notifications, 3,
                            ListItemDefaults.segmentedShapes(3, 4), enabled = enabled) {
                            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                            if (runCatching { context.startActivity(intent) }.isFailure) onSettings(BrinkSettingsCategory.Notifications)
                        }
                    }
                }
                item(key = "profile-import") {
                    BrinkPodcastImportSection(state, model, enabled, onImportOpml,
                        title = stringResource(R.string.brink_profile_import_podcasts), bottomSpacing = BrinkSpacing.space0)
                }
                item(key = "profile-library") {
                    BrinkSettingsSection(brinkUiLabel("Your Library"), bottomSpacing = 0.dp, nativeSegments = true) {
                        val size = BrinkProfileSection.entries.size + 2
                        ProfileLink("Devices", BrinkSymbols.Headphones, 3, enabled = enabled,
                            subtitle = "Control playback or switch devices", shapes = ListItemDefaults.segmentedShapes(0, size)) { devicesOpen = true }
                        ProfileLink(stringResource(R.string.brink_inbox_expected_releases), BrinkSymbols.CalendarToday, 2, enabled = enabled,
                            shape = MaterialShapes.Cookie4Sided, shapes = ListItemDefaults.segmentedShapes(1, size), onClick = onExpectedReleases)
                        BrinkProfileSection.entries.forEachIndexed { index, section ->
                            ProfileLink(brinkUiLabel(section.title), section.icon, section.ordinal + 1, shape = section.shape,
                                shapes = ListItemDefaults.segmentedShapes(index + 2, size)) {
                                if (section == BrinkProfileSection.Stats) openStats() else onCollection(section.collection)
                            }
                        }
                    }
                }
                item(key = "profile-help") {
                    BrinkSettingsSection(brinkUiLabel("Help & support"), bottomSpacing = 0.dp, nativeSegments = true) {
                        ProfileLink(brinkUiLabel("Help & feedback"), BrinkSymbols.HelpOutline, 2, enabled = enabled,
                            shapes = ListItemDefaults.segmentedShapes(0, 2)) {
                            onSettings(BrinkSettingsCategory.Help)
                        }
                        ProfileLink(brinkUiLabel("About"), BrinkSymbols.Info, 4, enabled = enabled,
                            shapes = ListItemDefaults.segmentedShapes(1, 2)) {
                            onSettings(BrinkSettingsCategory.About)
                        }
                    }
                }
                item(key = "profile-refresh") { BrinkRefreshSection(state, model) }
            }
        }
        if (editingPhoto) BrinkAlertDialog(onDismissRequest = { editingPhoto = false },
            title = { Text(stringResource(R.string.brink_profile_edit_photo)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = photoEnabled, onClick = choosePhoto) { Text(stringResource(R.string.brink_profile_choose_photo)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = photoEnabled, onClick = {
                editingPhoto = false
                extras.updatePhoto(null) { model.message(photoFailed) }
            }) { Text(stringResource(R.string.brink_profile_remove_photo)) } })
        if (signOut) BrinkAlertDialog(onDismissRequest = { signOut = false }, title = { Text(stringResource(R.string.brink_ui_sign_out_of_google_c2f02a)) },
            text = { Text(stringResource(R.string.brink_ui_automatic_drive_backups_will_stop_on_this_phone_yo_94eaff)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptic(true); signOut = false; accounts.signOut() }) { Text(stringResource(R.string.brink_ui_sign_out_48f0d3)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { signOut = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        if (deleting) BrinkAccountDeletionDialog(google?.email, appleState.signedIn, account.busy || applePending,
            onDismiss = { deleting = false }) { deleteGoogle, deleteApple ->
            deleting = false
            haptic(true)
            if (deleteGoogle) accounts.deleteAccount()
            if (deleteApple) apple.deleteAccount()
        }
        if (editing) BrinkAlertDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.brink_ui_your_name_2c6b2e)) },
            text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_name_dcd1d5)) }, shape = brinkInputShape()) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled, onClick = { haptic(true); extras.updateName(name); editing = false }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { editing = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

@Composable
private fun BrinkProfileAvatar(name: String, photo: String?, googlePhoto: String?, enabled: Boolean, importing: Boolean,
    openAccount: () -> Unit, edit: () -> Unit) {
    val (container, ink) = brinkPastelPair(0)
    val motion = rememberBrinkListeningEntrance()
    val shape = BrinkShapes.Avatar.toShape()
    val accountLabel = brinkUiLabel("Account")
    Box(Modifier.size(120.dp)) {
        Box(Modifier.align(Alignment.Center).size(112.dp).graphicsLayer {
            val progress = motion.value
            scaleX = .86f + .14f * progress
            scaleY = scaleX
            rotationZ = -8f * (1f - progress)
        }.clip(shape).background(container).clickable(role = Role.Button, onClick = openAccount)
            .semantics { contentDescription = accountLabel }, contentAlignment = Alignment.Center) {
            val monogram = name.trim().firstOrNull()?.uppercaseChar()
            if (monogram == null) Icon(BrinkSymbols.Person, null, Modifier.size(42.dp), tint = ink)
            else Text(monogram.toString(), style = MaterialTheme.typography.headlineLargeEmphasized, color = ink)
            if (photo != null) key(photo) {
                // The decoded photo is kept for the next visit: decoding it each time showed the monogram first.
                val photoMemory = BrinkPageMemory.key("profile:photo:${photo.length}:${photo.hashCode()}")
                val image by produceState(BrinkPageMemory.get<androidx.compose.ui.graphics.ImageBitmap>(photoMemory)) {
                    if (value != null) return@produceState
                    value = BrinkPageMemory.remember(photoMemory,
                        withContext(Dispatchers.IO) { BrinkProfilePhoto.bitmap(photo)?.asImageBitmap() })
                }
                image?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
            } else if (googlePhoto != null) {
                coil3.compose.AsyncImage(googlePhoto, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
        }
        FilledIconButton(edit, enabled = enabled, shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.align(Alignment.BottomEnd).size(48.dp)) {
            if (importing) BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onSurface, size = 24.dp)
            else Icon(BrinkSymbols.Edit, stringResource(R.string.brink_profile_edit_photo))
        }
    }
}

@Composable
private fun BrinkPlusProfileEntry(enabled: Boolean, onClick: () -> Unit) {
    val member = BrinkPlusAccess.locksFeatures && rememberBrinkPlusUnlocked()
    ProfileLink(stringResource(R.string.brink_plus), BrinkSymbols.GraphicEq, 1,
        subtitle = stringResource(when { BrinkClosedBeta.enabled -> R.string.brink_beta_included; member -> R.string.brink_plus_profile_member; else -> R.string.brink_plus_profile_detail }), enabled = enabled,
        shape = MaterialShapes.Cookie9Sided, onClick = onClick)
}

/** Whether Drive is connected for backups and sync, following the connection as it changes. */
@Composable
private fun rememberBrinkDriveConnected(): Boolean {
    val context = LocalContext.current
    val prefs = remember(context) { BrinkDriveBackup.prefs(context) }
    var connected by remember(prefs) { mutableStateOf(prefs.getString("account", null) != null) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == null || key == "account") connected = changed.getString("account", null) != null
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        connected = prefs.getString("account", null) != null
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return connected
}

@Composable
private fun ProfileLink(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Int,
    subtitle: String? = null,
    enabled: Boolean = true,
    shape: androidx.graphics.shapes.RoundedPolygon = MaterialShapes.Circle,
    shapes: ListItemShapes = ListItemDefaults.segmentedShapes(0, 1),
    onClick: () -> Unit,
) {
    val (container, content) = brinkPastelPair(accent)
    val feedback = LocalBrinkFeedback.current
    SegmentedListItem(
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        shapes = shapes,
        content = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { BrinkShapedIcon(icon, shape, container, content, size = 36.dp) },
        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
        enabled = enabled,
        modifier = Modifier.heightIn(min = 56.dp),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

internal fun openBrinkLink(context: android.content.Context, url: String) {
    val uri = url.toUri()
    if (uri.scheme !in listOf("http", "https")) return
    val intent = Intent(Intent.ACTION_VIEW, uri)
    // iPhone "Open in Browser" off: links open in Brink as a Custom Tab where the browser supports one
    // (the session extra needs no library); on, they open in the default browser app.
    if (!BrinkPlaybackSettingsStore(context).snapshot().openInBrowser)
        intent.putExtras(android.os.Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
    runCatching { context.startActivity(intent) }
}


/** Settings → Import & export: OPML export of followed podcasts. */
@Composable
internal fun BrinkOpmlExportAction(model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by rememberSaveable { mutableStateOf(false) }
    var askPrivate by rememberSaveable { mutableStateOf(false) }
    var includePrivate by rememberSaveable { mutableStateOf(true) }
    val canExport by rememberUpdatedState(enabled)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri == null) exporting = false
        else scope.launch {
            try {
                check(canExport) { "Wait for your library to finish loading or restoring, then try exporting again." }
                val count = BrinkOpmlExport.export(context.applicationContext, uri, includePrivate)
                model.message(BrinkNotice.plural(R.plurals.brink_msg_exported_podcast_subscriptions_551e71, count))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { model.messageFor(failure, R.string.brink_msg_subscriptions_could_not_be_exported_try_34ff38) }
            finally { exporting = false }
        }
    }
    BrinkSettingsAction(stringResource(if (exporting) R.string.brink_ui_exporting_podcasts_690276 else R.string.brink_ui_export_podcasts_opml_e33072),
        stringResource(R.string.brink_ui_save_followed_podcast_subscriptions_as_a_d7152e),
        BrinkSymbols.FileUpload, enabled && !exporting) { askPrivate = true }
    fun start(withPrivate: Boolean) {
        askPrivate = false; includePrivate = withPrivate; exporting = true
        try { launcher.launch("Brink-subscriptions.opml") } catch (_: Exception) { exporting = false; model.message(R.string.brink_msg_the_file_picker_could_not_open_please_tr_317e9b) }
    }
    // iPhone asks whether private feeds go in the file: their links can carry a personal access key.
    if (askPrivate) BrinkAlertDialog(onDismissRequest = { askPrivate = false },
        title = { Text(stringResource(R.string.brink_p15_au_opml_private_title)) },
        text = { Text(stringResource(R.string.brink_p15_au_opml_private_body)) },
        confirmButton = { TextButton(onClick = { start(false) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_p15_au_opml_public_only)) } },
        dismissButton = { TextButton(onClick = { start(true) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_p15_au_opml_include_private)) } })
}

internal enum class BrinkProfileSection(val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val collection: String) {
    Stats("Listening stats", BrinkSymbols.BarChart, ""), Downloads("Downloads", BrinkSymbols.Download, "Downloads"),
    Files("Files", BrinkSymbols.AudioFile, "Files"), Liked("Liked", BrinkLibraryCollection.Liked.icon, "Liked"),
    Bookmarks("Bookmarks", BrinkSymbols.BookmarkBorder, "Bookmarks"), History("Listening history", BrinkSymbols.History, "History"),
    Archive("Archive", BrinkSymbols.Archive, "Archive");

    /** Each shortcut keeps its own library shape, so the list reads at a glance. */
    val shape: androidx.graphics.shapes.RoundedPolygon get() = when (this) {
        Stats -> BrinkShapes.StatsHero; Downloads -> BrinkLibraryCollection.Downloads.shape; Files -> MaterialShapes.Gem
        Liked -> BrinkLibraryCollection.Liked.shape; Bookmarks -> BrinkLibraryCollection.Bookmarks.shape; History -> MaterialShapes.Cookie6Sided
        Archive -> MaterialShapes.Square
    }
}

@Composable
private fun BrinkRefreshSection(state: BrinkState, model: BrinkViewModel) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(when {
            state.refreshing -> stringResource(R.string.brink_ui_refreshing_961411)
            state.lastRefreshAt > 0 -> stringResource(R.string.brink_ui_last_refreshed_b8409f,
                android.text.format.DateUtils.getRelativeTimeSpanString(state.lastRefreshAt).toString().lowercase())
            else -> stringResource(R.string.brink_ui_not_refreshed_yet_57ca3b)
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(onClick = model::refreshLibrary, enabled = !state.refreshing && state.loaded && !state.restoring,
            shapes = ButtonDefaults.shapes()) {
            Icon(BrinkSymbols.Refresh, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_refresh_now_148677))
        }
    }
}
