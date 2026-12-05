package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * Pocket Casts Help & feedback: playback troubleshooting and a diagnostics file the listener chooses to share.
 * Diagnostics never include feed URLs, episode titles, notes, account data or listening history.
 */
internal object BrinkDiagnostics {
    fun report(context: Context, state: BrinkState): String = buildString {
        val app = context.applicationContext
        val info = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
        appendLine("Brink for Android ${info?.versionName ?: "?"} (${info?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) } ?: 0})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Low-memory profile: ${BrinkDeviceProfile.from(app).constrained}")
        appendLine("Free storage: ${(app.getExternalFilesDir(null) ?: app.filesDir).usableSpace / (1024 * 1024)} MB")
        appendLine("Network metered: ${BrinkStreamingPolicy.metered(app)}")
        appendLine()
        appendLine("Followed shows: ${state.followed.size} · Up Next: ${state.queue.size} · Playlists: ${state.playlists.size + state.smartPlaylists.size}")
        val downloads = state.downloads.values.groupingBy { download -> when (download.status) {
            DownloadManager.STATUS_SUCCESSFUL -> "saved"; DownloadManager.STATUS_FAILED -> "failed"
            DownloadManager.STATUS_RUNNING -> "running"; DownloadManager.STATUS_PAUSED -> "waiting"; else -> "queued" } }.eachCount()
        appendLine("Downloads: $downloads")
        appendLine("Playback error: ${state.playbackError ?: "none"} · Connected: ${state.connected} · Buffering: ${state.buffering}")
        val s = state.playbackSettings
        appendLine("Speed ${s.speed} · Trim ${s.trimMode} · Boost ${s.volumeBoost} · Focus ${s.playOverNotifications} · Seek accuracy ${s.prioritizeSeekAccuracy} · Cache whole ${s.cacheWholeEpisode}")
        appendLine("Background refresh ${state.librarySettings.backgroundRefresh} · Automatic downloads ${state.downloadAutomation.enabled}")
        appendLine()
        appendLine("Recent app log (this process only):")
        append(recentLog())
    }
    /** Only this app's own log lines (logcat filters by our UID on modern Android), capped and scrubbed of URLs. */
    private fun recentLog(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "400", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText() }.lines().takeLast(400)
            .joinToString("\n") { it.replace(Regex("https?://\\S+"), "<url>") }
    }.getOrElse { "Log unavailable on this device." }
    fun write(context: Context, state: BrinkState): File =
        File(BrinkShareCards.shareDirectory(context), "brink-diagnostics-${System.currentTimeMillis()}.txt").also { it.writeText(report(context, state)) }

    /** Plain-language checks for the error the player is showing. */
    /** [connectionError] is the player's own connection message, which is in the app language rather than English. */
    fun tips(error: String?, connectionError: String? = null): List<Int> = buildList {
        if (error != null && (error == connectionError || error.contains("network", true) || error.contains("connection", true) || error.contains("offline", true)))
            add(R.string.brink_ui2_help_tip_connection)
        if (error != null && (error.contains("format", true) || error.contains("decode", true) || error.contains("unsupported", true)))
            add(R.string.brink_ui2_help_tip_format)
        add(R.string.brink_ui2_help_tip_retry)
        add(R.string.brink_ui2_help_tip_fix_downloads)
        add(R.string.brink_ui2_help_tip_clear_cache)
        add(R.string.brink_ui2_help_tip_diagnostics)
    }
}

/** Shared by Settings → Help & feedback and the player's "Having trouble?" link. */
@Composable
internal fun BrinkHelpContent(state: BrinkState, model: BrinkViewModel) {
    BrinkSettingsSection(stringResource(R.string.brink_ui_playback_problems_6c25a4),
        state.playbackError ?: stringResource(R.string.brink_ui_no_playback_error_right_now_fa54bd)) {
        BrinkDiagnostics.tips(state.playbackError, stringResource(R.string.brink_ui2_playback_error_network)).forEach { tip ->
            ListItem(content = { Text(stringResource(tip), style = MaterialTheme.typography.bodyMedium) }, leadingContent = { Icon(BrinkSymbols.TipsAndUpdates, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        if (state.playbackError != null) BrinkSettingsAction(stringResource(R.string.brink_ui_retry_playback_090c88), "", BrinkSymbols.Refresh, state.connected) { model.retryPlayback() }
    }
    BrinkSettingsSection(stringResource(R.string.brink_ui_feedback_aac77d)) {
        BrinkSettingsAction(stringResource(R.string.brink_ui_share_diagnostics_f6f1db), stringResource(R.string.brink_ui_app_version_device_settings_and_recent_app_log_no__9be322),
            BrinkSymbols.BugReport, !state.sharing) { model.shareDiagnostics() }
        val context = androidx.compose.ui.platform.LocalContext.current
        BrinkSettingsAction(stringResource(R.string.brink_feedback_email), stringResource(R.string.brink_feedback_email_summary, BrinkFeedbackMail.ADDRESS),
            BrinkSymbols.HelpOutline) { model.sendFeedback() }
        val shake by remember(context) { BrinkShakeFeedback.enabled(context) }.collectAsState()
        BrinkSettingsSwitch(stringResource(R.string.brink_feedback_shake_setting), stringResource(R.string.brink_feedback_shake_setting_summary),
            shake, true) { BrinkShakeFeedback.setEnabled(context, it) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_help_on_the_web_4b56e1), stringResource(R.string.brink_ui_guides_and_contact_details_4d5b94), BrinkSymbols.HelpOutline) { openBrinkLink(context, "https://www.gowthamoleti.com/brink") }
    }
}

@Composable
internal fun BrinkPlaybackHelpSheet(state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_having_trouble_446322), onDismiss) { _ -> item { BrinkHelpContent(state, model) } }
}
