package club.cred.brink

import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

/** Device-local completion receipts. Neither a directory scan nor a file name can mint a receipt. */
internal object BrinkDownloadCopyStore {
    private const val PREFIX = "collections-v1/download-copies/"
    private const val HEADER = PREFIX + "header"
    private data class RootKey(val context: Context, val rawPath: String)
    // Platform roots can legitimately be aliases (/sdcard, or /var on the host). Resolve
    // the root once, never every audio file on every poll; keep context/path retention bounded.
    private val canonicalRoots = object : LinkedHashMap<RootKey, File>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<RootKey, File>?): Boolean = size > 16
    }
    private fun metadataRoot(context: Context): File? {
        val root = context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)?.absoluteFile ?: return null
        val key = RootKey(context.applicationContext, root.path)
        return try { synchronized(canonicalRoots) {
            canonicalRoots[key] ?: root.canonicalFile.also { canonicalRoots[key] = it }
        } } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
    }
    data class Copy(val episodeId: String, val downloadId: Long, val owner: String, val generation: String,
        val fileUri: String, val bytes: Long, val modifiedAt: Long)
    private data class Header(val owner: String, val generation: String)

    fun filename(id: String): String {
        require(id.isNotBlank() && id.length <= 4096) { "Invalid download episode ID" }
        return MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) } + ".audio"
    }
    fun expectedFile(context: Context, id: String): File? {
        val name = filename(id)
        return try { context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)?.canonicalFile?.let { File(it, name) } }
        catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
    }
    /** Reading must not create an installation identity or acquire another installation's files. */
    fun deviceOwner(context: Context): String? = context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE)
        .getString("installation", null)?.takeIf { it.isNotBlank() }

    fun evidence(context: Context, id: String, file: File? = expectedFile(context, id)): BrinkDownloadFileEvidence? {
        val expected = expectedFile(context, id) ?: return null
        val candidate = file ?: return null
        return try {
            if (candidate.absolutePath != expected.absolutePath || candidate.canonicalPath != expected.absolutePath) return null
            val attributes = Files.readAttributes(candidate.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            Files.newByteChannel(candidate.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { /* Verify readability without loading audio. */ }
            BrinkDownloadFileEvidence(Uri.fromFile(expected).toString(), candidate.canonicalPath, attributes.size(),
                attributes.lastModifiedTime().toMillis(), attributes.isRegularFile, attributes.isSymbolicLink)
                .takeIf { it.regular && !it.symlink && it.bytes > 0 }
        } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
    }

    /** Caller must first prove successful DownloadManager completion against fresh row evidence. */
    fun recordCompleted(context: Context, id: String, dmId: Long, expected: BrinkDownloadFileEvidence, owner: String): Copy? =
        BrinkStorage.transaction(context) {
            if (dmId <= 0 || owner != deviceOwner(context) || evidence(context, id) != expected) return@transaction null
            val old = header(context, owner)
            val copy = Copy(id, dmId, owner, old.generation, expected.fileUri, expected.bytes, expected.modifiedAt)
            val encoded = encode(copy)
            require(encoded.length <= 32 * 1024) { "Download receipt exceeds metadata limit" }
            BrinkStorage.write(context, key(id), encoded)
            BrinkStorage.write(context, HEADER, encodeHeader(old))
            copy
        }

    /** Ownership/path binding only. This does not prove that the file still exists or is complete. */
    fun metadata(context: Context, id: String, owner: String): Copy? = BrinkStorage.transaction(context) {
        if (owner != deviceOwner(context)) return@transaction null
        val rawHeader = BrinkStorage.read(context, HEADER) ?: return@transaction null
        require(rawHeader.length <= 16 * 1024) { "Invalid download receipt generation" }
        val head = JSONObject(rawHeader)
        if (head.getString("owner") != owner) return@transaction null
        val copy = BrinkStorage.read(context, key(id))?.let(::decode) ?: return@transaction null
        if (copy.episodeId != id || copy.owner != owner || copy.generation != head.getString("generation") ||
            copy.downloadId <= 0 || copy.bytes <= 0 || copy.modifiedAt < 0) return@transaction null
        // Only the bounded platform-root cache may resolve an alias. Never resolve/stat/open
        // the audio file here; exact lexical binding rejects traversal and sibling paths.
        val root = metadataRoot(context) ?: return@transaction null
        val expected = File(root, filename(id))
        copy.takeIf { it.fileUri == Uri.fromFile(expected).toString() }
    }

    /** Small, stable cache fence. Reads never mint a generation or write an installation owner. */
    fun sourceMarker(context: Context, owner: String): String = BrinkStorage.transaction(context) {
        val raw = BrinkStorage.read(context, HEADER)
        require(raw == null || raw.length <= 16 * 1024) { "Invalid download receipt generation" }
        JSONObject().put("requestedOwner", owner).put("deviceOwner", deviceOwner(context) ?: JSONObject.NULL)
            .put("header", raw ?: JSONObject.NULL).toString()
    }

    fun lookup(context: Context, id: String, owner: String): Copy? = BrinkStorage.transaction(context) {
        val copy = metadata(context, id, owner) ?: return@transaction null
        val file = evidence(context, id) ?: return@transaction null
        copy.takeIf { it.fileUri == file.fileUri && it.bytes == file.bytes && it.modifiedAt == file.modifiedAt }
    }
    /** Metadata only: cancellation/failed deletion must never erase the only file ownership receipt. */
    fun forget(context: Context, id: String, owner: String): Boolean = BrinkStorage.transaction(context) {
        if (owner != deviceOwner(context)) return@transaction false
        val head = header(context, owner)
        val copy = BrinkStorage.read(context, key(id))?.let(::decode) ?: return@transaction false
        if (copy.episodeId != id || copy.owner != owner || copy.generation != head.generation) return@transaction false
        BrinkStorage.removeCollectionRecord(context, key(id))
        true
    }
    /** Logical invalidation is O(1); old rows cannot pass the new generation/owner fence. */
    fun clearForOwnerChange(context: Context) = BrinkStorage.transaction(context) {
        BrinkStorage.write(context, HEADER, encodeHeader(Header(deviceOwner(context).orEmpty(), UUID.randomUUID().toString())))
    }
    /** Root must check durable and live playback protection before calling. Never removes a foreign file. */
    fun removeFile(context: Context, id: String, owner: String): Boolean = BrinkStorage.transaction(context) {
        if (owner != deviceOwner(context)) return@transaction false
        val file = expectedFile(context, id) ?: return@transaction false
        val head = header(context, owner)
        val raw = BrinkStorage.read(context, key(id))
        val copy = raw?.let(::decode)
        if (raw != null && (copy == null || copy.episodeId != id || copy.owner != owner ||
                copy.generation != head.generation || copy.downloadId <= 0 || copy.fileUri != Uri.fromFile(file).toString())) return@transaction false
        val missing = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            false
        } catch (_: java.nio.file.NoSuchFileException) { true }
        catch (_: java.io.IOException) { return@transaction false }
        catch (_: SecurityException) { return@transaction false }
        if (missing) {
            if (copy != null) forget(context, id, owner)
            return@transaction true
        }
        if (copy == null) return@transaction false
        val fresh = evidence(context, id) ?: return@transaction false
        if (copy.fileUri != fresh.fileUri || copy.bytes != fresh.bytes || copy.modifiedAt != fresh.modifiedAt) return@transaction false
        if (!file.delete()) return@transaction false
        forget(context, id, owner)
    }

    private fun key(id: String) = PREFIX + "copy/" + filename(id).removeSuffix(".audio")
    private fun header(context: Context, owner: String): Header {
        val raw = BrinkStorage.read(context, HEADER) ?: return Header(owner, UUID.randomUUID().toString())
        require(raw.length <= 16 * 1024) { "Invalid download receipt generation" }
        val value = JSONObject(raw)
        if (value.getString("owner") != owner) return Header(owner, UUID.randomUUID().toString())
        return Header(owner, value.getString("generation"))
    }
    private fun encodeHeader(value: Header): String = JSONObject().put("owner", value.owner).put("generation", value.generation).toString()
    private fun encode(value: Copy): String = JSONObject().put("id", value.episodeId).put("dmId", value.downloadId)
        .put("owner", value.owner).put("generation", value.generation).put("uri", value.fileUri)
        .put("bytes", value.bytes).put("modified", value.modifiedAt).toString()
    private fun decode(raw: String): Copy? = try {
        if (raw.length > 32 * 1024) null else JSONObject(raw).let {
            Copy(it.getString("id"), it.getLong("dmId"), it.getString("owner"), it.getString("generation"),
                it.getString("uri"), it.getLong("bytes"), it.getLong("modified"))
        }
    } catch (_: Exception) { null }
}
