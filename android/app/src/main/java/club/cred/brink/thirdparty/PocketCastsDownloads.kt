/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from EpisodeDownloadStatus.kt and DownloadButtonState.kt,
 * Automattic/pocket-casts-android 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled in the app.
 * Brink: DownloadManager reason mapping, unavailable-file state, nullable progress and
 * local filters. Android remains the background download owner; no PC services copied.
 */
package club.cred.brink.thirdparty

import android.app.DownloadManager
import club.cred.brink.OfflineDownload

internal enum class PocketDownloadPhase(val cancellable: Boolean, val pending: Boolean) {
    Queued(true, true), WaitingForNetwork(true, true), WaitingForWifi(true, true),
    WaitingToRetry(true, true), Paused(true, true), Downloading(true, false),
    Failed(false, false), Downloaded(false, false),
}
internal data class PocketDownloadPresentation(val phase: PocketDownloadPhase, val label: String,
    val detail: String = "", val progress: Float? = null)
internal enum class PocketDownloadFilter(val label: String) { All("All"), Active("In progress"), Offline("Offline"), Failed("Failed") }

internal fun presentDownload(download: OfflineDownload): PocketDownloadPresentation = when (download.status) {
    DownloadManager.STATUS_PENDING -> PocketDownloadPresentation(PocketDownloadPhase.Queued, "Queued", "Android will start this download when ready.")
    DownloadManager.STATUS_RUNNING -> PocketDownloadPresentation(PocketDownloadPhase.Downloading, "Downloading",
        progress = download.progress.takeIf { download.totalBytes > 0 }?.coerceIn(0f, 1f))
    DownloadManager.STATUS_PAUSED -> when (download.reason) {
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> PocketDownloadPresentation(PocketDownloadPhase.WaitingForWifi, "Waiting for Wi-Fi")
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> PocketDownloadPresentation(PocketDownloadPhase.WaitingForNetwork, "Waiting for network")
        DownloadManager.PAUSED_WAITING_TO_RETRY -> PocketDownloadPresentation(PocketDownloadPhase.WaitingToRetry, "Waiting to retry", "Android will retry the transfer automatically.")
        else -> PocketDownloadPresentation(PocketDownloadPhase.Paused, "Paused", "Android is waiting to resume the transfer.")
    }
    DownloadManager.STATUS_SUCCESSFUL -> if (download.localUri != null)
        PocketDownloadPresentation(PocketDownloadPhase.Downloaded, "Available offline", progress = 1f)
        else PocketDownloadPresentation(PocketDownloadPhase.Failed, "File unavailable", "Download again to restore the offline copy.")
    else -> PocketDownloadPresentation(PocketDownloadPhase.Failed, "Download failed", when (download.reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Free some device storage, then retry."
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "Download storage is unavailable. Reconnect it, then retry."
        DownloadManager.ERROR_FILE_ERROR, DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "The offline file could not be saved. Retry the download."
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "The publisher’s link redirected too many times."
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE, DownloadManager.ERROR_HTTP_DATA_ERROR -> "The publisher couldn’t provide the audio."
        else -> "Check your connection and retry."
    })
}
internal fun PocketDownloadFilter.includes(presentation: PocketDownloadPresentation): Boolean = when (this) {
    PocketDownloadFilter.All -> true
    PocketDownloadFilter.Active -> presentation.phase.cancellable
    PocketDownloadFilter.Offline -> presentation.phase == PocketDownloadPhase.Downloaded
    PocketDownloadFilter.Failed -> presentation.phase == PocketDownloadPhase.Failed
}
