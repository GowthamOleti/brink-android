package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * iPhone BrinkSavedKnowledgeExport (schema 2): bookmarks as Markdown or JSON, bytes only. No account, network or
 * library write. Android keeps no knowledge metadata, so the excerpt is exported as captured text of unrecorded origin.
 */
internal object BrinkBookmarkExport {
    enum class Format(val extension: String, val mime: String) { Markdown("md", "text/markdown"), Json("json", "application/json") }

    data class Record(
        val bookmarkId: String, val episodeId: String, val episodeTitle: String, val showTitle: String,
        val audioUrl: String, val feedUrl: String?, val positionMs: Long, val title: String?, val savedText: String,
        val excerpt: String, val createdAt: Long, val publishedAt: Long?, val folder: String?,
    )

    const val PROVENANCE = "Captured text has explicit source and translation labels when recorded; personal notes are separate. " +
        "Legacy saved titles and text have unrecorded origins, so they are not verified quotations. " +
        "Episode summaries and transcript caches are not included."

    fun record(bookmark: Bookmark, episode: Episode?, folder: String?): Record = Record(
        bookmarkId = "${bookmark.episodeId}@${bookmark.positionMs}", episodeId = bookmark.episodeId,
        episodeTitle = episode?.title.orEmpty(), showTitle = episode?.showTitle.orEmpty(),
        audioUrl = episode?.audio.orEmpty(), feedUrl = episode?.feedUrl?.takeIf(String::isNotBlank),
        positionMs = bookmark.positionMs, title = bookmark.title.takeIf(String::isNotBlank), savedText = bookmark.note,
        excerpt = bookmark.excerpt, createdAt = bookmark.createdAt, publishedAt = episode?.publishedAt?.takeIf { it > 0 },
        folder = folder,
    )

    fun encode(records: List<Record>, format: Format, now: Long = System.currentTimeMillis()): String {
        require(records.isNotEmpty()) { "There are no bookmarks in this export. Change the filter or selection and try again." }
        require(records.all { it.positionMs >= 0 }) { "A saved bookmark has an invalid timestamp. Edit that bookmark before exporting." }
        val ordered = records.sortedWith(compareByDescending<Record> { it.createdAt }.thenBy { it.bookmarkId })
        return if (format == Format.Json) json(ordered, now) else markdown(ordered, now)
    }

    private fun iso(ms: Long): String = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(ms).let { it.minusNanos(it.nano.toLong()) })

    private fun seconds(ms: Long): Double = ms / 1000.0

    private fun json(records: List<Record>, now: Long): String {
        val rows = JSONArray()
        records.forEach { record ->
            // Keys in sorted order, as the iPhone's encoder writes them.
            val row = JSONObject()
            row.put("audioURL", record.audioUrl)
            row.put("bookmarkID", record.bookmarkId)
            record.title?.let { row.put("bookmarkTitle", it) }
            if (record.excerpt.isNotEmpty()) row.put("capturedText", record.excerpt)
            if (record.createdAt > 0) row.put("createdAt", iso(record.createdAt))
            row.put("episodeID", record.episodeId)
            record.publishedAt?.let { row.put("episodePublishedAt", iso(it)) }
            row.put("episodeTitle", record.episodeTitle)
            record.feedUrl?.let { row.put("feedURL", it) }
            record.folder?.let { row.put("folder", it) }
            row.put("savedText", record.savedText)
            row.put("showTitle", record.showTitle)
            row.put("textProvenance", "saved_text_origin_unrecorded")
            row.put("timestampSeconds", seconds(record.positionMs))
            rows.put(row)
        }
        val document = JSONObject().put("bookmarks", rows).put("exportedAt", iso(now)).put("provenanceNotice", PROVENANCE)
            .put("schemaVersion", 2).put("source", "Brink podcast bookmarks")
        return document.toString(2).replace("\\/", "/")
    }

    private fun markdown(records: List<Record>, now: Long): String = buildString {
        append("# Brink saved knowledge\n\nSchema version: 2\n\nExported: ").append(iso(now)).append("\n\n").append(PROVENANCE).append("\n\n")
        for (record in records) {
            val heading = record.title?.trim()?.takeIf(String::isNotEmpty) ?: record.episodeTitle
            append("## ").append(escaped(heading)).append("\n\n")
            append("- Bookmark ID: ").append(escaped(record.bookmarkId)).append("\n- Episode ID: ").append(escaped(record.episodeId)).append('\n')
            append("- Episode: ").append(escaped(record.episodeTitle)).append("\n- Show: ").append(escaped(record.showTitle)).append('\n')
            append("- Saved: ").append(if (record.createdAt > 0) iso(record.createdAt) else "unrecorded").append('\n')
            record.publishedAt?.let { append("- Published: ").append(iso(it)).append('\n') }
            val total = record.positionMs / 1000
            append("- Position: ").append(total / 3600).append(':').append(String.format(java.util.Locale.ROOT, "%02d:%02d", total % 3600 / 60, total % 60))
                .append(" (").append(seconds(record.positionMs)).append(" seconds)\n")
            append("- Audio: ").append(link(record.audioUrl)).append('\n')
            record.feedUrl?.let { append("- Show feed: ").append(link(it)).append('\n') }
            append("- Text provenance: ").append(escaped("saved_text_origin_unrecorded")).append("\n\n")
            append("### Saved text\n\n")
            append(if (record.savedText.isEmpty()) "No saved text.\n\n" else escaped(record.savedText) + "\n\n")
            if (record.excerpt.isNotEmpty()) append("### Captured text\n\nSource: transcript\n\n").append(escaped(record.excerpt)).append("\n\n")
            record.folder?.let { append("### Folder\n\n").append(escaped(it)).append("\n\n") }
        }
    }

    /** User and publisher text stays literal, including multiline HTML. */
    internal fun escaped(text: String): String {
        val safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val specials = "\\`*_{}[]()#+-.!|"
        val out = StringBuilder(safe.length + 16)
        for (char in safe) { if (char in specials) out.append('\\'); out.append(char) }
        return out.toString().replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\n\n")
    }

    private fun link(raw: String): String {
        val uri = runCatching { java.net.URI(raw) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || scheme !in setOf("http", "https") || uri.host == null) return escaped(raw)
        val destination = raw.replace("<", "%3C").replace(">", "%3E").replace("\\", "%5C").replace("\"", "%22")
        return "[Open](<$destination>)"
    }

    fun fileName(format: Format, now: Long = System.currentTimeMillis()): String =
        "brink-bookmarks-" + DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(java.time.ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(now)) + "." + format.extension
}
