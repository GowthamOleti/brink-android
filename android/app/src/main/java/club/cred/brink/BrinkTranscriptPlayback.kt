package club.cred.brink

import android.content.Context
import android.net.Uri
import android.system.Os
import java.io.FileInputStream
import java.io.FilterInputStream
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Observe successful player opens, including the resolver's choice between a download and a stream. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object BrinkTranscriptPlayback {
    private data class Source(val uri: Uri, val storage: Cache?, val generation: Long)
    private val sources = MutableStateFlow<Map<String, Source>>(emptyMap())
    private var generation = 0L

    @Synchronized
    fun opened(spec: DataSpec, storage: Cache?) {
        val id = spec.key ?: return
        val previous = sources.value[id]
        if (spec.position > 0 && previous?.uri == spec.uri && previous.storage === storage) return
        sources.value = LinkedHashMap(sources.value).apply {
            remove(id)
            if (size >= 8) remove(keys.first())
            put(id, Source(spec.uri, storage, ++generation))
        }
    }

    // The normal 2 MiB fragment can cover several minutes. Commit earlier only for a watched
    // resource, at catalog boundaries or after 512 KiB (for shifted sections).
    private val watched = ConcurrentHashMap<String, LongArray>()

    fun shouldCommit(key: String?, start: Long, end: Long): Boolean {
        if (key == null || watched.isEmpty()) return false
        val boundaries = watched[key] ?: return false
        if (end - start >= 512 * 1024) return true
        val i = boundaries.binarySearch(start + 1)
        val next = if (i >= 0) i else -i - 1
        return next < boundaries.size && boundaries[next] <= end
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun follow(context: Context, episode: Episode, entry: BrinkStudioCache.Entry): Flow<List<TranscriptCue>> =
        sources.map { it[episode.id] }.distinctUntilChanged().flatMapLatest { source ->
            flow {
                emit(emptyList<BrinkVerifiedSpan>())
                val proof = entry.proof ?: return@flow
                if (source == null) return@flow
                val job = currentCoroutineContext()
                var index = BrinkTranscriptAlignment(proof)
                if (source.storage != null && source.uri.toString() == episode.audio) {
                    val key = BrinkAudioCachePolicy.key(DataSpec.Builder().setUri(source.uri).setKey(episode.id).build())
                    val cache = source.storage
                    // No upstream factory. A hole or eviction fails closed and cannot trigger a download.
                    val factory = CacheDataSource.Factory().setCache(cache).setCacheWriteDataSinkFactory(null)
                    val highWater = AtomicLong()
                    val revision = AtomicLong()
                    var verifiedRevision = 0L
                    changes(cache, key, proof, highWater, revision).collect {
                        val epoch = revision.get()
                        if (verifiedRevision != epoch) {
                            emit(emptyList())
                            index = BrinkTranscriptAlignment(proof)
                            highWater.set(0)
                            verifiedRevision = epoch
                        }
                        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                        val next = cache.getCachedLength(key, highWater.get(), BrinkAudioProof.MAX_BYTES + 1)
                        if (next <= 0) return@collect
                        val available = highWater.addAndGet(next)
                        val audio = BrinkProofAudio { position ->
                            val spec = DataSpec.Builder().setUri(source.uri).setKey(key).setPosition(position)
                                .setLength(available - position).build()
                            DataSourceInputStream(factory.createDataSource(), spec)
                        }
                        val spans = index.advance(audio, available, available == length) { job.ensureActive() }
                        if (epoch == revision.get()) emit(spans)
                    }
                } else {
                    if (source.uri.scheme !in setOf("content", "file")) return@flow
                    val spans = verifyDownload(context, source.uri, index) { job.ensureActive() }
                    emit(spans)
                }
            }.catch { emit(emptyList()) }
        }.distinctUntilChanged().map { spans ->
            if (spans.isEmpty()) emptyList() else BrinkCloudTranscripts.present(entry.words, spans)
                .takeIf { it.timed }?.cues.orEmpty()
        }.flowOn(Dispatchers.IO)

    // DownloadManager supplies content:// URIs. A recovered copy uses file://. Pin a single
    // descriptor for all seeks so even a replacement mid-scan cannot mix two editions.
    private fun verifyDownload(context: Context, uri: Uri, index: BrinkTranscriptAlignment,
        check: () -> Unit): List<BrinkVerifiedSpan> {
        fun open() = requireNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r"))
        fun identity(fd: android.content.res.AssetFileDescriptor) = Os.fstat(fd.fileDescriptor).let {
            listOf(it.st_dev, it.st_ino, it.st_size, it.st_mtime, it.st_ctime, fd.startOffset, fd.length)
        }
        return open().use { descriptor ->
            val before = identity(descriptor)
            val size = descriptor.length
            require(size in 1..BrinkAudioProof.MAX_BYTES)
            FileInputStream(descriptor.fileDescriptor).use { stream ->
                val audio = BrinkProofAudio { offset ->
                    stream.channel.position(descriptor.startOffset + offset)
                    object : FilterInputStream(stream) { override fun close() = Unit }
                }
                val spans = index.advance(audio, size, true, check)
                if (before == open().use(::identity)) spans else emptyList()
            }
        }
    }

    private fun changes(cache: Cache, key: String, proof: BrinkAudioProof, highWater: AtomicLong, revision: AtomicLong) = callbackFlow {
        val boundaries = LongArray(proof.parts.size) { proof.parts[it].let { p -> p.offset + p.length } }
        val listener = object : Cache.Listener {
            override fun onSpanAdded(cache: Cache, span: CacheSpan) {
                // Eviction during long playback is normal. Replacing previously scanned bytes
                // invalidates the entire frame clock, even when the new edition has the same size.
                if (span.position < highWater.get()) revision.incrementAndGet()
                trySend(Unit)
            }
            override fun onSpanRemoved(cache: Cache, span: CacheSpan) { trySend(Unit) }
            override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
        }
        cache.addListener(key, listener)
        watched[key] = boundaries
        trySend(Unit)
        awaitClose {
            watched.remove(key, boundaries)
            cache.removeListener(key, listener)
        }
    }.conflate()
}
