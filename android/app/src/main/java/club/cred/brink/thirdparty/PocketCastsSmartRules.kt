/* SPDX-License-Identifier: MPL-2.0
 * Adapted from SmartRules.kt, Automattic/pocket-casts-android
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Upstream: modules/services/model/src/main/java/au/com/shiftyjelly/pocketcasts/models/type/SmartRules.kt
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled with the app.
 * Changes: immutable preview predicates replace upstream Room SQL and analytics dependencies;
 * folder intersection, unknown-metadata handling, explicit future-date exclusion and a liked-exclusion state added.
 */
package club.cred.brink.thirdparty

import club.cred.brink.*

/** Retains upstream's conjunction of scope, playing state, download, starred, date and duration. */
internal object PocketCastsSmartRules {
    fun scope(rules: BrinkSmartRules, context: BrinkSmartPlaylistContext): Set<String>? {
        val folder = rules.folderId?.let { id -> context.folders.firstOrNull { it.id == id } ?: return null }
        val folderShows = folder?.showIds?.toHashSet()
        return context.followed.asSequence()
            .filter { rules.showIds.isEmpty() || it in rules.showIds }
            .filter { folder == null || it in folderShows.orEmpty() }
            .toSet()
    }
    fun matches(episode: Episode, rules: BrinkSmartRules, context: BrinkSmartPlaylistContext, scope: Set<String>): Boolean {
        if (episode.showId !in scope || (!rules.includeArchived && episode.id in context.archived)) return false
        val completed = episode.id in context.completed
        val inProgress = !completed && episode.id in context.inProgress
        val status = when (rules.status) {
            BrinkSmartStatus.Any -> true
            BrinkSmartStatus.Unfinished -> !completed
            BrinkSmartStatus.Unplayed -> !completed && !inProgress
            BrinkSmartStatus.InProgress -> inProgress
            BrinkSmartStatus.Completed -> completed
        }
        if (!status) return false
        when (rules.downloaded) {
            BrinkSmartDownload.Any -> Unit
            BrinkSmartDownload.Downloaded -> if (episode.id !in context.downloaded) return false
            BrinkSmartDownload.NotDownloaded -> if (episode.id in context.downloaded) return false
        }
        if (rules.likedOnly && episode.id !in context.liked) return false
        if (rules.excludeLiked && episode.id in context.liked) return false
        when (rules.mediaType) {
            club.cred.brink.BrinkSmartMediaType.Any -> Unit
            club.cred.brink.BrinkSmartMediaType.Audio -> if (club.cred.brink.BrinkMediaTypePolicy.isVideo(episode)) return false
            club.cred.brink.BrinkSmartMediaType.Video -> if (!club.cred.brink.BrinkMediaTypePolicy.isVideo(episode)) return false
        }
        rules.releasedWithinDays?.let { days ->
            val cutoff = (context.nowMs - days * 86_400_000L).coerceAtLeast(0)
            if (episode.publishedAt <= cutoff || episode.publishedAt > context.nowMs) return false
        }
        if (rules.minDurationSec > 0 || rules.maxDurationSec != null) {
            if (episode.durationSeconds <= 0 || episode.durationSeconds < rules.minDurationSec ||
                rules.maxDurationSec?.let { episode.durationSeconds > it } == true) return false
        }
        return true
    }
}
