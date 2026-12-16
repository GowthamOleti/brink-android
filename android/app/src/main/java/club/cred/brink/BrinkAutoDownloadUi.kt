@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.app.DownloadManager
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Turns a show's automatic downloads on or off whichever way they are owned: its own switch, or its place in
 * All followed shows. Turning one on also saves its latest episodes now, as on iPhone.
 */
internal fun BrinkViewModel.setShowAutoDownload(showId: String, enabled: Boolean, plus: Boolean) {
    val state = state.value
    val settings = state.downloadAutomation
    val viaAll = plus && settings.allFollowedShows
    val before = BrinkAutoDownloadShows.isActive(showId, state.followed, state.showPreferences[showId], settings, plus)
    if (viaAll) {
        updateDownloadAutomation { it.copy(allFollowedOptOuts = if (enabled) it.allFollowedOptOuts - showId else it.allFollowedOptOuts + showId) }
        // A show's own switch would keep it downloading after an opt-out.
        if (!enabled && state.showPreferences[showId]?.autoDownload == true) updateShowPreferences(showId) { it.copy(autoDownload = false) }
    } else updateShowPreferences(showId) { it.copy(autoDownload = enabled) }
    if (enabled && !before) {
        val app = getApplication<android.app.Application>()
        BrinkPersistenceExecutor.submit { BrinkDownloadAutomation.queueBackfill(app, showId) }
    }
}

/** Shows downloading new releases now, with Brink+ applied, in followed order. */
@Composable
internal fun rememberBrinkAutoDownloadShows(state: BrinkState, plus: Boolean): List<Show> =
    remember(state.shows, state.followed, state.showPreferences, state.downloadAutomation, plus) {
        val active = BrinkAutoDownloadShows.active(state.followed, state.showPreferences, state.downloadAutomation, plus)
        state.shows.filter { it.id in active }
    }

@Composable
private fun brinkFollowCountLabel(count: Int?): String = when (count) {
    null -> stringResource(R.string.brink_p15_dl_off)
    1 -> stringResource(R.string.brink_p15_dl_latest_episode)
    else -> pluralStringResource(R.plurals.brink_p15_dl_latest_n, count, count)
}

/** Settings › Downloads, laid out as on iPhone: what downloads, then where and when, then automatic cleanup. */
@Composable
internal fun BrinkAutoDownloadSettings(state: BrinkState, model: BrinkViewModel, enabled: Boolean,
    playlistCount: Int, playlistsAvailable: Boolean, openPlaylists: () -> Unit) {
    val paywall = LocalBrinkPlusPaywall.current
    val plus = rememberBrinkPlusUnlocked()
    val resources = androidx.compose.ui.platform.LocalResources.current
    val automation = state.downloadAutomation
    var choosing by rememberSaveable { mutableStateOf(false) }
    val active = rememberBrinkAutoDownloadShows(state, plus)
    BrinkSettingsSection(stringResource(R.string.brink_ui_auto_download_7bfee2), icon = BrinkSymbols.Download) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_automatic_downloads_349326), stringResource(R.string.brink_ui_allow_background_download_rules_27ad66),
            automation.enabled, enabled) { value -> model.updateDownloadAutomation { it.copy(enabled = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_download_shows), icon = BrinkSymbols.Podcasts) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_dl_all_followed), stringResource(R.string.brink_p15_dl_all_followed_help),
            automation.allFollowedShows && plus, enabled) { value ->
            if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) model.updateDownloadAutomation { it.copy(allFollowedShows = value) }
        }
        BrinkSettingsAction(stringResource(R.string.brink_p15_dl_choose_shows),
            pluralStringResource(R.plurals.brink_p15_dl_shows_auto, active.size, active.size), BrinkSymbols.Podcasts, enabled) { choosing = true }
        val followOptions = listOf<Int?>(null) + BrinkDownloadAutomationSettings.FOLLOW_COUNTS
        val followLabels = followOptions.associateWith { brinkFollowCountLabel(it) }
        BrinkSettingsChoice(stringResource(R.string.brink_p15_dl_on_follow),
            if (automation.autoDownloadOnFollow && plus) automation.followDownloadCount else null, followOptions,
            { followLabels.getValue(it) }, enabled) { count ->
            if (count == null) model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = false) }
            else if (brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads))
                model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = true, followDownloadCount = count) }
        }
        BrinkSettingsChoice(stringResource(R.string.brink_ui_limit_per_show_480ff0), automation.perShowLimit, listOf(1, 2, 3, 5, 10),
            { resources.getQuantityString(R.plurals.brink_queue_episodes, it, it) }, enabled) { value -> model.updateDownloadAutomation { it.copy(perShowLimit = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_download_queue), icon = BrinkSymbols.UpNext) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_download_up_next_ba42ff), stringResource(R.string.brink_ui_save_queued_episodes_for_offline_listening_a4bf1e),
            automation.autoDownloadUpNext, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadUpNext = value) } }
        BrinkSettingsAction(stringResource(R.string.brink_ui_download_playlists_automatically_1f4e1b), stringResource(R.string.brink_label_selected, playlistCount),
            BrinkSymbols.Playlists, enabled && playlistsAvailable) { if (brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) openPlaylists() }
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_dl_add_to_up_next), stringResource(R.string.brink_p15_dl_add_to_up_next_help),
            automation.addDownloadsToUpNext, enabled) { value -> model.updateDownloadAutomation { it.copy(addDownloadsToUpNext = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_download_conditions), icon = BrinkSymbols.Wifi) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_on_wi_fi_60e232), stringResource(R.string.brink_ui_manual_downloads_use_the_mobile_data_setting_in_st_c76763),
            automation.wifiOnly, enabled) { value -> model.updateDownloadAutomation { it.copy(wifiOnly = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_while_charging_06587d), stringResource(R.string.brink_ui_applies_to_automatic_downloads_0d13d8),
            automation.onlyWhenCharging, enabled) { value -> model.updateDownloadAutomation { it.copy(onlyWhenCharging = value) } }
    }
    BrinkAutoDownloadCleanupSettings(state, model, enabled)
    if (choosing) BrinkAutoDownloadShowsSheet(state, model) { choosing = false }
}

