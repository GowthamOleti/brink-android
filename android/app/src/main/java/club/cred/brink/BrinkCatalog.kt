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
)

data class Episode(
    val id: String, val showId: String, val title: String, val showTitle: String,
    val description: String, val audio: String, val durationSeconds: Long,
    val date: String, val artwork: Int,
    val artworkUrl: String = "", val feedUrl: String = "", val guid: String = "",
    val publishedAt: Long = 0, val transcriptUrls: List<String> = emptyList(),
    val chapters: List<Chapter> = emptyList(), val link: String = "",
    val chaptersUrl: String = "", val notesHtml: String = "", val detailsLoaded: Boolean = true,
)

data class TranscriptCue(val startMs: Long, val endMs: Long, val text: String)
data class Chapter(val startMs: Long, val title: String, val url: String = "", val artworkUrl: String = "")

data class Playlist(val id: String, val name: String, val episodeIds: List<String> = emptyList())

data class Bookmark(val episodeId: String, val positionMs: Long, val note: String = "")

object BrinkCatalog {
    fun load(context: Context): List<Show> {
        val data = JSONArray(context.assets.open("catalog.json").bufferedReader().use { it.readText() })
        return List(data.length()) { index ->
            val show = data.getJSONObject(index)
            val id = show.getString("id")
            val artwork = when (id) {
                "masters" -> R.drawable.masters
                "dailybreak" -> R.drawable.dailybreak
                else -> R.drawable.vergecast
            }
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
