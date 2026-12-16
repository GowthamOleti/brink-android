package club.cred.brink

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.ContentMetadata
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAudioCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private fun cache(limit: Long = 1L shl 20) = SimpleCache(folder.newFolder(), LeastRecentlyUsedCacheEvictor(limit),
        StandaloneDatabaseProvider(RuntimeEnvironment.getApplication()))
    private fun spec(url: String = "https://example.com/episode.mp3", position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()) =
        DataSpec.Builder().setUri(url).setKey("same-episode").setPosition(position).setLength(length).build()
    private fun read(factory: DataSource.Factory, spec: DataSpec): ByteArray {
        val source = factory.createDataSource()
        return try {
            source.open(spec)
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(257)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        } finally { source.close() }
    }
    @Test fun studioTimingUsesDownloadManagerContentDescriptor() {
        val app = RuntimeEnvironment.getApplication()
        val frames = StudioRecording.frames(22)
        val file = folder.newFile().apply { writeBytes(StudioRecording.bytes(frames)) }
        val uri = Uri.parse("content://test-downloads/42")
        val provider = object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "audio/mpeg"
            override fun insert(uri: Uri, values: android.content.ContentValues?) = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
            override fun openFile(uri: Uri, mode: String) =
                android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        }
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "test-downloads" })
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("test-downloads", provider)
        val episode = Episode(id = "download", showId = "s", title = "t", showTitle = "s",
            description = "", audio = spec().uri.toString(), durationSeconds = 4, date = "", artwork = 0)
        val entry = BrinkStudioCache.Entry(listOf(TranscriptCue(100, 300, "verified")), StudioRecording.proof(frames))
        BrinkTranscriptPlayback.opened(DataSpec.Builder().setUri(uri).setKey(episode.id).build(), null)
        val result = runBlocking {
            withTimeout(3000) { BrinkTranscriptPlayback.follow(app, episode, entry).first { it.isNotEmpty() } }
        }
        assertEquals(entry.words, result)
    }

    @Test fun studioTimingReadsOnlyPlaybackCache() {
        val cache = cache()
        try {
            val frames = StudioRecording.frames(22)
            val data = StudioRecording.bytes(frames)
            val network = MemoryUpstream(data)
            val source = BrinkCachingDataSourceFactory(network, { cache }, { true }, playback = true)
            read(source, spec())
            network.available = false
            val episode = Episode(id = "same-episode", showId = "s", title = "t", showTitle = "s",
                description = "", audio = spec().uri.toString(), durationSeconds = 4, date = "", artwork = 0)
            val entry = BrinkStudioCache.Entry(listOf(TranscriptCue(100, 300, "verified")), StudioRecording.proof(frames))
            val result = runBlocking {
                withTimeout(5000) {
                    BrinkTranscriptPlayback.follow(RuntimeEnvironment.getApplication(), episode, entry).first { it.isNotEmpty() }
                }
            }
            assertEquals(entry.words, result)
            assertEquals(1, network.opens)
        } finally { cache.release() }
    }

    @Test fun studioTimingCanFollowCommittedPrefixBeforePlaybackCloses() {
        val cache = cache()
        val first = StudioRecording.frames(22)
        val second = StudioRecording.frames(13)
        val data = StudioRecording.bytes(first + second)
        val network = MemoryUpstream(data)
        val source = BrinkCachingDataSourceFactory(network, { cache }, { true }, playback = true).createDataSource()
        try {
            val request = spec()
            source.open(request)
            val episode = Episode(id = "same-episode", showId = "s", title = "t", showTitle = "s",
                description = "", audio = request.uri.toString(), durationSeconds = 9, date = "", artwork = 0)
            val entry = BrinkStudioCache.Entry(listOf(TranscriptCue(100, 300, "verified"), TranscriptCue(5000, 5500, "pending")),
                StudioRecording.proof(first, second))
            runBlocking {
                withTimeout(5000) {
                    val result = async {
                        BrinkTranscriptPlayback.follow(RuntimeEnvironment.getApplication(), episode, entry).first { it.isNotEmpty() }
                    }
                    val key = BrinkAudioCachePolicy.key(request)
                    while (!BrinkTranscriptPlayback.shouldCommit(key, 0, data.size.toLong())) delay(10)
                    val bytes = ByteArray(data.size)
                    var at = 0
                    while (at < data.size / 2) at += source.read(bytes, at, data.size / 2 - at)
                    assertEquals(listOf(entry.words.first(), TranscriptCue(0, 0, "pending")), result.await())
                    while (at < data.size) at += source.read(bytes, at, data.size - at)
                    assertArrayEquals(data, bytes)
                }
            }
            source.close()
            network.available = false
            assertArrayEquals(data, read(BrinkCachingDataSourceFactory(network, { cache }, { true }), request))
            assertEquals(1, network.opens)
        } finally { source.close(); cache.release() }
    }

    @Test fun replayAndSeekReusePersistedBytesWithoutUpstream() {
        val cache = cache()
        try {
            val data = ByteArray(8192) { (it % 251).toByte() }
            val network = MemoryUpstream(data)
            val factory = BrinkCachingDataSourceFactory(network, { cache }, { true })
            assertArrayEquals(data, read(factory, spec()))
            assertEquals(1, network.opens)
            network.available = false
            assertArrayEquals(data, read(factory, spec()))
            assertArrayEquals(data.copyOfRange(2000, 3000), read(factory, spec(position = 2000, length = 1000)))
            assertEquals(1, network.opens)
        } finally { cache.release() }
    }
    @Test fun changedCanonicalSourceCannotReadOldEpisodeBytes() {
        val cache = cache()
        try {
            val first = MemoryUpstream(ByteArray(2048) { 1 })
            read(BrinkCachingDataSourceFactory(first, { cache }, { true }), spec())
            val changed = MemoryUpstream(ByteArray(2048) { 2 })
            val revision = spec("https://example.com/episode-v2.mp3")
            assertNotEquals(BrinkAudioCachePolicy.key(spec()), BrinkAudioCachePolicy.key(revision))
            assertArrayEquals(changed.data, read(BrinkCachingDataSourceFactory(changed, { cache }, { true }), revision))
            assertEquals(1, changed.opens)
        } finally { cache.release() }
    }
    @Test fun leastRecentlyUsedCacheStaysWithinByteBudget() {
        val cache = cache(5_000)
        try {
            val network = MemoryUpstream(ByteArray(4_000) { 3 })
            val factory = BrinkCachingDataSourceFactory(network, { cache }, { true })
            read(factory, spec("https://example.com/one.mp3"))
            read(factory, spec("https://example.com/two.mp3"))
            assertTrue(cache.cacheSpace <= 5_000)
            assertTrue(cache.getCachedSpans(BrinkAudioCachePolicy.key(spec("https://example.com/one.mp3"))).isEmpty())
        } finally { cache.release() }
    }
    @Test fun localCopiesNeverObtainCacheAndLowStorageStillStreams() {
        val local = MemoryUpstream(ByteArray(1024) { 4 })
        val noCache = BrinkCachingDataSourceFactory(local, { error("Local media must bypass cache") }, { false })
        assertArrayEquals(local.data, read(noCache, spec("content://downloads/42")))
        val cache = cache()
        try {
            val network = MemoryUpstream(ByteArray(2048) { 5 })
            assertArrayEquals(network.data, read(BrinkCachingDataSourceFactory(network, { cache }, { false }), spec()))
            assertEquals(0, cache.cacheSpace)
        } finally { cache.release() }
    }
    @Test fun cacheInitializationFailureFallsBackToPublisher() {
        val network = MemoryUpstream(ByteArray(1024) { 6 })
        assertArrayEquals(network.data, read(BrinkCachingDataSourceFactory(network, { throw IOException("Broken index") }, { true }), spec()))
    }
    @Test fun diskWriteFailureCannotFailAudioConsumption() {
        var writes = 0
        var closes = 0
        val sink = BrinkBestEffortCacheSink(object : DataSink {
            override fun open(dataSpec: DataSpec) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) { writes++; throw IOException("No space") }
            override fun close() { closes++ }
        }, { true })
        sink.open(spec()); sink.write(ByteArray(8), 0, 8); sink.write(ByteArray(8), 0, 8); sink.close()
        assertEquals(1, writes); assertEquals(1, closes)
    }
    @Test fun changedPublisherLengthEvictsStalePartialBytesAndFallsBackAtTheRequestedRange() {
        val cache = cache()
        try {
            val old = MemoryUpstream(ByteArray(4096) { 1 })
            read(BrinkCachingDataSourceFactory(old, { cache }, { true }), spec(length = 1024))
            val replacement = MemoryUpstream(ByteArray(8192) { 7 })
            val bytes = read(BrinkCachingDataSourceFactory(replacement, { cache }, { true }), spec(position = 2048, length = 256))
            assertArrayEquals(ByteArray(256) { 7 }, bytes)
            assertTrue(cache.getCachedSpans(BrinkAudioCachePolicy.key(spec())).isEmpty())
        } finally { cache.release() }
    }
    @Test fun lockedCacheSpanDoesNotBlockPlayback() {
        val cache = cache()
        val hole = cache.startReadWriteNonBlocking(BrinkAudioCachePolicy.key(spec()), 0, 4096)!!
        try {
            val network = MemoryUpstream(ByteArray(4096) { 8 })
            assertArrayEquals(network.data, read(BrinkCachingDataSourceFactory(network, { cache }, { true }), spec()))
            assertEquals(1, network.opens)
        } finally { cache.releaseHoleSpan(hole); cache.release() }
    }
    @Test fun fallingStorageReserveStopsFurtherCacheWrites() {
        var writable = true
        var writes = 0
        var closes = 0
        val sink = BrinkBestEffortCacheSink(object : DataSink {
            override fun open(dataSpec: DataSpec) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) { writes++ }
            override fun close() { closes++ }
        }, { writable })
        sink.open(spec())
        sink.write(ByteArray(256 * 1024), 0, 256 * 1024)
        writable = false
        sink.write(ByteArray(512 * 1024), 0, 512 * 1024)
        sink.write(ByteArray(8), 0, 8)
        sink.close()
        assertEquals(1, writes); assertEquals(1, closes)
    }
    @Test fun signedRedirectsAreNotPersistedAndReplayStillUsesCache() {
        val cache = cache()
        try {
            val canonical = spec("https://publisher.example/audio.mp3?private-feed=secret")
            val network = MemoryUpstream(ByteArray(2048) { 9 }).apply {
                redirectedUri = Uri.parse("https://cdn.example/signed.mp3?signature=private-token")
            }
            val factory = BrinkCachingDataSourceFactory(network, { cache }, { true })
            assertArrayEquals(network.data, read(factory, canonical))
            val key = BrinkAudioCachePolicy.key(canonical)
            assertFalse(key.contains("secret"))
            assertNull(ContentMetadata.getRedirectedUri(cache.getContentMetadata(key)))
            network.available = false
            assertArrayEquals(network.data, read(factory, canonical))
            assertEquals(1, network.opens)
        } finally { cache.release() }
    }
    @Test fun aReadFailureBypassesTheBadCacheOnTheNextOpenAtTheRequestedPosition() {
        val cache = cache()
        var cacheOpens = 0
        val network = MemoryUpstream(ByteArray(4096) { (it % 251).toByte() })
        val factory = BrinkCachingDataSourceFactory(network, { cache }, { true }, { _, _, _ ->
            DataSource.Factory {
                object : DataSource {
                    override fun addTransferListener(transferListener: TransferListener) = Unit
                    override fun open(dataSpec: DataSpec): Long { cacheOpens++; return 4096 }
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("Bad cached bytes")
                    override fun getUri(): Uri = Uri.parse("https://example.com/episode.mp3")
                    override fun close() = Unit
                }
            }
        })
        val source = factory.createDataSource()
        try {
            source.open(spec())
            assertThrows(IOException::class.java) { source.read(ByteArray(32), 0, 32) }
            source.close()
            source.open(spec(position = 100, length = 200))
            val bytes = ByteArray(200)
            assertEquals(200, source.read(bytes, 0, bytes.size))
            assertArrayEquals(network.data.copyOfRange(100, 300), bytes)
            assertEquals(1, cacheOpens)
            assertEquals(1, network.opens)
        } finally { source.close(); cache.release() }
    }
    private class MemoryUpstream(val data: ByteArray) : DataSource.Factory {
        var opens = 0
        var available = true
        var redirectedUri: Uri? = null
        override fun createDataSource(): DataSource = object : DataSource {
            private var position = 0
            private var end = 0
            private var spec: DataSpec? = null
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                check(available) { "Unexpected network access" }
                opens++; spec = dataSpec; position = dataSpec.position.toInt()
                end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) data.size else minOf(data.size, position + dataSpec.length.toInt())
                return (end - position).toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= end) return C.RESULT_END_OF_INPUT
                val count = minOf(length, end - position)
                data.copyInto(buffer, offset, position, position + count); position += count
                return count
            }
            override fun getUri(): Uri? = redirectedUri ?: spec?.uri
            override fun getResponseHeaders(): Map<String, List<String>> = mapOf("Content-Range" to listOf("bytes 0-${data.lastIndex}/${data.size}"))
            override fun close() = Unit
        }
    }
}
