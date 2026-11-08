/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/
 * Adapted from Automattic/pocket-casts-android, revision 154161cf16c31208406043d6fcf6c0188cb13bc8,
 * modules/services/views/src/main/java/au/com/shiftyjelly/pocketcasts/views/helper/ShowNotesHelper.kt.
 * Brink modifications (c) 2026 Gowtham Oleti: precompiled patterns, one anchor scan, app-local
 * seek links, bounded input, validated minute/second fields. Rendering is native Compose HTML.
 */
package club.cred.brink.thirdparty

internal object PocketCastsShowNotes {
    private val time = Regex("""(\A|\s|>|[^a-zsA-Z_0-9/])(\d{0,2}:?\d{1,2}:\d{2})(?=<|\s|\z|[^a-zsA-Z_0-9"])""")
    private val anchor = Regex("<a(?:\\s[^>]*)?>.*?</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private const val prefix = "brink://playerJumpTo/"
    fun convertTimesToLinks(raw: String): String {
        val html = raw.take(200_000)
        val links = anchor.findAll(html).map { it.range }.toList()
        var linkIndex = 0
        return time.replace(html) { match ->
            while (linkIndex < links.size && links[linkIndex].last < match.range.first) linkIndex++
            if (linkIndex < links.size && match.range.first in links[linkIndex]) match.value else {
                val (before, stamp) = match.destructured
                if (parseTime(stamp) == null) match.value else "$before<a href=\"$prefix$stamp\">$stamp</a>"
            }
        }
    }
    fun seekPosition(url: String): Long? = if (url.startsWith(prefix)) parseTime(url.removePrefix(prefix)) else null
    private fun parseTime(stamp: String): Long? {
        val parts = stamp.split(':').map { it.toLongOrNull() ?: return null }
        if (parts.size !in 2..3 || parts.any { it < 0 } || parts.drop(1).any { it >= 60 }) return null
        return parts.fold(0L) { value, part -> value * 60 + part } * 1000
    }
}