/** iPhone Storage › Automatic Cleanup: limits for what automatic downloads keep. Manual downloads are never touched. */
@Composable
internal fun BrinkAutoDownloadCleanupSettings(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val automation = state.downloadAutomation
    val constrained = remember(context) { BrinkDeviceProfile.from(context).constrained }
    BrinkSettingsSection(stringResource(R.string.brink_p15_dl_cleanup), stringResource(R.string.brink_p15_dl_cleanup_help)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_p15_dl_delete_after_listening), stringResource(R.string.brink_ui_after_24_hours_keeps_manual_copies_likes_bookmarks_39fe92),
            automation.cleanupPlayed, enabled) { value -> model.updateDownloadAutomation { it.copy(cleanupPlayed = value) } }
        BrinkSettingsChoice(stringResource(R.string.brink_p15_dl_delete_after), automation.cleanupAfterDays, BrinkDownloadAutomationSettings.CLEANUP_DAYS,
            { if (it == 0) resources.getString(R.string.brink_p15_dl_never) else resources.getQuantityString(R.plurals.brink_p15_dl_days, it, it) }, enabled) { days ->
            model.updateDownloadAutomation { it.copy(cleanupAfterDays = days) }
        }
        BrinkSettingsChoice(stringResource(R.string.brink_p15_dl_keep_at_most), automation.keepAtMost, BrinkDownloadAutomationSettings.KEEP_LIMITS,
            { if (it == 0) resources.getString(R.string.brink_ui_no_limit_10850b) else resources.getQuantityString(R.plurals.brink_p15_dl_downloads_count, it, it) }, enabled) { keep ->
            model.updateDownloadAutomation { it.copy(keepAtMost = keep) }
        }
        BrinkSettingsChoice(stringResource(R.string.brink_p15_dl_storage_limit),
            automation.storageLimitMb ?: BrinkDownloadAutomationSettings.defaultStorageMb(constrained), BrinkDownloadAutomationSettings.STORAGE_LIMITS_MB,
            { mb -> if (mb == 0) resources.getString(R.string.brink_ui_no_limit_10850b) else Formatter.formatShortFileSize(context, mb * 1024L * 1024L) }, enabled) { mb ->
            model.updateDownloadAutomation { it.copy(storageLimitMb = mb) }
        }
        Text(stringResource(R.string.brink_p15_dl_storage_limit_help), Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** iPhone "Choose Shows": All followed shows, Download on follow, and a switch for every followed show. */
@Composable
internal fun BrinkAutoDownloadShowsSheet(state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit) {
    val paywall = LocalBrinkPlusPaywall.current
    val plus = rememberBrinkPlusUnlocked()
    val feedback = LocalBrinkFeedback.current
    val automation = state.downloadAutomation
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
    val active = remember(state.followed, state.showPreferences, automation, plus) {
        BrinkAutoDownloadShows.active(state.followed, state.showPreferences, automation, plus)
    }
    BrinkSheet(dismiss) { close ->
        BrinkSheetHeader(stringResource(R.string.brink_p15_dl_choose_shows), close, headerIcon = BrinkSymbols.Podcasts,
            subtitle = pluralStringResource(R.plurals.brink_p15_dl_shows_auto, active.size, active.size))
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
            top = BrinkSpacing.space100, bottom = BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            item(key = "all") {
                BrinkSettingsSection(stringResource(R.string.brink_ui_auto_download_7bfee2), icon = BrinkSymbols.Download) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_dl_all_followed), stringResource(R.string.brink_p15_dl_all_followed_help),
                        automation.allFollowedShows && plus, enabled) { value ->
                        if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) model.updateDownloadAutomation { it.copy(allFollowedShows = value) }
                    }
                    val followOptions = listOf<Int?>(null) + BrinkDownloadAutomationSettings.FOLLOW_COUNTS
                    val followLabels = followOptions.associateWith { brinkFollowCountLabel(it) }
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_dl_on_follow),
                        if (automation.autoDownloadOnFollow && plus) automation.followDownloadCount else null, followOptions,
                        { followLabels.getValue(it) }, enabled) { count ->
                        if (count == null) model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = false) }
                        else if (brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads))
                            model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = true, followDownloadCount = count) }
                    }
                }
            }
            if (followed.isEmpty()) item(key = "no-follows") {
                BrinkAutoDownloadEmpty(stringResource(R.string.brink_p15_dl_no_followed), stringResource(R.string.brink_p15_dl_no_followed_body))
            } else {
                if (active.isEmpty()) item(key = "none") {
                    BrinkAutoDownloadEmpty(stringResource(R.string.brink_p15_dl_none_auto), stringResource(R.string.brink_p15_dl_none_auto_body))
                }
                itemsIndexed(followed, key = { _, show -> show.id }) { index, show ->
                    val on = show.id in active
                    SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, followed.size),
                        content = { Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Cover(show.artwork, size = 40.dp, artworkUrl = show.artworkUrl) },
                        trailingContent = { Switch(on, onCheckedChange = null) }, enabled = enabled,
                        checked = on, onCheckedChange = { feedback(BrinkHaptic.Selection); model.setShowAutoDownload(show.id, it, plus) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                }
            }
        }
    }
}

