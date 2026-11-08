/* SPDX-License-Identifier: MPL-2.0
 * Adapted from BrowseTreeProvider.kt and auto/AutoConverter.kt, Pocket Casts contributors.
 * Automattic/pocket-casts-android revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Modifications copyright (c) 2026 Gowtham Oleti: bounded windows, canonical IDs and neutral metadata.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled with the app.
 */
package club.cred.brink.thirdparty

internal object PocketCastsAutoBrowsePolicy {
    const val WINDOW = 128
    const val ITEMS = 50
    fun visible(completed: Boolean, archived: Boolean, explicitCollection: Boolean = false): Boolean =
        explicitCollection || (!completed && !archived)
    fun recent(currentId: String?): List<String> = listOfNotNull(currentId)
    fun upNext(currentId: String?, pending: List<String>): List<String> =
        (listOfNotNull(currentId) + pending).distinct()
    fun validQuery(raw: String): String? = raw.trim().takeIf { it.length in 1..200 && it.none(Char::isISOControl) }
    fun canApply(capturedEpoch: Long, epoch: Long, capturedIntent: Long, intent: Long, restoring: Boolean, closing: Boolean): Boolean =
        capturedEpoch == epoch && capturedIntent == intent && !restoring && !closing
}
