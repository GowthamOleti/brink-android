/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android 5f2b853489f3ae72ba5d0760e4549b54740f2f85
 * SharingUrlTimestampParser.kt, PlaybackManagerNetworkWatcher.kt, PlaybackManager.kt,
 * EpisodeDurationFixer.kt, TranscripSanitization.kt and TranscriptWindowExtractor.kt.
 * Pocket Casts contributors. Changes copyright (c) 2026 Gowtham Oleti.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * Brink changes: strict bounded integers, single-pass text handling and local timing.
 */
package club.cred.brink.thirdparty

import club.cred.brink.TranscriptCue

internal object PocketCastsTimestamp {
    private val seconds = Regex("""(\d+)(?:\.(\d+))?""")
    private val clock = Regex("""(?:(\d+):)?([0-5]\d):([0-5]\d)(?:\.(\d+))?""")
    private val units = Regex("""(?:(\d+)h)?(?:([0-5]?\d)m)?(?:([0-5]?\d)s)?""")

    private fun millis(raw: String, limit: Long): Long? {
        if (raw.length !in 1..40) return null
        val decimal = seconds.matchEntire(raw)
        val match = decimal ?: clock.matchEntire(raw) ?: units.matchEntire(raw) ?: return null
        fun part(i: Int) = match.groups[i]?.value?.toLongOrNull() ?: 0L
        val first = match.groups[1]?.let { it.value.toLongOrNull() ?: return null } ?: 0L
        if (first > limit) return null
        val whole = if (decimal != null) first else first * 3600 + part(2) * 60 + part(3)
        val fraction = match.groupValues.getOrNull(if (decimal != null) 2 else 4).orEmpty()
        return (whole * 1000 + fraction.take(3).padEnd(3, '0').toLong()).takeIf { it <= limit * 1000 }
    }

    fun range(raw: String?, end: String?, limit: Long): Pair<Long, Long?>? {
        if (raw != null && raw.length > 81) return null
        val parts = raw?.split(',') ?: listOf("0")
        if (parts.size > 2 || parts.size == 2 && end != null) return null
        val start = millis(parts.first(), limit) ?: return null
        val stop = end ?: parts.getOrNull(1) ?: return start to null
        return start to ((millis(stop, limit) ?: return null).takeIf { it > start })
    }
}

internal class PocketCastsMeteredSwitch {
    private var previous: Boolean? = null
    private var warned: String? = null
    fun changed(metered: Boolean, episode: String?, eligible: Boolean): Boolean {
        val switched = previous == false && metered
        previous = metered
        if (!switched || !eligible || episode == null || episode == warned) return false
        warned = episode
        return true
    }
}

internal object PocketCastsDuration {
    fun missing(current: Long, extract: () -> Long): Long? =
        if (current > 0) null else extract().takeIf { it > 0 }
}

internal class PocketCastsSpeakerCleanup {
    private var previous: String? = null
    fun line(raw: String): String {
        val text = raw.trim().replace(spaces, " ").replace(blankLines, "\n\n")
        val label = speaker.find(text)
        val name = label?.groupValues?.get(1)
        val repeated = name != null && previous == name
        previous = name
        return if (repeated) text.substring(label!!.range.last + 1) else text
    }
    companion object {
        private val spaces = Regex("[ \t]{2,}")
        private val blankLines = Regex("\n{3,}")
        private val speaker = Regex("""^((?:[\p{Lu}][\p{L}.’'-]{0,24})(?: [\p{Lu}][\p{L}.’'-]{0,24}){0,2}|Speaker \d{1,3}):[ \t]+(?=\S)""")
    }
}

internal object PocketCastsPassage {
    fun window(cues: Iterable<TranscriptCue>, at: Long, clipSeconds: Int = 0): String {
        val cleanup = PocketCastsSpeakerCleanup()
        val start = if (clipSeconds > 0) at else at - 25_000
        val end = if (clipSeconds > 0) at + clipSeconds * 1000L - 1 else at + 5_000
        return buildString {
            for (cue in cues) {
                if (cue.startMs < 0 || cue.endMs <= cue.startMs || cue.endMs <= start || cue.startMs > end) continue
                val text = cleanup.line(cue.text.take(4000))
                if (text.isBlank()) continue
                if (isNotEmpty()) append(' ')
                append(text.take(4000 - length))
                if (length >= 3999) break
            }
        }.trim()
    }
}
