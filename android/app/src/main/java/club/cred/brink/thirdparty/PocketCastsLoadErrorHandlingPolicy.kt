/*
 * SPDX-License-Identifier: MPL-2.0
 * Adapted from PocketCastsLoadErrorHandlingPolicy.kt,
 * Automattic/pocket-casts-android 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/ — exact modified source is bundled with the app.
 */
package club.cred.brink.thirdparty

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.FileNotFoundException
import java.io.IOException

/** Bounded Pocket Casts retry classification, without logging publisher URLs or credentials. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class BrinkPocketCastsLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        retryDelay(info.exception, info.mediaLoadData.dataType, info.errorCount)

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = Int.MAX_VALUE

    override fun getFallbackSelectionFor(options: LoadErrorHandlingPolicy.FallbackOptions,
        info: LoadErrorHandlingPolicy.LoadErrorInfo): LoadErrorHandlingPolicy.FallbackSelection? {
        val failure = info.exception
        return if (options.isFallbackAvailable(LoadErrorHandlingPolicy.FALLBACK_TYPE_TRACK) &&
            failure is InvalidResponseCodeException && failure.responseCode in 400..499 && failure.responseCode !in setOf(401, 403))
            LoadErrorHandlingPolicy.FallbackSelection(LoadErrorHandlingPolicy.FALLBACK_TYPE_TRACK, 60_000L)
        else null
    }

    internal fun retryDelay(failure: IOException, dataType: Int, errorCount: Int): Long {
        val limit = when (dataType) { C.DATA_TYPE_MEDIA -> 6; C.DATA_TYPE_MANIFEST -> 4; else -> 3 }
        if (errorCount > limit || failure is FileNotFoundException) return C.TIME_UNSET
        if (failure is InvalidResponseCodeException && failure.responseCode in 400..499 && failure.responseCode !in setOf(408, 429)) return C.TIME_UNSET
        // Publisher parser failures may be transient truncated responses, so they get the same
        // bounded retry path as network failures, matching upstream Pocket Casts behaviour.
        return (1_000L * (1L shl (errorCount - 1).coerceIn(0, 20))).coerceAtMost(30_000L)
    }
}
