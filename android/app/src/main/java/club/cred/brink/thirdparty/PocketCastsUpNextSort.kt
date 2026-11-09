/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from UpNextSortType.kt, Automattic/pocket-casts-android
 * 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled in the app.
 * Brink: ID-only sort keys, integer milliseconds, unknown metadata last in all
 * modes, stable manual-order ties rather than an invented historical addedDate.
 */
package club.cred.brink.thirdparty

internal data class PocketCastsUpNextSortEntry(val id: String, val publishedAt: Long?, val remainingMs: Long?)
internal enum class PocketCastsUpNextSort : Comparator<PocketCastsUpNextSortEntry> {
    Newest, Oldest, Shortest, Longest;
    override fun compare(a: PocketCastsUpNextSortEntry, b: PocketCastsUpNextSortEntry): Int {
        val first = when (this) { Newest, Oldest -> a.publishedAt; else -> a.remainingMs }
        val second = when (this) { Newest, Oldest -> b.publishedAt; else -> b.remainingMs }
        // Unknown durations stay below known values in both directions, as upstream does.
        if (first == null || second == null) return when {
            first == null && second == null -> 0
            first == null -> 1
            else -> -1
        }
        return if (this == Newest || this == Longest) second.compareTo(first) else first.compareTo(second)
    }
}
