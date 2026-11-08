/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from BookmarkPlaybackTimeResolver.kt and BookmarkManagerImpl.kt,
 * Automattic/pocket-casts-android 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled in the app.
 * Brink: device-local millisecond timestamps, append-order sorting, notes/episode
 * search and preserving orphan bookmarks. Fingerprint/sync services are not imported.
 */
package club.cred.brink.thirdparty

import club.cred.brink.Bookmark
import club.cred.brink.Episode

internal enum class PocketBookmarkSort(val label: String) {
    Newest("Newest saved"), Oldest("Oldest saved"), Timestamp("Episode position"),
}
internal data class PocketBookmarkEntry(val sourceIndex: Int, val bookmark: Bookmark, val episode: Episode?) {
    val key: String get() = "$sourceIndex:${bookmark.episodeId}:${bookmark.positionMs}"
}

/** Upstream resolves a fingerprint reference when available and otherwise uses the saved
 * timestamp. Brink has no fingerprint resolver: retain the exact millisecond fallback. */
internal fun bookmarkPlaybackTimeMs(savedPositionMs: Long, resolvedReferenceMs: Long? = null): Long =
    (resolvedReferenceMs ?: savedPositionMs).coerceAtLeast(0)

internal fun bookmarkEntries(bookmarks: List<Bookmark>, episodes: Map<String, Episode>, query: String,
    notesOnly: Boolean, sort: PocketBookmarkSort): List<PocketBookmarkEntry> {
    val term = query.trim()
    val entries = bookmarks.mapIndexed { index, bookmark -> PocketBookmarkEntry(index, bookmark, episodes[bookmark.episodeId]) }
        .filter { entry ->
            (!notesOnly || entry.bookmark.note.isNotBlank()) && (term.isBlank() ||
                sequenceOf(entry.bookmark.note, entry.episode?.title.orEmpty(), entry.episode?.showTitle.orEmpty())
                    .any { it.contains(term, ignoreCase = true) })
        }
    return when (sort) {
        PocketBookmarkSort.Newest -> entries.sortedByDescending { it.sourceIndex }
        PocketBookmarkSort.Oldest -> entries.sortedBy { it.sourceIndex }
        PocketBookmarkSort.Timestamp -> entries.sortedWith(compareBy<PocketBookmarkEntry> {
            it.episode?.showTitle.orEmpty().lowercase()
        }.thenBy { it.episode?.title.orEmpty().lowercase() }.thenBy { it.bookmark.positionMs }.thenBy { it.sourceIndex })
    }
}
