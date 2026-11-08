/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from MultiSelectHelper.kt, Automattic/pocket-casts-android
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Upstream SHA-256: 419a7c22e74aff46d02e0ad33815ecdfbd3e1fdb40c27440d0bc8eedbb08349f.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled with the app.
 */
package club.cred.brink.thirdparty

/** Ordered-set selection from Pocket Casts, adapted to episode IDs and a bounded mobile batch.
 * No episode bodies, live controllers or catalogue-wide selection snapshots are retained. */
internal object PocketCastsSelectionPolicy {
    const val LIMIT = 100

    fun add(selected: List<String>, candidates: Sequence<String>): List<String> {
        val result = linkedSetOf<String>()
        for (id in selected.asSequence() + candidates) {
            if (id.isNotBlank()) result.add(id)
            if (result.size == LIMIT) break
        }
        return result.toList()
    }

    fun toggle(selected: List<String>, id: String): List<String> =
        if (id in selected) selected.filterNot { it == id } else add(selected, sequenceOf(id))

    fun retain(selected: List<String>, valid: Set<String>): List<String> =
        selected.filter { it in valid }.distinct().take(LIMIT)
}