@Composable
private fun BrinkAutoDownloadEmpty(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space200, horizontal = BrinkSpacing.space100),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Inputs for the Downloads card's wait line that the worker can't record (it doesn't run while they hold). */
internal data class BrinkAutoDownloadLiveConditions(val batterySaver: Boolean, val backgroundRestricted: Boolean)

/**
 * The one line that says why automatic downloads are waiting, if they are. The worker records what held it back
 * last; Battery Saver and background restrictions stop it from running at all, so those are read live.
 */
internal object BrinkAutoDownloadWaitLine {
    sealed interface Line {
        data class Recorded(val reason: BrinkAutoDownloadWait) : Line
        data class Retrying(val count: Int) : Line
        data object BatterySaver : Line
        data object BackgroundRestricted : Line
        data object RefreshOff : Line
    }
    fun line(anyOn: Boolean, recorded: BrinkAutoDownloadWait?, failedAutomatic: Int, live: BrinkAutoDownloadLiveConditions,
        backgroundRefresh: Boolean, showsOn: Boolean): Line? = when {
        !anyOn -> null
        live.backgroundRestricted -> Line.BackgroundRestricted
        recorded == BrinkAutoDownloadWait.StorageLimitFull || recorded == BrinkAutoDownloadWait.StorageLow -> Line.Recorded(recorded)
        live.batterySaver -> Line.BatterySaver
        recorded != null -> Line.Recorded(recorded)
        failedAutomatic > 0 -> Line.Retrying(failedAutomatic)
        // New releases are found by the background refresh; Up Next and playlist downloads don't need it.
        !backgroundRefresh && showsOn -> Line.RefreshOff
        else -> null
    }
}

@Composable
internal fun rememberBrinkAutoDownloadWaitLine(state: BrinkState, plus: Boolean): String? {
    val context = LocalContext.current
    val automation = state.downloadAutomation
    val showsOn = remember(state.followed, state.showPreferences, automation, plus) {
        BrinkAutoDownloadShows.active(state.followed, state.showPreferences, automation, plus).isNotEmpty()
    }
    val anyOn = automation.enabled && (showsOn || automation.autoDownloadUpNext || (plus && automation.playlistIds.isNotEmpty()) ||
        (plus && automation.autoDownloadOnFollow))
    val failed = remember(state.downloads) { state.downloads.values.count { it.automatic && it.status == DownloadManager.STATUS_FAILED } }
    val read by produceState<Pair<BrinkAutoDownloadWait?, BrinkAutoDownloadLiveConditions>?>(null, anyOn, state.downloads.size, state.connected) {
        value = withContext(Dispatchers.IO) {
            val power = context.getSystemService(android.os.PowerManager::class.java)
            val activity = context.getSystemService(android.app.ActivityManager::class.java)
            BrinkDownloadAutomation.waitStatus(context)?.reason to BrinkAutoDownloadLiveConditions(
                runCatching { power.isPowerSaveMode }.getOrDefault(false),
                android.os.Build.VERSION.SDK_INT >= 28 && runCatching { activity.isBackgroundRestricted }.getOrDefault(false))
        }
    }
    val (recorded, live) = read ?: return null
    return when (val line = BrinkAutoDownloadWaitLine.line(anyOn, recorded, failed, live, state.librarySettings.backgroundRefresh, showsOn)) {
        null -> null
        is BrinkAutoDownloadWaitLine.Line.Recorded -> stringResource(when (line.reason) {
            BrinkAutoDownloadWait.WaitingForWifi -> R.string.brink_p15_dl_wait_wifi
            BrinkAutoDownloadWait.WaitingToCharge -> R.string.brink_p15_dl_wait_charge
            BrinkAutoDownloadWait.DataSaver -> R.string.brink_p15_dl_wait_data_saver
            BrinkAutoDownloadWait.StorageLow -> R.string.brink_p15_dl_wait_storage
            BrinkAutoDownloadWait.StorageLimitFull -> R.string.brink_p15_dl_wait_full
        })
        is BrinkAutoDownloadWaitLine.Line.Retrying -> pluralStringResource(R.plurals.brink_p15_dl_wait_retry, line.count, line.count)
        BrinkAutoDownloadWaitLine.Line.BatterySaver -> stringResource(R.string.brink_p15_dl_wait_battery_saver)
        BrinkAutoDownloadWaitLine.Line.BackgroundRestricted -> stringResource(R.string.brink_p15_dl_wait_background)
        BrinkAutoDownloadWaitLine.Line.RefreshOff -> stringResource(R.string.brink_p15_dl_wait_refresh_off)
    }
}

/** iPhone Downloads card: how many shows download automatically, their artwork, and why downloads wait. */
@Composable
internal fun BrinkAutoDownloadCard(state: BrinkState, modifier: Modifier = Modifier, open: () -> Unit) {
    val plus = rememberBrinkPlusUnlocked()
    val feedback = LocalBrinkFeedback.current
    val active = rememberBrinkAutoDownloadShows(state, plus)
    val wait = rememberBrinkAutoDownloadWaitLine(state, plus)
    Surface(onClick = { feedback(BrinkHaptic.Press); open() }, shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            if (active.isEmpty()) BrinkShapedIcon(BrinkSymbols.Download, androidx.compose.material3.MaterialShapes.Cookie9Sided,
                MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, size = 40.dp)
            else Row(horizontalArrangement = Arrangement.spacedBy(-BrinkSpacing.space150)) {
                active.take(3).forEach { show -> Cover(show.artwork, size = 40.dp, artworkUrl = show.artworkUrl, label = show.title) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(stringResource(R.string.brink_ui_automatic_downloads_349326), style = MaterialTheme.typography.titleMediumEmphasized)
                Text(pluralStringResource(R.plurals.brink_p15_dl_shows_auto, active.size, active.size),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                wait?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            Icon(BrinkSymbols.KeyboardArrowRight, null)
        }
    }
}

/** iPhone "Storage is almost full" banner: at most 5 GB free, with a way to clean up. */
@Composable
internal fun BrinkLowStorageBanner(freeBytes: Long, modifier: Modifier = Modifier, cleanUp: () -> Unit) {
    val context = LocalContext.current
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100, top = BrinkSpacing.space150, bottom = BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Icon(BrinkSymbols.Storage, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(stringResource(R.string.brink_p15_dl_storage_almost_full), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.brink_p15_dl_storage_almost_full_body, Formatter.formatShortFileSize(context, freeBytes)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalButton(onClick = cleanUp, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_dl_clean_up)) }
        }
    }
}

internal object BrinkStorageWarnings {
    const val LOW_FREE_BYTES = 5L * 1024 * 1024 * 1024
    const val CRITICAL_FREE_BYTES = 1L * 1024 * 1024 * 1024
}
