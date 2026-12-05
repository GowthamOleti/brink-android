package club.cred.brink

import java.net.URI
import java.util.Locale

/**
 * Turns what people paste into "Follow an RSS feed" into a feed URL: surrounding spaces, `http://`, a bare
 * `feeds.example.com/show` and the podcast-app schemes (`feed:`, `pcast:`, `podcast:`, `itpc:`) all become an
 * https URL the repository accepts. Anything without a host gives null, so Follow stays disabled.
 */
internal object BrinkFeedUrlPolicy {
    private val appScheme = Regex("^(feed|pcast|podcast|itpc|itms-pcast):(//)?", RegexOption.IGNORE_CASE)
    private val webScheme = Regex("^https?://", RegexOption.IGNORE_CASE)

    fun normalize(text: String): String? {
        var value = text.trim()
        // A share sheet often hands over "Title https://…"; take the link.
        if (value.any(Char::isWhitespace)) value = value.split(Regex("\\s+")).last().takeIf { "://" in it } ?: return null
        if (value.isEmpty()) return null
        appScheme.find(value)?.let { scheme ->
            val rest = value.substring(scheme.range.last + 1)
            value = if (webScheme.containsMatchIn(rest)) rest else "https://$rest"
        }
        if (!webScheme.containsMatchIn(value)) {
            val authority = value.substringBefore('/')
            if (':' in authority || '@' in authority || !authority.contains('.')) return null
            value = "https://$value"
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank() || !uri.host.contains('.') || uri.userInfo != null) return null
        val scheme = value.substringBefore("://")
        return scheme.lowercase(Locale.ROOT) + value.substring(scheme.length)
    }
}
