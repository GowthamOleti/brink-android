package club.cred.brink

/**
 * Entity-tag handling for conditional feed requests. Feed bodies are the largest repeated download
 * in a library refresh, so these cover hosts that would otherwise resend an unchanged feed.
 */
internal object BrinkFeedValidators {
    private val compressedApacheTag = Regex("""(W/)?"([^"]+)-gzip"""")

    /**
     * Apache's mod_deflate appends "-gzip" to the tag of a compressed response, then compares
     * If-None-Match with the uncompressed tag, so the tag it sent never matches and every refresh
     * downloads the feed again. Listing both tags keeps 304s on servers that do match the suffix.
     */
    fun ifNoneMatch(etag: String?): String? {
        val tag = etag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val apache = compressedApacheTag.matchEntire(tag) ?: return tag
        return "$tag, ${apache.groupValues[1]}\"${apache.groupValues[2]}\""
    }

    /**
     * Weak comparison, as If-None-Match requires. A 200 that repeats the tag the client sent is the
     * response a server that evaluated If-None-Match would have answered with 304.
     */
    fun sameEntity(sent: String?, received: String?): Boolean {
        val sentTag = opaque(sent) ?: return false
        return sentTag == opaque(received)
    }

    private fun opaque(tag: String?): String? =
        tag?.trim()?.removePrefix("W/")?.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
}
