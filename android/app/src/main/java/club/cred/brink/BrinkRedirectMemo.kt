package club.cred.brink

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Where a podcast's tracking redirects ended. Prefix chains (Podtrac → pscrb.fm → swap.fm → CDN…) run 3–8 hops
 * through separate hosts, and far from those servers every hop is a new connection and TLS handshake: 8–13 s
 * before the first audio byte. Media3 walked the whole chain again on every open of the same episode, so a
 * resumed episode paid it twice (the header read, then the jump to the saved position), and so did each seek
 * outside the buffer and each retry. Opens now go straight to the remembered end for a while, and the paused
 * episode the listener is likely to resume is resolved before they press play. The trackers still see each
 * listen's first request, and a dynamically stitched file stays the same file across range requests.
 */
internal object BrinkRedirectMemo {
    const val TTL_MS = 30 * 60_000L
    private const val CAPACITY = 64
    private data class Entry(val target: String, val at: Long)
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > CAPACITY
    }
    private val resolving = HashSet<String>()
    private val resolver = Executors.newSingleThreadExecutor { task -> Thread(task, "BrinkRedirects").apply { isDaemon = true } }

    fun remote(uri: Uri?): Boolean = uri?.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")

    fun target(original: String, now: Long = SystemClock.elapsedRealtime()): String? = synchronized(lock) {
        val entry = entries[original] ?: return null
        if (now - entry.at in 0..TTL_MS) entry.target else { entries.remove(original); null }
    }

    /** Only an HTTPS end is kept, so a remembered target can never downgrade the transport. */
    fun remember(original: String, target: String, now: Long = SystemClock.elapsedRealtime()) {
        if (original == target || !target.startsWith("https://", ignoreCase = true)) return
        synchronized(lock) { entries[original] = Entry(target, now) }
    }

    fun forget(original: String) { synchronized(lock) { entries.remove(original) } }

    internal fun clearForTests() { synchronized(lock) { entries.clear(); resolving.clear() } }

    /** Resolve [original]'s chain in the background unless it is already known or being resolved. */
    fun prewarm(original: String) {
        if (!remote(Uri.parse(original))) return
        synchronized(lock) { if (target(original) != null || !resolving.add(original)) return }
        // Play pressed mid-walk does not wait for this: the library loads first, so the two walks start
        // together, and waiting measured slower than letting the player walk its own chain alongside.
        resolver.execute {
            try { BrinkDownloadRedirects.follow(original, ::probe)?.let { remember(original, it.toASCIIString()) } }
            catch (_: Exception) { /* Playback walks the chain itself. */ }
            finally { synchronized(lock) { resolving.remove(original) } }
        }
    }


    // Headers only, with the player's own request shape (no custom User-Agent), so ad stitching and
    // tracker routing pick the rendition the player would have been sent.
    private fun probe(target: URI): BrinkDownloadRedirects.Response {
        val connection = target.toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Range", "bytes=0-1")
        connection.setRequestProperty("Accept-Encoding", "identity")
        return try {
            BrinkDownloadRedirects.Response(connection.responseCode, connection.getHeaderField("Location"), connection.contentType)
        } finally { connection.disconnect() }
    }
}

/** Sits under the audio cache, so only network opens use or fill [BrinkRedirectMemo]. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class BrinkRedirectMemoDataSource(private val upstream: DataSource, private val logOpens: Boolean = false) : DataSource {
    /** Debuggable builds log each open's route and time under BrinkAudioOpen. */
    class Factory(context: android.content.Context, private val upstream: DataSource.Factory) : DataSource.Factory {
        private val logOpens = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        override fun createDataSource(): DataSource = BrinkRedirectMemoDataSource(upstream.createDataSource(), logOpens)
    }

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (!BrinkRedirectMemo.remote(dataSpec.uri)) return upstream.open(dataSpec)
        val original = dataSpec.uri.toString()
        val started = SystemClock.elapsedRealtime()
        BrinkRedirectMemo.target(original)?.let { target ->
            try {
                return upstream.open(dataSpec.withUri(Uri.parse(target))).also { log("remembered", started, dataSpec) }
            } catch (stale: HttpDataSource.HttpDataSourceException) {
                // A signed CDN link expired or the node is gone: walk the chain again.
                BrinkRedirectMemo.forget(original)
                runCatching { upstream.close() }
            }
        }
        val length = upstream.open(dataSpec)
        upstream.uri?.toString()?.let { BrinkRedirectMemo.remember(original, it) }
        log("chain", started, dataSpec)
        return length
    }

    private fun log(route: String, started: Long, dataSpec: DataSpec) {
        if (logOpens) android.util.Log.d("BrinkAudioOpen",
            "route=$route open_ms=${SystemClock.elapsedRealtime() - started} position=${dataSpec.position}")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()
}
