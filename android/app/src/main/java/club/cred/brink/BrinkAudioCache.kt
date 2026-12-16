package club.cred.brink

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import club.cred.brink.thirdparty.PocketCastsCachedLengthValidatingDataSource
import java.io.IOException
import java.security.MessageDigest

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object BrinkAudioCachePolicy {
    const val FREE_SPACE_RESERVE = 128L * 1024 * 1024
    const val FRAGMENT_BYTES = 2L * 1024 * 1024
    fun budget(constrained: Boolean): Long = (if (constrained) 32L else 128L) * 1024 * 1024
    fun remote(uri: Uri): Boolean = uri.scheme.equals("https", true) || uri.scheme.equals("http", true)
    // ID and the canonical source revision both matter. URLs may contain private feed tokens;
    // cache keys contain only their digest rather than raw URLs. The validating
    // upstream reports the canonical URI so signed redirect URLs are not persisted.
    fun key(spec: DataSpec): String = "audio-v1:" + BrinkDigests.sha256Hex("${spec.key.orEmpty()}\u0000${spec.uri}")
}

/** One cache lock per process; construction and index reads happen only on Media3's loader. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object BrinkAudioCache {
    @Volatile private var cache: SimpleCache? = null
    private var unavailable = false
    @Synchronized private fun obtain(context: Context): Cache? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        cache?.let { return it }
        if (unavailable || context.cacheDir.brinkFreeBytes() < BrinkAudioCachePolicy.FREE_SPACE_RESERVE) return null
        return try {
            val opened = SimpleCache(context.cacheDir.resolve("audio-stream-v1"),
                LeastRecentlyUsedCacheEvictor(BrinkAudioCachePolicy.budget(BrinkDeviceProfile.from(context).constrained)),
                StandaloneDatabaseProvider(context))
            try { opened.checkInitialization() } catch (failure: Exception) { opened.release(); throw failure }
            cache = opened
            opened
        } catch (_: Exception) { unavailable = true; null }
    }
    fun fullyCached(uri: Uri, customKey: String?): Boolean {
        val storage = cache ?: return false
        val key = BrinkAudioCachePolicy.key(DataSpec.Builder().setUri(uri).setKey(customKey).build())
        val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(storage.getContentMetadata(key))
        return length > 0 && storage.isCached(key, 0, length)
    }

    /** Called by the service on IO so the cache index can open before a listener presses Play. */
    fun warm(context: Context) { runCatching { obtain(context.applicationContext) } }
    /** Bytes held by the temporary stream cache; call off the main thread. */
    fun usage(context: Context): Long = runCatching { obtain(context.applicationContext)?.cacheSpace ?: 0L }.getOrDefault(0L)
    /** Removes every cached resource not currently locked by playback; returns false when something was kept. */
    fun clear(context: Context): Boolean {
        val cache = obtain(context.applicationContext) ?: return true
        var complete = true
        for (key in cache.keys.toList()) try { cache.removeResource(key) } catch (_: Exception) { complete = false }
        return complete && cache.cacheSpace == 0L
    }
    fun factory(context: Context, upstream: DataSource.Factory, playback: Boolean = false): DataSource.Factory {
        val app = context.applicationContext
        return BrinkCachingDataSourceFactory(upstream, { obtain(app) },
            { app.cacheDir.brinkFreeBytes() >= BrinkAudioCachePolicy.FREE_SPACE_RESERVE }, playback = playback)
    }
    /** Direct CacheDataSource for background CacheWriter prefetch; returns null if cache is unavailable. */
    internal fun writerDataSource(context: Context, upstream: DataSource.Factory): CacheDataSource? {
        val app = context.applicationContext
        val storage = obtain(app) ?: return null
        return brinkCacheDataSourceFactory(storage, upstream) {
            app.cacheDir.brinkFreeBytes() >= BrinkAudioCachePolicy.FREE_SPACE_RESERVE
        }.createDataSource() as? CacheDataSource
    }
}

