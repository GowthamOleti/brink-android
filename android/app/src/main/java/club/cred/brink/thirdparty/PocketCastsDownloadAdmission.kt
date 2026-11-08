/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android DownloadEpisodeWorker.kt and AutoDownloadLimitSetting.kt
 * revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * DownloadEpisodeWorker.kt SHA-256: d5b4e5df26342212488402daf352be85d4fa539fe7c0966d8ae60ed5556ed5d1.
 * AutoDownloadLimitSetting.kt SHA-256: a8b5d9058a5f69bb3af53b54d5133b312c242ac4c6b103ed22c25dc3155742d0.
 * Upstream bounds real transfers with a fixed executor and supports limits 1/2/3/5/10.
 * Brink uses the same bounded-admission principle with Android DownloadManager and a durable
 * lightweight waiting queue, with a smaller single slot on entry-level devices.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/
 */
package club.cred.brink.thirdparty

internal object PocketCastsDownloadAdmission {
    val limits = setOf(1, 2, 3, 5, 10)
    fun concurrentTransfers(constrained: Boolean): Int = if (constrained) 1 else 2
}
