package club.cred.brink

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.Writer
import java.net.URI
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One lightweight subscription header at a time; no episode bodies or whole-library backup. */
internal object BrinkOpmlExport {
    internal data class Subscription(val title: String, val feedUrl: String, val websiteUrl: String = "")
    private data class Snapshot(val epoch: Long, val revision: Long, val followed: Set<String>)
    private const val MAX_FEEDS = 10_000
    private const val MAX_FIELD_CHARS = 20_000
    private const val MAX_TOTAL_CHARS = 2 * 1024 * 1024

    /** Spool a consistent snapshot before touching a potentially slow document provider. */
    /** [includePrivate] false leaves out password-protected feeds and feed links that carry an access key (iPhone 12-12). */
    suspend fun export(context: Context, destination: Uri, includePrivate: Boolean = true): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val task = currentCoroutineContext()
        val file = File.createTempFile("brink-subscriptions-", ".opml", app.cacheDir)
        try {
            // Snapshot after pending writes, then leave the ordered worker immediately:
            // exporting many headers must not delay audio checkpoints or queue mutations.
            val snapshot = try {
                BrinkPersistenceExecutor.submit {
                    task.ensureActive()
                    val epoch = BrinkStorage.restoreEpoch()
                    val revision = BrinkStorage.playbackRevision().library
                    brinkCheck(!BrinkStorage.restoring, R.string.brink_ui2_opml_wait_for_restore)
                    val followed = BrinkStorage.preferences(app, "brink-native")
                        .getStringSet("followed", emptySet()).orEmpty().toSet()
                    brinkRequire(followed.size <= MAX_FEEDS, R.string.brink_ui2_opml_too_large)
                    brinkCheck(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                        revision == BrinkStorage.playbackRevision().library, R.string.brink_ui2_opml_library_changed)
                    Snapshot(epoch, revision, followed)
                }.get() // Only an IO thread waits for this short ordered barrier.
            } catch (failure: ExecutionException) { throw failure.cause ?: failure }
            fun checkSnapshot() {
                task.ensureActive()
                brinkCheck(!BrinkStorage.restoring && snapshot.epoch == BrinkStorage.restoreEpoch() &&
                    snapshot.revision == BrinkStorage.playbackRevision().library, R.string.brink_ui2_opml_library_changed)
            }
            val subscriptions = snapshot.followed.asSequence().filter { it != "local-files" }.sorted().map { id ->
                checkSnapshot()
                val header = BrinkCatalogStore.header(app, id)
                Subscription(header.optString("title"), header.optString("feedUrl"))
            }.filter { includePrivate || !private(app, it.feedUrl) }
            val count = file.bufferedWriter(Charsets.UTF_8).use { output ->
                write(output, subscriptions, checkActive = ::checkSnapshot)
            }.also { checkSnapshot() }
            task.ensureActive()
            app.contentResolver.openOutputStream(destination, "wt")?.use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        task.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: brinkFail(R.string.brink_ui2_opml_file_unopened)
            task.ensureActive()
            count
        } finally { file.delete() }
    }

    /** Pure streaming writer. Owns neither the Writer nor the subscription sequence. */
    internal fun write(output: Writer, subscriptions: Sequence<Subscription>, title: String = "Brink subscriptions", checkActive: () -> Unit = {}): Int {
        val seen = HashSet<String>()
        var characters = 0
        checkActive()
        require(title.isNotBlank() && title.length <= 200)
        output.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n<head><title>")
        attribute(output, title, checkActive)
        output.write("</title></head>\n<body>\n")
        subscriptions.forEach { subscription ->
            checkActive()
            val feed = subscription.feedUrl.trim()
            // Local files and malformed/missing publisher URLs are not portable subscriptions.
            if (feed.isBlank()) return@forEach
            brinkRequire(feed.length <= MAX_FIELD_CHARS, R.string.brink_ui2_opml_feed_too_long)
            brinkRequire(isWebUrl(feed), R.string.brink_ui2_opml_invalid_feed)
            if (!seen.add(feed)) return@forEach
            brinkRequire(seen.size <= MAX_FEEDS, R.string.brink_ui2_opml_too_large)
            val title = subscription.title.ifBlank { "Podcast" }
            brinkRequire(title.length <= MAX_FIELD_CHARS, R.string.brink_ui2_opml_title_too_long)
            val website = subscription.websiteUrl.trim().takeIf {
                it.isNotBlank() && it.length <= MAX_FIELD_CHARS && isWebUrl(it)
            }.orEmpty()
            characters += feed.length + title.length + website.length
            brinkRequire(characters <= MAX_TOTAL_CHARS, R.string.brink_ui2_opml_too_large)
            output.write("<outline type=\"rss\" text=\"")
            attribute(output, title, checkActive)
            output.write("\" title=\"")
            attribute(output, title, checkActive)
            output.write("\" xmlUrl=\"")
            attribute(output, feed, checkActive)
            if (website.isNotBlank()) {
                output.write("\" htmlUrl=\"")
                attribute(output, website, checkActive)
            }
            output.write("\"/>\n")
        }
        checkActive()
        output.write("</body>\n</opml>\n")
        output.flush()
        return seen.size
    }

    fun private(context: Context, feedUrl: String): Boolean =
        BrinkShowListLink.blocksSharing(feedUrl) { BrinkFeedCredentials.has(context, it) }

    private fun isWebUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    private fun attribute(output: Writer, value: String, checkActive: () -> Unit) {
        var index = 0
        while (index < value.length) {
            if (index % 256 == 0) checkActive()
            val char = value[index++]
            when (char) {
                '&' -> output.write("&amp;")
                '<' -> output.write("&lt;")
                '>' -> output.write("&gt;")
                '"' -> output.write("&quot;")
                '\'' -> output.write("&apos;")
                '\n' -> output.write("&#10;")
                '\r' -> output.write("&#13;")
                '\t' -> output.write("&#9;")
                else -> when {
                    Character.isHighSurrogate(char) && index < value.length && Character.isLowSurrogate(value[index]) -> {
                        output.write(char.code); output.write(value[index++].code)
                    }
                    Character.isSurrogate(char) || char.code < 0x20 || char == '\uFFFE' || char == '\uFFFF' -> output.write('\uFFFD'.code)
                    else -> output.write(char.code)
                }
            }
        }
    }
}
