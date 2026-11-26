package club.cred.brink

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** Retains only IDs, dates and offsets while a bounded publisher response is parsed. */
internal class BrinkFeedEpisodeSpool private constructor(private val file: File, private val data: RandomAccessFile) : Closeable {
    private data class Entry(val offset: Long, val publishedAt: Long)
    private val entries = LinkedHashMap<String, Entry>()
    val ids: Set<String> get() = entries.keys

    fun append(episode: Episode) {
        // Mirror the parser's first occurrence rule, before sorting by date.
        if (episode.id in entries) return
        val row = BrinkCatalogCodec.episode(episode).apply {
            // Blank repeated fields in place to keep the standard serialized field order.
            put("showId", "")
            put("showTitle", "")
            put("feedUrl", "")
        }
        val bytes = row.toString().toByteArray(Charsets.UTF_8)
        val offset = data.filePointer
        data.writeInt(bytes.size)
        data.write(bytes)
        entries[episode.id] = Entry(offset, episode.publishedAt)
    }

    fun episodeDates(): Sequence<Pair<String, Long>> = entries.asSequence().map { (id, entry) -> id to entry.publishedAt }

    fun read(id: String, header: Show): JSONObject {
        data.seek(entries.getValue(id).offset)
        val bytes = ByteArray(data.readInt())
        data.readFully(bytes)
        return JSONObject(bytes.toString(Charsets.UTF_8)).apply {
            put("showId", header.id)
            put("showTitle", header.title)
            put("feedUrl", header.feedUrl)
            if (getString("artworkUrl").isBlank()) put("artworkUrl", header.artworkUrl)
        }
    }

    override fun close() {
        try { data.close() } finally { file.delete() }
    }

    companion object {
        fun open(directory: File): BrinkFeedEpisodeSpool {
            val file = File.createTempFile("brink-feed-", ".rows", directory)
            try {
                val data = RandomAccessFile(file, "rw")
                // Android can unlink an open file. The OS reclaims it even if the process dies.
                file.delete()
                return BrinkFeedEpisodeSpool(file, data)
            } catch (failure: Exception) {
                file.delete()
                throw failure
            }
        }
    }
}
