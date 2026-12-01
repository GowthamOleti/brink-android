package club.cred.brink

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Keep member RSS and media credentials on-device, matching the shared iPhone privacy policy. */
internal object BrinkLinkedPrivacy {
    private val privateHostSuffixes = setOf("supercast.com", "supercast.tech", "supportingcast.fm",
        "memberful.com", "memberfulcontent.com", "glow.fm", "steadyhq.com", "passport.online")
    private val privateHosts = setOf("access.redcircle.com", "access.acast.com", "claritaspod.com", "rss.stratechery.com")
    private val privateMediaNames = setOf("auth", "authtoken", "auth_token", "access_token", "token-hash", "token_hash",
        "hmac", "subscriber", "subscriber_id", "member_id", "memberid", "customer_id", "email")
    private val privateFeedNames = privateMediaNames + setOf("access", "key", "apikey", "api_key", "secret", "password",
        "pwd", "pass", "sig", "signature", "hash", "uid", "userid", "user_id", "user", "member", "e", "eid")
    private val mediaSuffixes = listOf("token", "secret", "password")
    private val feedSuffixes = mediaSuffixes + "signature"

    fun canShareFeed(raw: String): Boolean = safe(raw, feed = true)
    fun canShareMedia(raw: String): Boolean = safe(raw, feed = false)

    private fun safe(raw: String, feed: Boolean): Boolean = runCatching {
        val uri = URI(raw.trim())
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (host.isEmpty() || uri.userInfo != null || uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return false
        fun on(site: String) = host == site || host.endsWith(".$site")
        if (host in privateHosts || privateHostSuffixes.any(::on)) return false
        if (!feed && on("patreonusercontent.com")) return false
        if (feed) {
            val path = uri.path.orEmpty().lowercase(Locale.ROOT)
            if (on("patreon.com") && path.startsWith("/rss") ||
                on("my.slate.com") && path.startsWith("/subscriptions/") ||
                on("substack.com") && path.startsWith("/feed/podcast/") && path.split('/').count(String::isNotEmpty) >= 4)
                return false
        }
        val names = if (feed) privateFeedNames else privateMediaNames
        val suffixes = if (feed) feedSuffixes else mediaSuffixes
        uri.rawQuery.orEmpty().split('&', ';').none { parameter ->
            val name = URLDecoder.decode(parameter.substringBefore('='), Charsets.UTF_8.name()).lowercase(Locale.ROOT)
            (feed || !name.startsWith("x-amz-")) && (name in names || suffixes.any(name::endsWith))
        }
    }.getOrDefault(false)
}