/** The factory is safe to build on main; it obtains cache/index state only inside open(). */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class BrinkCachingDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val cache: () -> Cache?,
    private val writable: () -> Boolean,
    private val cacheFactory: (Cache, DataSource.Factory, () -> Boolean) -> DataSource.Factory = ::brinkCacheDataSourceFactory,
    private val playback: Boolean = false,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private var delegate: DataSource? = null
        private var bypassCacheAfterFailure = false
        private var usingCache = false
        private val listeners = mutableListOf<androidx.media3.datasource.TransferListener>()
        override fun addTransferListener(listener: androidx.media3.datasource.TransferListener) {
            listeners.add(listener); delegate?.addTransferListener(listener)
        }
        override fun open(dataSpec: DataSpec): Long {
            val remote = BrinkAudioCachePolicy.remote(dataSpec.uri)
            val storage = if (remote && !bypassCacheAfterFailure) runCatching(cache).getOrNull() else null
            usingCache = storage != null
            val factory = if (storage == null) upstream else cacheFactory(storage, upstream, writable)
            val source = factory.createDataSource()
            delegate = source
            listeners.forEach(source::addTransferListener)
            val spec = if (storage == null) dataSpec else dataSpec.buildUpon()
                .setFlags(dataSpec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
            return try { source.open(spec).also { if (playback) BrinkTranscriptPlayback.opened(spec, storage) } } catch (failure: IOException) {
                if (usingCache) bypassCacheAfterFailure = true
                if (storage == null || generateSequence<Throwable>(failure) { it.cause }.none { it is Cache.CacheException }) throw failure
                runCatching { source.close() }
                val fallback = upstream.createDataSource()
                delegate = fallback; usingCache = false; listeners.forEach(fallback::addTransferListener)
                fallback.open(dataSpec).also { if (playback) BrinkTranscriptPlayback.opened(dataSpec, null) }
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
            checkNotNull(delegate).read(buffer, offset, length)
        } catch (failure: IOException) {
            // Media3 retries this wrapper at its current byte position. Retain the bypass
            // across close/open so a damaged span cannot consume every retry attempt.
            if (usingCache) bypassCacheAfterFailure = true
            throw failure
        }
        override fun getUri(): Uri? = delegate?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders.orEmpty()
        override fun close() { val opened = delegate; delegate = null; opened?.close() }
    }
}

/** Disk writes are opportunistic: ENOSPC or low storage disables caching, never the audio read. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class BrinkBestEffortCacheSink(private val delegate: DataSink, private val writable: () -> Boolean) : DataSink {
    private var active = false
    private var sinceCheck = 0
    private var fragment: DataSpec? = null
    private var written = 0L
    override fun open(dataSpec: DataSpec) {
        sinceCheck = 0
        written = 0
        fragment = dataSpec
        if (!runCatching(writable).getOrDefault(false)) return
        try { delegate.open(dataSpec); active = true } catch (_: Exception) { finish() }
    }
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!active) return
        sinceCheck += length
        if (sinceCheck >= 512 * 1024) {
            sinceCheck = 0
            if (!runCatching(writable).getOrDefault(false)) { finish(); return }
        }
        try {
            delegate.write(buffer, offset, length)
            written += length
            val spec = fragment ?: return
            if (written != spec.length && BrinkTranscriptPlayback.shouldCommit(spec.key, spec.position, spec.position + written)) {
                // Close just the cache file. Keep the upstream connection and Media3 hole lock.
                finish()
                open(spec.subrange(written))
            }
        } catch (_: Exception) { finish() }
    }
    private fun finish() { active = false; try { delegate.close() } catch (_: Exception) { } }
    override fun close() { if (active) finish() }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun brinkCacheDataSourceFactory(storage: Cache, upstream: DataSource.Factory, writable: () -> Boolean): DataSource.Factory {
    return CacheDataSource.Factory()
        .setCache(storage)
        .setCacheKeyFactory(BrinkAudioCachePolicy::key)
        .setUpstreamDataSourceFactory(PocketCastsCachedLengthValidatingDataSource.Factory(upstream, storage))
        .setCacheWriteDataSinkFactory { BrinkBestEffortCacheSink(CacheDataSink.Factory().setCache(storage)
            .setFragmentSize(BrinkAudioCachePolicy.FRAGMENT_BYTES).createDataSink(), writable) }
        // Never wait for another reader/writer's locked span. Cache problems must not
        // make publisher playback unavailable on devices with failing/full storage.
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}
