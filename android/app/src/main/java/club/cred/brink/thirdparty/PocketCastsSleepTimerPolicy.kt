/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Upstream SleepTimer.kt, SleepTimerState.kt, SleepTimerHandler.kt and SleepTimerRestartWhenShakingDevice.kt.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * Changes: immutable Brink state, drift-free monotonic clock, bounded sensor admission/debounce;
 * no analytics, DI or account dependencies. Exact modified source is bundled with the app.
 */
package club.cred.brink.thirdparty

import club.cred.brink.BrinkSleepMode
import club.cred.brink.BrinkSleepTimerState
import kotlin.math.sqrt

internal object PocketCastsSleepTimerPolicy {
    const val RESTART_WINDOW_MS = 60_000L
    const val FADE_MS = 5_000L
    fun canAutoRestart(value: BrinkSleepTimerState, now: Long, currentEpisodeId: String?): Boolean {
        if (value.active || value.finishedAtMs <= 0 || now < value.finishedAtMs || now - value.finishedAtMs >= RESTART_WINDOW_MS) return false
        return value.lastMode != BrinkSleepMode.Off &&
            (value.lastMode != BrinkSleepMode.Episodes || currentEpisodeId != value.lastEndedEpisodeId)
    }
    fun fade(remainingMs: Long): Float = (remainingMs.toFloat() / FADE_MS).coerceIn(0f, 1f)
    fun shaken(x: Float, y: Float, z: Float): Boolean = sqrt((x * x + y * y + z * z).toDouble()) > 21.0
    fun finish(value: BrinkSleepTimerState, now: Long, episodeId: String?): BrinkSleepTimerState =
        value.copy(mode = BrinkSleepMode.Off, deadlineMs = 0, remainingCount = 0, finishedAtMs = now,
            lastMode = value.mode, lastEndedEpisodeId = episodeId)
    fun consume(value: BrinkSleepTimerState, now: Long, episodeId: String?): BrinkSleepTimerState =
        if (value.remainingCount <= 1) finish(value, now, episodeId) else value.copy(remainingCount = value.remainingCount - 1)
}
