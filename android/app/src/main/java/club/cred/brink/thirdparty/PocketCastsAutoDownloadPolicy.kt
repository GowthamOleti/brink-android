/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android AutoDownloadEpisodeProvider.kt
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * Upstream SHA-256: 48b574488fa15cb2cc294fe80210f8ee01ce9c05f4646369962f95cd05447788
 */
package club.cred.brink.thirdparty

/** Retains upstream's new-release intersection, finished/disabled filtering, per-show take,
 * and deduplication across show and queue sources. Iterates lazily with a bounded output. */
internal object PocketCastsAutoDownloadPolicy {
    fun candidates(orderedIds: Sequence<String>, newIds: Set<String>?, completed: Set<String>,
        existing: Set<String>, disabled: (String) -> Boolean, limit: Int): List<String> =
        orderedIds.distinct().filter { newIds == null || it in newIds }
            .filter { it !in completed && it !in existing && !disabled(it) }
            .take(limit.coerceIn(0, 10)).toList()
}
