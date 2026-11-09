/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from PlayButtonType.kt and SwipeRowActions.kt, Automattic/pocket-casts-android
 * revision154161cf16c31208406043d6fcf6c0188cb13bc8 (Pocket Casts contributors).
 * Modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v.2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled in the app.
 * Brink: pure state inputs, native M3 action rendering and download status mapping;
 * local/non-downloadable sources always remain playable.
 */
package club.cred.brink.thirdparty

internal enum class PocketCastsEpisodeRowAction { Play, Pause, MarkUnplayed, RetryPlayback, Download, CancelDownload }
internal object PocketCastsEpisodeRowActions {
    fun primary(playByDefault: Boolean, playbackFailed: Boolean, playing: Boolean, completed: Boolean,
        downloaded: Boolean, downloading: Boolean, downloadable: Boolean): PocketCastsEpisodeRowAction = when {
        playbackFailed -> PocketCastsEpisodeRowAction.RetryPlayback
        playing -> PocketCastsEpisodeRowAction.Pause
        completed -> PocketCastsEpisodeRowAction.MarkUnplayed
        downloaded || !downloadable -> PocketCastsEpisodeRowAction.Play
        downloading && !playByDefault -> PocketCastsEpisodeRowAction.CancelDownload
        !playByDefault -> PocketCastsEpisodeRowAction.Download
        else -> PocketCastsEpisodeRowAction.Play
    }
    /** Already queued rows remove; current episode is deliberately never a pending-queue action. */
    fun queue(current: Boolean, queued: Boolean, nextByDefault: Boolean): PocketCastsQueueRowAction? = when {
        current -> null
        queued -> PocketCastsQueueRowAction.Remove
        nextByDefault -> PocketCastsQueueRowAction.Next
        else -> PocketCastsQueueRowAction.Last
    }
}
internal enum class PocketCastsQueueRowAction { Next, Last, Remove }
