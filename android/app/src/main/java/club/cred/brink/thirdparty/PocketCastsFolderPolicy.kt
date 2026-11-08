/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android FolderManagerImpl.kt
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * Upstream SHA-256: 469c3b25ca08858a46b43e4aa04080bf0aaa63f694fc38bd0d57f47943dee1fa
 * Changes: immutable Brink collections, exclusive membership and stable ordering;
 * no account, colour, database, analytics or sync dependencies.
 */
package club.cred.brink.thirdparty

import club.cred.brink.BrinkFolder

/** Pocket Casts gives a followed podcast one folder; deleting a folder only unassigns it. */
internal object PocketCastsFolderPolicy {
    fun upsert(folders: List<BrinkFolder>, folder: BrinkFolder): List<BrinkFolder> {
        val requested = folder.showIds.distinct()
        val members = requested.toHashSet()
        val updated = folder.copy(showIds = requested)
        val existing = folders.any { it.id == folder.id }
        val moved = folders.map { old ->
            if (old.id == folder.id) updated else old.copy(showIds = old.showIds.filterNot(members::contains))
        }
        return if (existing) moved else listOf(updated) + moved
    }
    fun delete(folders: List<BrinkFolder>, id: String): List<BrinkFolder> = folders.filterNot { it.id == id }
    fun move(folders: List<BrinkFolder>, id: String, direction: Int): List<BrinkFolder> {
        val from = folders.indexOfFirst { it.id == id }
        val to = from + direction.coerceIn(-1, 1)
        if (from < 0 || to !in folders.indices || from == to) return folders
        return folders.toMutableList().apply { add(to, removeAt(from)) }
    }
}
