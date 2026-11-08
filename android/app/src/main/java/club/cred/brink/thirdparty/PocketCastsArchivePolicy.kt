/*
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * SPDX-License-Identifier: MPL-2.0
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * Exact modified source is bundled with the app.
 * Source: https://github.com/Automattic/pocket-casts-android
 * Adapted from Pocket Casts Android EpisodeManagerImpl/EpisodeDao archive eligibility,
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8. Brink adds queue/bookmark protection.
 */
package club.cred.brink.thirdparty

internal object PocketCastsArchivePolicy {
    fun eligible(now: Long, archived: Boolean, protected: Boolean, liked: Boolean, includeLiked: Boolean,
        completed: Boolean, completedAt: Long, playedDelay: Long, inactiveDelay: Long,
        lastActivity: Long, excludedFromLimit: Boolean, overLimit: Boolean,
        lastArchiveInteraction: Long = 0): Boolean {
        if (archived || protected || (liked && !includeLiked)) return false
        val afterPlaying = completed && completedAt > 0 && playedDelay >= 0 &&
            (if (playedDelay == 0L) completedAt > lastArchiveInteraction
                else now - maxOf(completedAt, lastArchiveInteraction) > playedDelay)
        val inactive = inactiveDelay >= 0 && lastActivity > 0 && now - lastActivity > inactiveDelay
        return afterPlaying || inactive || (overLimit && !excludedFromLimit)
    }
}
