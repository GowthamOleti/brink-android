package club.cred.brink

import java.net.URI

/**
 * Publisher covers are usually 1400–3000 px (up to 11 MB), while most surfaces draw them at 40–64 dp.
 * Requests snap to a few pixel buckets so one cached copy serves nearby sizes, and hosts verified to
 * resize on their own CDN are asked for the bucket instead of the original. Every other host still
 * downloads the original once, and only a copy shrunk to the bucket is cached (BrinkArtworkFetcher).
 */
internal object BrinkArtworkSizing {
    val BUCKETS = intArrayOf(256, 512, 1024, 2048)

    /**
     * Smallest bucket within 10% of [px]; null beyond the largest, which loads the original. The slack
     * lets full-width covers on 1080 px phones (player, show header) share the 1024 copy instead of
     * downloading a 2048 one; a 5% upscale is not visible.
     */
    fun bucket(px: Int): Int? = if (px <= 0) null else BUCKETS.firstOrNull { it * 11L >= px * 10L }

    /**
     * The smallest size a download is stored at. Library rows (64 dp, ~170 px) and grid tiles (~125-190 dp,
     * 330-500 px on a 1080 px phone) both fall within it, so the list and both grids share one copy of a
     * show's cover whatever the host: storing each request's own bucket made a list-size copy miss the
     * grid and download again.
     */
    const val LIBRARY_BUCKET = 512

    /**
     * The bucket a download is stored at: the request's own, but never below [LIBRARY_BUCKET]. Small
     * requests used to be stored at 1024 for hosts that cannot resize, so one download also served the
     * player and show header. A 1024 copy is 150-250 KB and a 512 one about a quarter of that, and at
     * 1024 a 180-show library alone took 30+ MB of the 64 MB cache (32 MB on low-RAM phones), so Inbox,
     * show-page and player artwork evicted Library covers and they downloaded again after every fling.
     * Now only covers that are drawn large are kept large; a show page opened from a 512 copy loads its
     * 1024 one behind the Library bitmap, which Cover holds as the placeholder (BrinkArtworkLoadSignals).
     */
    fun storedBucket(bucket: Int): Int = maxOf(bucket, LIBRARY_BUCKET)

    /** Keyed by the publisher URL, never the resized one, so cache readers only need what the feed stored. */
    fun cacheKey(url: String, bucket: Int): String = "brink-artwork/v1/$bucket/$url"

    /** The requested bucket, then larger ones (they downsample); [anySize] adds smaller ones last. */
    fun lookupOrder(bucket: Int, anySize: Boolean): List<Int> =
        BUCKETS.filter { it >= bucket } + if (anySize) BUCKETS.filter { it < bucket }.reversed() else emptyList()

    /** The same image at no less than [bucket] px where the host supports it; otherwise [url] unchanged. */
    fun sizedUrl(url: String, bucket: Int): String = runCatching { resized(url, bucket) }.getOrNull() ?: url

    // Hosts and values were checked against live responses (2026-11-27). Unlisted sizes are refused
    // with a 403 by Simplecast and BBC, so each rule only produces values the host is known to serve.
    private val OMNY_SIZES = listOf("thumbnail", "small", "medium", "large")
    private val SIMPLECAST_SIZES = intArrayOf(200, 300, 640, 1400, 3000)
    private const val BBC_MAX = 1024
    private val SQUARE_SEGMENT = Regex("/(\\d{2,5})x(\\d{2,5})/")
    private val BBC_SEGMENT = Regex("/images/ic/(\\d{2,5})x(\\d{2,5})/")
    private val BRIGHTSPOT_RESIZE = Regex("/resize/(\\d{2,5})/")
    private val APPLE_FILE = Regex("/(\\d{2,5})x(\\d{2,5})bb(-\\d+)?\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)

    private fun resized(url: String, bucket: Int): String? {
        val uri = URI(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = uri.host?.lowercase() ?: return null
        return when {
            host == "omnycontent.com" || host.endsWith(".omnycontent.com") -> withQuery(url, "size") { current ->
                val wanted = when (bucket) { 256 -> "Small"; 512 -> "Medium"; else -> null }
                val rank = OMNY_SIZES.indexOf(current?.lowercase())
                wanted?.takeIf { rank > OMNY_SIZES.indexOf(it.lowercase()) }
            }
            // NPR snaps up to its own steps (256 -> 300, 512 -> 600, 1024 -> 1100).
            host == "media.npr.org" -> withQuery(url, "s") { current ->
                current?.toIntOrNull()?.takeIf { it > bucket }?.let { bucket.toString() }
            }
            host.endsWith(".brightspotcdn.com") -> withPath(url, BRIGHTSPOT_RESIZE) { match ->
                match.groupValues[1].toInt().takeIf { it > bucket }?.let { "/resize/$bucket/" }
            }
            host == "ichef.bbci.co.uk" -> withPath(url, BBC_SEGMENT) { match ->
                square(match)?.takeIf { bucket <= BBC_MAX && it > bucket }?.let { "/images/ic/${bucket}x$bucket/" }
            }
            host == "image.simplecastcdn.com" -> withPath(url, SQUARE_SEGMENT) { match ->
                val current = square(match) ?: return@withPath null
                SIMPLECAST_SIZES.firstOrNull { it >= bucket }?.takeIf { it < current }?.let { "/${it}x$it/" }
            }
            host.endsWith(".mzstatic.com") -> withPath(url, APPLE_FILE) { match ->
                square(match)?.takeIf { it > bucket }?.let {
                    "/${bucket}x${bucket}bb${match.groupValues[3]}.${match.groupValues[4]}"
                }
            }
            else -> null
        }
    }

    private fun square(match: MatchResult): Int? =
        match.groupValues[1].toInt().takeIf { it == match.groupValues[2].toInt() }

    /** Replace one query value in place, leaving every other byte of the URL as the feed wrote it. */
    private fun withQuery(url: String, name: String, value: (String?) -> String?): String? {
        val fragmentAt = url.indexOf('#').let { if (it < 0) url.length else it }
        val queryAt = url.indexOf('?').takeIf { it in 0 until fragmentAt } ?: return null
        val parts = url.substring(queryAt + 1, fragmentAt).split('&')
        val index = parts.indexOfFirst { it.substringBefore('=').equals(name, ignoreCase = true) }
        if (index < 0) return null
        val replacement = value(parts[index].substringAfter('=', "")) ?: return null
        val query = parts.toMutableList().also { it[index] = parts[index].substringBefore('=') + "=" + replacement }
        return url.substring(0, queryAt + 1) + query.joinToString("&") + url.substring(fragmentAt)
    }

    private fun withPath(url: String, pattern: Regex, value: (MatchResult) -> String?): String? {
        val pathEnd = url.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) url.length else it }
        val match = pattern.find(url.substring(0, pathEnd)) ?: return null
        val replacement = value(match) ?: return null
        return url.substring(0, match.range.first) + replacement + url.substring(match.range.last + 1)
    }
}
