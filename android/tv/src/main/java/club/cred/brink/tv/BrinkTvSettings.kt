package club.cred.brink.tv

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import club.cred.brink.BrinkAccountViewModel
import club.cred.brink.BrinkDriveViewModel
import club.cred.brink.BrinkGoogleSync
import club.cred.brink.BrinkGoogleSyncClient
import club.cred.brink.BrinkGoogleSyncPhase
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.BrinkViewModel
import club.cred.brink.DriveAction
import club.cred.brink.R
import club.cred.brink.brinkPastelAccent
import club.cred.brink.rememberBrinkGoogleSignIn
import club.cred.brink.rememberBrinkLocalNetworkAccess
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Launches Google's Drive consent for "Connect Google Drive" (sign-in has its own host in shared code). */
@Composable
internal fun BrinkTvDriveAuthorizationHost() {
    val context = LocalContext.current
    val drive: BrinkDriveViewModel = viewModel()
    val storage by drive.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) drive.cancelled()
        else try {
            drive.authorizationResult(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data))
        } catch (error: Exception) {
            drive.failed(error)
        }
    }
    LaunchedEffect(storage.resolution) {
        val request = storage.resolution ?: return@LaunchedEffect
        drive.resolutionLaunched()
        try { launcher.launch(request) } catch (error: Exception) { drive.failed(error) }
    }
}

/** Sign-in for Home's welcome panel; null when this build has no Google sign-in. */
@Composable
internal fun rememberTvSignIn(requester: String): (() -> Unit)? {
    if (!BrinkGoogleSyncClient.available) return null
    val accounts: BrinkAccountViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val signIn = rememberBrinkGoogleSignIn(requester)
    return if (account.account == null) signIn else null
}

private val SkipBackChoices = listOf(5, 10, 15, 30, 45, 60)
private val SkipForwardChoices = listOf(10, 15, 30, 45, 60, 90)
private fun next(choices: List<Int>, value: Int) = choices.firstOrNull { it > value } ?: choices.first()

/** Settings use the monochrome canvas with fixed pastel accents on each group's badge. */
@Composable
internal fun TvSettings(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    val context = LocalContext.current
    val focus = rememberInitialFocus()
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300),
        contentPadding = PaddingValues(start = TvHorizontalMargin, end = TvHorizontalMargin, top = BrinkSpacing.space200, bottom = BrinkSpacing.space600)) {
        item { SettingsGroup(0, Icons.Filled.AccountCircle, "Account and sync") { TvAccount(model, Modifier.focusRequester(focus)) } }
        item {
            SettingsGroup(1, Icons.Filled.PlayArrow, "Playback") {
                val settings = state.playbackSettings
                SettingRow("Skip back", "${settings.skipBackSeconds} seconds") {
                    model.updatePlaybackSettings { it.copy(skipBackSeconds = next(SkipBackChoices, it.skipBackSeconds)) }
                }
                SettingRow("Skip forward", "${settings.skipForwardSeconds} seconds") {
                    model.updatePlaybackSettings { it.copy(skipForwardSeconds = next(SkipForwardChoices, it.skipForwardSeconds)) }
                }
                SettingRow("Trim silence", if (state.skipSilence) "On" else "Off") { model.skipSilence(!state.skipSilence) }
                SettingRow("Volume boost", if (settings.volumeBoost) "On" else "Off") { model.volumeBoost(!settings.volumeBoost) }
            }
        }
        item {
            SettingsGroup(2, Icons.Filled.Wifi, "Network") {
                val (allowed, request) = rememberBrinkLocalNetworkAccess()
                Text(if (allowed) "Brink can reach podcasts and media on your home network."
                    else "Allow local network access to play private feeds or media served from your home network.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!allowed) TvAction(stringResource(R.string.brink_local_network_allow), request)
            }
        }
        item {
            SettingsGroup(3, Icons.Filled.Info, "About") {
                Text("Brink for TV $version", style = MaterialTheme.typography.titleMedium)
                SettingRow("Open source licences", "") { navigate(TvRoute.Licenses) }
            }
        }
    }
}

