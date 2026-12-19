package club.cred.brink

import android.content.Context
import org.json.JSONArray
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class Show(
    val id: String, val title: String, val publisher: String, val category: String,
    val description: String, val artwork: Int, val episodes: List<Episode>,
    val feedUrl: String = "", val artworkUrl: String = "",
    /** Publisher website and podroll recommendations (feed-URL entries only). */
    val link: String = "", val podroll: List<BrinkPodrollItem> = emptyList(),
    val publisherFeeds: List<BrinkPodrollItem> = emptyList(),
    val genres: List<String> = emptyList(),
    /** Podcasting 2.0 hosts and guests (podcast:person), bounded by [BrinkFeedMetadata]. */
    val persons: List<BrinkPerson> = emptyList(),
    /** Creator support links (podcast:funding). */
    val funding: List<BrinkFunding> = emptyList(),
    /** itunes:explicit; null when the feed does not say. */
    val explicit: Boolean? = null,
    /** The channel's language tag, e.g. "en-us". */
    val language: String = "",
    /** Transient feed state only. Streams never enter the episode archive. */
    val liveBroadcasts: List<BrinkBroadcast> = emptyList(),
)

/** A host, guest or other credit from podcast:person. [href] and [image] are https or blank. */
data class BrinkPerson(val name: String, val role: String = "", val image: String = "", val href: String = "")

/** A creator support link from podcast:funding; [label] is the publisher's text, blank when absent. */
data class BrinkFunding(val url: String, val label: String = "")

internal object BrinkShowGenres {
    const val MAX_COUNT = 12
    const val MAX_LENGTH = 80

    fun label(raw: String): String? = raw.trim().takeIf {
        it.isNotEmpty() && it.length <= MAX_LENGTH && !it.equals("Podcast", true) && !it.equals("Podcasts", true)
    }

    fun fromJson(rows: JSONArray?): List<String> = (0 until minOf(rows?.length() ?: 0, MAX_COUNT * 2)).asSequence()
        .mapNotNull { (rows?.opt(it) as? String)?.let(::label) }
        .distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_COUNT).toList()
}

data class BrinkPodrollItem(val feedUrl: String, val title: String = "")

data class Episode(
    val id: String, val showId: String, val title: String, val showTitle: String,
    val description: String, val audio: String, val durationSeconds: Long,
    val date: String, val artwork: Int,
    val artworkUrl: String = "", val feedUrl: String = "", val guid: String = "",
    val publishedAt: Long = 0, val transcriptUrls: List<String> = emptyList(),
    val chapters: List<Chapter> = emptyList(), val link: String = "",
    val chaptersUrl: String = "", val notesHtml: String = "", val detailsLoaded: Boolean = true,
    val seasonNumber: Int? = null,
    val mimeType: String = "",
    val publisherHlsUrl: String? = null,
    /** itunes:episode. Kept in browse previews: the "Season and episode" sort and row labels need it. */
    val episodeNumber: Int? = null,
    /** itunes:episodeType: [BrinkFeedMetadata.TRAILER], [BrinkFeedMetadata.BONUS] or blank for a full episode. */
    val episodeType: String = "",
    /** Episode credits and recording place. Full episode records only, never browse previews. */
    val persons: List<BrinkPerson> = emptyList(),
    val location: String = "",
)

data class TranscriptCue(val startMs: Long, val endMs: Long, val text: String)
data class Chapter(val startMs: Long, val title: String, val url: String = "", val artworkUrl: String = "")

data class Playlist(val id: String, val name: String, val episodeIds: List<String> = emptyList())

/** [excerpt] is an optional transcript passage saved with the moment (Pocket Casts transcript bookmarks). */
/** [title] is the row headline once set (iPhone bookmark titles); [createdAt] is 0 for bookmarks saved before it was kept. */
data class Bookmark(val episodeId: String, val positionMs: Long, val note: String = "", val excerpt: String = "",
    val title: String = "", val createdAt: Long = 0, val clipSeconds: Int = 30) {
    internal fun toJson(): org.json.JSONObject = org.json.JSONObject().put("episode", episodeId).put("position", positionMs).put("note", note)
        .apply {
            if (excerpt.isNotEmpty()) put("excerpt", excerpt)
            if (title.isNotEmpty()) put("title", title)
            if (createdAt > 0) put("createdAt", createdAt)
            if (clipSeconds != 30) put("clipSeconds", clipSeconds)
        }
    internal companion object {
        const val TITLE_MAX = 200
        fun fromJson(row: org.json.JSONObject): Bookmark = Bookmark(row.getString("episode"), row.getLong("position"),
            row.optString("note"), row.optString("excerpt"), row.optString("title").take(TITLE_MAX),
            row.optLong("createdAt").coerceAtLeast(0), row.optInt("clipSeconds", 30).coerceIn(0, 300))
    }
}

object BrinkCatalog {
    fun load(context: Context): List<Show> {
        val data = JSONArray(context.assets.open("catalog.json").bufferedReader().use { it.readText() })
        return List(data.length()) { index ->
            val show = data.getJSONObject(index)
            val id = show.getString("id")
            val artwork = BrinkArtworkFallback.forShow(id)
            val title = show.getString("title")
            val entries = show.getJSONArray("episodes")
            Show(id, title, show.getString("publisher"), show.getString("category"),
                when (id) {
                    "masters" -> "How do great companies grow? Lessons in entrepreneurship, leadership, and building something that matters."
                    "dailybreak" -> "The not-so-serious side of the headlines from Newsweek, with your host Andrew Tallman."
                    else -> "The flagship podcast from The Verge. Technology, gadgets, and the stories shaping our future."
                }, artwork, List(entries.length()) { i ->
                    val entry = entries.getJSONObject(i)
                    val rawDate = entry.optString("date")
                    val date = runCatching {
                        ZonedDateTime.parse(rawDate, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH))
                    }.getOrDefault(rawDate.substringBefore("00:"))
                    Episode(entry.getString("id"), id, entry.getString("title"), title,
                        entry.optString("description").replace(Regex("<[^>]*>"), "").trim(),
                        entry.getString("audio"), durationSeconds(entry.optString("duration")), date, artwork, artworkUrl = show.optString("artwork"), feedUrl = show.optString("source"))
                }, feedUrl = show.optString("source"), artworkUrl = show.optString("artwork"))
        }
    }
}
