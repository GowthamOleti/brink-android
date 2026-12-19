@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat

/** iPhone Notifications: New Episode Alerts, New Episode Badge and Daily Release Digest. */
@Composable
internal fun BrinkReleaseAlertSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val settings = state.playbackSettings
    val context = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.updatePlaybackSettings { it.copy(releaseDigest = true) } else blocked = true
    }
    val livePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.updatePlaybackSettings { it.copy(liveAlerts = true) } else blocked = true
    }
    fun openAppNotifications() {
        runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    BrinkSettingsSection(stringResource(R.string.brink_p15_au_alerts_title), stringResource(R.string.brink_p15_au_alerts_footer)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_alerts), stringResource(R.string.brink_p15_au_alerts_help),
            settings.releaseAlerts, enabled,
            leading = { BrinkSettingsGlyph(BrinkSymbols.NotificationsActive, MaterialShapes.Cookie9Sided, 1) },
        ) { value -> model.updatePlaybackSettings { it.copy(releaseAlerts = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_livealerts),
            stringResource(if (settings.releaseAlerts) R.string.brink_livealerts_help else R.string.brink_livealerts_disabled),
            settings.liveAlerts, enabled && settings.releaseAlerts,
            leading = { BrinkSettingsGlyph(BrinkSymbols.GraphicEq, MaterialShapes.Sunny, 3) },
        ) { value ->
            if (value && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                livePermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else model.updatePlaybackSettings { it.copy(liveAlerts = value) }
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_badge), stringResource(R.string.brink_p15_au_badge_help),
            settings.releaseBadge, enabled && settings.releaseAlerts,
            leading = { BrinkSettingsGlyph(BrinkSymbols.Notifications, MaterialShapes.Clover4Leaf, 2) },
        ) { value -> model.updatePlaybackSettings { it.copy(releaseBadge = value) } }
        if (settings.releaseBadge) {
            val indicator = stringResource(R.string.brink_p15_au_badge_indicator)
            val count = stringResource(R.string.brink_p15_au_badge_count)
            BrinkSettingsChoice(stringResource(R.string.brink_p15_au_badge_style), settings.releaseBadgeCount, listOf(false, true),
                { if (it) count else indicator }, enabled && settings.releaseAlerts) { value ->
                model.updatePlaybackSettings { it.copy(releaseBadgeCount = value) }
            }
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_digest), stringResource(R.string.brink_p15_au_digest_help),
            settings.releaseDigest, enabled && settings.releaseAlerts,
            leading = { BrinkSettingsGlyph(BrinkSymbols.Schedule, MaterialShapes.Sunny, 3) },
        ) { value ->
            if (value && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else model.updatePlaybackSettings { it.copy(releaseDigest = value) }
        }
        BrinkSettingsAction(stringResource(R.string.brink_p15_au_system_notifications), stringResource(R.string.brink_p15_au_system_notifications_help),
            BrinkSymbols.Settings, true) { openAppNotifications() }
    }
    if (blocked) BrinkAlertDialog(onDismissRequest = { blocked = false },
        title = { Text(stringResource(R.string.brink_p15_au_notifications_off)) },
        text = { Text(stringResource(R.string.brink_p15_au_notifications_off_body)) },
        confirmButton = { TextButton(onClick = { blocked = false; openAppNotifications() }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_p15_au_open_settings)) } },
        dismissButton = { TextButton(onClick = { blocked = false }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

/** iPhone Lock Screen & Car, limited to what Android's media session can honour. */
@Composable
internal fun BrinkLockScreenCarSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val settings = state.playbackSettings
    BrinkSettingsSection(stringResource(R.string.brink_p15_au_lock_title)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_lock_scrub), stringResource(R.string.brink_p15_au_lock_scrub_help),
            settings.lockScreenScrub, enabled,
            leading = { BrinkSettingsGlyph(BrinkSymbols.Lock, MaterialShapes.Cookie6Sided, 4) },
        ) { value -> model.updatePlaybackSettings { it.copy(lockScreenScrub = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_legacy_bluetooth), stringResource(R.string.brink_p15_au_legacy_bluetooth_help),
            settings.legacyBluetooth, enabled,
            leading = { BrinkSettingsGlyph(BrinkSymbols.Headphones, MaterialShapes.Pill, 5) },
        ) { value -> model.updatePlaybackSettings { it.copy(legacyBluetooth = value) } }
    }
}

/** iPhone Episode Limits & Links: Hide Played and Archived, and Open in Browser. */
@Composable
internal fun BrinkEpisodeLinkSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val settings = state.playbackSettings
    BrinkSettingsSection(stringResource(R.string.brink_p15_au_links_title)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_hide_played), stringResource(R.string.brink_p15_au_hide_played_help),
            settings.hidePlayedArchived, enabled) { value -> model.updatePlaybackSettings { it.copy(hidePlayedArchived = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_open_browser), stringResource(R.string.brink_p15_au_open_browser_help),
            settings.openInBrowser, enabled) { value -> model.updatePlaybackSettings { it.copy(openInBrowser = value) } }
    }
}