@Composable
private fun TvAccount(model: BrinkViewModel, modifier: Modifier) {
    if (!BrinkGoogleSyncClient.available) {
        Text(stringResource(R.string.brink_ui2_sync_unavailable_build), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val accounts: BrinkAccountViewModel = viewModel()
    val drive: BrinkDriveViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val storage by drive.state.collectAsStateWithLifecycle()
    val phase by BrinkGoogleSync.status.collectAsStateWithLifecycle()
    val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
    val signIn = rememberBrinkGoogleSignIn("tv-settings")
    val ready = !account.busy && !storage.busy
    var confirmSignOut by remember(account.account) { mutableStateOf(false) }
    val user = account.account
    if (user == null) {
        Text("Sign in with the Google account you use with Brink on your phone. Your podcasts, Up Next, playlists and listening progress sync both ways.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TvAction(if (account.busy) "Signing in…" else "Sign in with Google", signIn, modifier, primary = true, enabled = ready,
            icon = { Image(painterResource(R.drawable.brink_google_g), null, Modifier.size(20.dp)) })
    } else {
        Text(listOf(user.name, user.email).filter { it.isNotBlank() }.distinct().joinToString(" · "),
            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val status = if (recovery.label != 0 && recovery != club.cred.brink.BrinkSignInRecovery.Off) stringResource(recovery.label)
            else stringResource(phase.label)
        Text(status, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            when {
                storage.account == null -> TvAction(stringResource(R.string.brink_ui_connect_google_drive_4406cf),
                    { drive.authorize(DriveAction.CONNECT, model) }, modifier, primary = true, enabled = ready)
                phase == BrinkGoogleSyncPhase.Reconnect -> TvAction("Sign in again", signIn, modifier, primary = true, enabled = ready)
                recovery.canRetry -> TvAction("Try again", { accounts.retryBackupCheck("tv-settings") }, modifier, enabled = ready)
                else -> TvAction(stringResource(R.string.brink_sync_now), BrinkGoogleSync::refresh, modifier,
                    enabled = ready && phase != BrinkGoogleSyncPhase.Checking)
            }
            TvAction(if (confirmSignOut) "Sign out of this TV?" else stringResource(R.string.brink_ui_sign_out_48f0d3), {
                if (confirmSignOut) accounts.signOut() else confirmSignOut = true
            }, enabled = ready)
        }
        if (confirmSignOut) Text("Signing out keeps this TV's library. Press again to sign out.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    account.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    storage.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun SettingsGroup(accent: Int, icon: ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.widthIn(max = 880.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .padding(BrinkSpacing.space300), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(brinkPastelAccent(accent)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.Black)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    TvTile(onClick = onClick, Modifier.fillMaxWidth(), container = MaterialTheme.colorScheme.surface, focusedScale = 1.02f,
        shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------- Licences

private val tvLicenses = listOf(
    "Notices" to "licenses/pocketcasts/NOTICES.txt", "MPL 2.0" to "licenses/pocketcasts/MPL-2.0.txt",
    "Google Sans Flex" to "licenses/google-sans/OFL.txt", "Haze" to "licenses/haze/LICENSE.txt", "Haze notices" to "licenses/haze/NOTICE.txt",
    "ZXing" to "licenses/zxing/LICENSE.txt", "ZXing notices" to "licenses/zxing/NOTICE.txt")

@Composable
internal fun TvLicenses() {
    val context = LocalContext.current
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sources by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            context.assets.list("licenses/pocketcasts/sources").orEmpty().filter { it.endsWith(".kt.txt") }.sorted()
                .map { it.removeSuffix(".kt.txt") to "licenses/pocketcasts/sources/$it" }
        }
    }
    Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space500)) {
        val focus = rememberInitialFocus()
        val entries = tvLicenses + sources
        LazyColumn(Modifier.width(340.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space125),
            contentPadding = PaddingValues(BrinkSpacing.space100)) {
            item { Text("Open source licences", style = MaterialTheme.typography.titleLarge) }
            items(entries.size) { index ->
                val entry = entries[index]
                TvTile(onClick = { open = entry }, Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(focus) else Modifier)) {
                    Text(entry.first, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space150))
                }
            }
        }
        val document = open
        if (document == null) Text("Choose a document.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            val paragraphs by produceState<List<String>?>(null, document) {
                value = try { withContext(Dispatchers.IO) {
                    context.assets.open(document.second).bufferedReader().use { it.readText() }.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
                } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { listOf("This document could not be loaded.") }
            }
            ReadableText(paragraphs, Modifier.weight(1f).fillMaxHeight(), monospace = document.second.endsWith(".kt.txt"))
        }
    }
}
