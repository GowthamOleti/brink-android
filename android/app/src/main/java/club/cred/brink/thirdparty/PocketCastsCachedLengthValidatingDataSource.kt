/* SPDX-License-Identifier: MPL-2.0
 * Adapted from Automattic/pocket-casts-android revision 154161cf16c31208406043d6fcf6c0188cb13bc8.
 * Upstream: modules/services/repositories/src/main/java/au/com/shiftyjelly/pocketcasts/repositories/playback/CachedLengthValidatingDataSource.kt
 * Pocket Casts contributors; modifications copyright (c) 2026 Gowtham Oleti.
 * Changes: Brink package/name, always-on validation, no identifier/URL logging, and canonical reported URI
 * so Media3 does not persist signed redirect URLs in its cache metadata.
 */
package club.cred.brink.thirdparty

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations

/**
 * Detects when a cache miss fetches a different build of the media (e.g. new dynamically inserted ads) than the
 * cache holds, by comparing the served file size with the cached length. On a mismatch it evicts the stale cache
 * and throws a [Cache.CacheException] so [CacheDataSource] retries straight from upstream.
 */
@OptIn(UnstableApi::class)
class PocketCastsCachedLengthValidatingDataSource(
    private val upstream: DataSource,
    private val cache: Cache,
    private val validateWhileReading: Boolean = true,
) : DataSource {
    private var requestUri: Uri? = null
    private var mediaBuildChanged = false
    private var validatedKey: String? = null
    private var validatedLength = C.LENGTH_UNSET.toLong()

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        validatedKey = null
        requestUri = dataSpec.uri
        val length = upstream.open(dataSpec)
        val key = dataSpec.key
        if (key == null || mediaBuildChanged) {
            return length
        }
        val servedLength = servedDocumentSize(dataSpec)
        if (servedLength == C.LENGTH_UNSET.toLong()) {
            return length
        }
        val cachedLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        when (cachedLength) {
            C.LENGTH_UNSET.toLong() -> cache.storeContentLength(key, servedLength)

            servedLength -> Unit

            else -> {
                mediaBuildChanged = true
                upstream.close()
                cache.removeResource(key)
                cache.storeContentLength(key, servedLength)
                val message = "Media for '$key' changed length from $cachedLength to $servedLength bytes"
                throw MediaBuildChangedException(message)
            }
        }
        if (validateWhileReading) {
            validatedKey = key
            validatedLength = servedLength
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val key = validatedKey
        if (key != null) {
            val cachedLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (cachedLength != C.LENGTH_UNSET.toLong() && cachedLength != validatedLength) {
                mediaBuildChanged = true
                validatedKey = null
                val message = "Media for '$key' changed length from $validatedLength to $cachedLength bytes while reading"
                throw MediaBuildChangedException(message)
            }
        }
        return upstream.read(buffer, offset, length)
    }

    // Requests and range headers still go to the real upstream. Report the canonical
    // requested URI to CacheDataSource so it removes, rather than stores, redirects.
    // CDN redirect URLs can contain credentials or short-lived signed query tokens.
    override fun getUri(): Uri? = requestUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        validatedKey = null
        requestUri = null
        upstream.close()
    }

    private fun servedDocumentSize(dataSpec: DataSpec): Long {
        val contentRange = responseHeader("Content-Range")
        if (contentRange != null) {
            return HttpUtil.getDocumentSize(contentRange)
        }
        val isWholeDocument = dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
        if (!isWholeDocument) {
            return C.LENGTH_UNSET.toLong()
        }
        return responseHeader("Content-Length")?.toLongOrNull() ?: C.LENGTH_UNSET.toLong()
    }

    private fun responseHeader(name: String): String? {
        return upstream.responseHeaders.entries
            .firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val cache: Cache,
        private val validateWhileReading: Boolean = true,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return PocketCastsCachedLengthValidatingDataSource(upstreamFactory.createDataSource(), cache, validateWhileReading)
        }
    }
}

@OptIn(UnstableApi::class)
internal class MediaBuildChangedException(message: String) : Cache.CacheException(message)

@OptIn(UnstableApi::class)
internal fun Cache.discardMixedBuild(key: String, error: Throwable) {
    if (generateSequence(error) { it.cause }.none { it is MediaBuildChangedException }) {
        return
    }
    val length = ContentMetadata.getContentLength(getContentMetadata(key))
    removeResource(key)
    if (length != C.LENGTH_UNSET.toLong()) {
        storeContentLength(key, length)
    }
}

@OptIn(UnstableApi::class)
private fun Cache.storeContentLength(key: String, length: Long) {
    val mutations = ContentMetadataMutations()
    ContentMetadataMutations.setContentLength(mutations, length)
    applyContentMetadataMutations(key, mutations)
}
