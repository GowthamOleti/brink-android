package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.net.Uri
import androidx.media3.datasource.DataSpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkMediaSourceResolverTest {
    @Test fun anAlreadyQueuedItemUsesADownloadThatCompletesBeforeItsSourceOpens() {
        var copy: OfflineDownload? = null
        val resolver = BrinkMediaSourceResolver({ copy }) { true }
        val spec = DataSpec.Builder().setUri("https://example.com/audio.mp3").setKey("episode")
            .setPosition(1_234).setLength(456).setHttpRequestHeaders(mapOf("X-Feed" to "test"))
            .setFlags(DataSpec.FLAG_ALLOW_GZIP).build()
        assertSame(spec, resolver.resolveDataSpec(spec))
        copy = OfflineDownload("episode", 1, DownloadManager.STATUS_SUCCESSFUL, localUri = "content://downloads/1")
        val opened = resolver.resolveDataSpec(spec)
        assertEquals(Uri.parse("content://downloads/1"), opened.uri)
        assertEquals(spec.position, opened.position)
        assertEquals(spec.length, opened.length)
        assertEquals(spec.key, opened.key)
        assertEquals(spec.httpRequestHeaders, opened.httpRequestHeaders)
        assertEquals(spec.flags, opened.flags)
    }

    @Test fun aRemovedFileFallsBackOnTheNextOpenWithoutRebuildingTheQueue() {
        val file = File.createTempFile("brink-source", ".audio").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val copy = OfflineDownload("episode", 1, DownloadManager.STATUS_SUCCESSFUL, localUri = Uri.fromFile(file).toString())
            val resolver = BrinkMediaSourceResolver({ copy }) { File(requireNotNull(it.path)).isFile }
            val spec = DataSpec.Builder().setUri("https://example.com/audio.mp3").setKey("episode").setPosition(100).build()
            assertEquals(Uri.fromFile(file), resolver.resolveDataSpec(spec).uri)
            assertTrue(file.delete())
            assertSame(spec, resolver.resolveDataSpec(spec))
        } finally { file.delete() }
    }

    @Test fun failedOwnershipLookupOrReadPermissionDoesNotHideTheCanonicalSource() {
        val spec = DataSpec.Builder().setUri("https://example.com/audio.mp3").setKey("episode").build()
        assertSame(spec, BrinkMediaSourceResolver({ error("Unavailable download manager") }) { true }.resolveDataSpec(spec))
        val copy = OfflineDownload("episode", 1, DownloadManager.STATUS_SUCCESSFUL, localUri = "content://downloads/1")
        assertSame(spec, BrinkMediaSourceResolver({ copy }) { throw SecurityException("Revoked") }.resolveDataSpec(spec))
    }

    @Test fun mediaItemsKeepStableIdentityMetadataAndCanonicalUriWhenADownloadWasPreviouslyKnown() {
        val context = RuntimeEnvironment.getApplication()
        val episode = Episode("episode", "show", "Title", "Show", "", "https://example.com/audio.mp3", 60, "Today", R.drawable.vergecast)
        val item = episodeMediaItem(context, episode, "content://downloads/obsolete")
        assertEquals(episode.id, item.mediaId)
        assertEquals(episode.title, item.mediaMetadata.title)
        assertEquals(episode.showTitle, item.mediaMetadata.artist)
        assertEquals(episode.audio, item.localConfiguration?.uri.toString())
        assertEquals(episode.id, item.localConfiguration?.customCacheKey)
    }
}
