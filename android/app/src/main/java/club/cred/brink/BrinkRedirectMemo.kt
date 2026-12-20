package club.cred.brink

import androidx.core.net.toUri

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Where a podcast's tracking redirects ended. Prefix chains (Podtrac → pscrb.fm → swap.fm → CDN…) run 3–8 hops
 * through separate hosts, and far from those servers every hop is a new connection and TLS handshake: 8–13 s
 * before the first audio byte. Media3 walked the whole chain again on every open of the same episode, so a
 * resumed episode paid it twice (the header read, then the jump to the saved position), and so did each seek
 * outside the buffer and each retry. Opens now go straight to the remembered end, and the paused episode the
 * listener is likely to resume is resolved before they press play. The trackers still see each listen's first
 * request, and a dynamically stitched file stays the same file across range requests.
 *
 * Ends survive restarts in a small cache file, because play is usually pressed within seconds of opening the
 * app, before a fresh walk could finish. A saved end is used at once and re-checked in the background; any
 * failed open falls back to the chain. Entries last 12 hours of wall-clock time.
 */
internal object BrinkRedirectMemo {
    const val TTL_MS = 12 * 60 * 60_000L
    private const val CAPACITY = 64
    private const val FILE = "redirect-ends-v1"
    private const val WRITE_DELAY_MS = 2_000L
    private data class Entry(val target: String, val at: Long, val verified: Boolean)
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > CAPACITY
    }
    private val resolving = HashSet<String>()
    private var file: File? = null
    private var loaded = false
    private var writeScheduled = false
    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "BrinkRedirects").apply { isDaemon = true } }

    /** Walks [original]'s chain to its playable end; replaced in tests. */
    internal var walk: (String) -> String? = { original -> BrinkDownloadRedirects.follow(original, ::probe)?.toASCIIString() }
    /** Whether a saved end still serves audio; replaced in tests. */
    internal var reachable: (String) -> Boolean = { target ->
        runCatching { probe(URI(target)).let { it.status in 200..299 && !BrinkDownloadRedirects.isErrorPage(it.contentType) } }
            .getOrDefault(false)
    }

    fun remote(uri: Uri?): Boolean = uri?.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")

    /** Sets where ends are saved. Cheap and safe on the main thread; the file is read on first use elsewhere. */
    fun install(context: Context) {
        synchronized(lock) { if (file == null) file = File(context.applicationContext.cacheDir, FILE) }
    }

    /** Call off the main thread: the first call reads the saved ends. */
    fun target(original: String, now: Long = System.currentTimeMillis()): String? = synchronized(lock) { fresh(original, now)?.target }

    /** Only an HTTPS end is kept, so a remembered target can never downgrade the transport. */
    fun remember(original: String, target: String, now: Long = System.currentTimeMillis(), verified: Boolean = true) {
        if (original == target || !savable(original) || !savable(target) || !target.startsWith("https://", ignoreCase = true)) return
        synchronized(lock) { load(); entries[original] = Entry(target, now, verified); scheduleWrite() }
    }

    /** A remembered end served audio in this process. */
    fun confirm(original: String) {
        synchronized(lock) {
            val entry = entries[original] ?: return
            if (!entry.verified) { entries[original] = entry.copy(verified = true); scheduleWrite() }
        }
    }

    fun forget(original: String) {
        synchronized(lock) { load(); if (entries.remove(original) != null) scheduleWrite() }
    }

    /**
     * Get [original] ready in the background: nothing to do for an end confirmed in this process; a saved end is
     * checked and confirmed, or dropped and walked again; an unknown chain is walked. Play pressed mid-walk does
     * not wait for this: waiting measured slower than letting the player walk its own chain alongside.
     */
    fun prewarm(context: Context, original: String) {
        install(context)
        if (!remote(original.toUri())) return
        synchronized(lock) { if (!resolving.add(original)) return }
        worker.execute {
            try {
                val known = synchronized(lock) { fresh(original, System.currentTimeMillis()) }
                when {
                    known?.verified == true -> Unit
                    known != null && reachable(known.target) -> confirm(original)
                    else -> { if (known != null) forget(original); walk(original)?.let { remember(original, it) } }
                }
            } catch (_: Exception) { /* Playback walks the chain itself. */ }
            finally { synchronized(lock) { resolving.remove(original) } }
        }
    }

    private fun fresh(original: String, now: Long): Entry? {
        load()
        val entry = entries[original] ?: return null
        if (now - entry.at in 0..TTL_MS) return entry
        entries.remove(original); scheduleWrite()
        return null
    }

    private fun savable(url: String) = url.none { it == '\t' || it == '\n' || it == '\r' }

    private fun load() {
        if (loaded) return
        val target = file ?: return
        loaded = true
        runCatching {
            if (target.isFile) target.forEachLine { line ->
                val parts = line.split('\t')
                val at = parts.getOrNull(2)?.toLongOrNull()
                if (parts.size == 3 && at != null && parts[1].startsWith("https://", ignoreCase = true)) entries[parts[0]] = Entry(parts[1], at, verified = false)
            }
        }
    }

    private fun scheduleWrite() {
        if (file == null || writeScheduled) return
        writeScheduled = true
        worker.schedule(::write, WRITE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun write() {
        val (target, lines) = synchronized(lock) {
            writeScheduled = false
            (file ?: return) to entries.map { (original, entry) -> "$original\t${entry.target}\t${entry.at}" }
        }
        runCatching {
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.bufferedWriter().use { out -> lines.forEach { out.write(it); out.write("\n") } }
            if (!temp.renameTo(target)) temp.delete()
        }
    }

    /** Forgets everything in memory; with [file], the next use reads that file as a fresh process would. */
    internal fun resetForTests(file: File? = null) {
        synchronized(lock) { entries.clear(); resolving.clear(); loaded = false; writeScheduled = false; this.file = file }
    }

    /** Runs pending writes and waits until earlier background work has finished. */
    internal fun flushForTests() {
        worker.submit {}.get(10, TimeUnit.SECONDS)
        write()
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
        init { BrinkRedirectMemo.install(context) }
        override fun createDataSource(): DataSource = BrinkRedirectMemoDataSource(upstream.createDataSource(), logOpens)
    }

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (!BrinkRedirectMemo.remote(dataSpec.uri)) return upstream.open(dataSpec)
        val original = dataSpec.uri.toString()
        val started = SystemClock.elapsedRealtime()
        BrinkRedirectMemo.target(original)?.let { target ->
            try {
                return upstream.open(dataSpec.withUri(target.toUri())).also {
                    BrinkRedirectMemo.confirm(original)
                    log("remembered", started, dataSpec)
                }
            } catch (stale: HttpDataSource.HttpDataSourceException) {
                // A signed CDN link expired or the node is gone: walk the chain again.
                BrinkRedirectMemo.forget(original)
                runCatching { upstream.close() }
            }
        }
        val length = try {
            upstream.open(dataSpec)
        } catch (response: HttpDataSource.InvalidResponseCodeException) {
            val target = secureSoundCloudRedirect(dataSpec, response) ?: throw response
            upstream.close()
            upstream.open(dataSpec.withUri(target))
        }
        upstream.uri?.toString()?.let { BrinkRedirectMemo.remember(original, it) }
        log("chain", started, dataSpec)
        return length
    }

    /** Chartable still emits HTTP SoundCloud stream URLs for some public RSS enclosures. */
    private fun secureSoundCloudRedirect(dataSpec: DataSpec, response: HttpDataSource.InvalidResponseCodeException): Uri? {
        if (response.responseCode != 302 || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) return null
        val origin = BrinkDownloadRedirects.secureUri(dataSpec.uri.toString()) ?: return null
        if (!origin.host.equals("chtbl.com", true) || origin.path?.startsWith("/track/") != true) return null

        // Media3 sends this opt-in on progressive opens. Do not replay any other headers across hosts.
        val headers = dataSpec.httpRequestHeaders
        if (headers.isNotEmpty() && headers.entries.singleOrNull()?.let {
                it.key.equals("Icy-MetaData", ignoreCase = true) && it.value == "1"
            } != true) return null
        val location = response.headerFields.entries.singleOrNull { it.key.equals("location", true) }
            ?.value?.singleOrNull() ?: return null
        val target = runCatching { URI(location) }.getOrNull() ?: return null
        if (!target.scheme.equals("http", true) || !target.host.equals("feeds.soundcloud.com", true) ||
            target.port != -1 || target.userInfo != null || target.rawFragment != null ||
            target.rawPath?.startsWith("/stream/") != true) return null

        // Keep the original byte range and cache key. The new request still uses normal TLS validation.
        return ("https:" + target.rawSchemeSpecificPart).toUri()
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
