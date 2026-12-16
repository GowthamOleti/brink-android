package club.cred.brink

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class PlaylistGridSort(val label: Int) {
    SavedOrder(R.string.brink_playlist_saved_order),
    Title(R.string.brink_ui_title_7e8cd2),
    MostEpisodes(R.string.brink_playlist_most_episodes),
    Manual(R.string.brink_playlist_manual_order),
}

internal data class BrinkPlaylistLayout(
    val sort: PlaylistGridSort = PlaylistGridSort.SavedOrder,
    val order: List<String> = emptyList(),
    /** Per-playlist page view choices by grid key ("manual:<id>", "smart:<id>"). Never rewrite a playlist's order. */
    val views: Map<String, BrinkPlaylistView> = emptyMap(),
) {
    fun view(key: String): BrinkPlaylistView = views[key] ?: BrinkPlaylistView()
    fun withView(key: String, value: BrinkPlaylistView): BrinkPlaylistLayout =
        copy(views = if (value == BrinkPlaylistView()) views - key else views + (key to value))
}

/** iPhone playlist "Sort By": a view-only order. [Playlist] is the saved (manual) or rule (smart) order. */
internal enum class BrinkPlaylistViewSort { Playlist, Newest, Oldest, Shortest, Longest, Title, Show }

/** How one playlist page shows its rows. [showArchived] is iPhone's per-playlist Show Archived (manual playlists). */
internal data class BrinkPlaylistView(val sort: BrinkPlaylistViewSort = BrinkPlaylistViewSort.Playlist, val showArchived: Boolean = false)

internal object BrinkPlaylistViewOrder {
    /** Orders a playlist's rows for display only; ties keep the playlist's own order. */
    fun sorted(rows: List<Episode>, sort: BrinkPlaylistViewSort, collator: java.text.Collator): List<Episode> {
        fun known(value: Long) = value > 0
        return when (sort) {
            BrinkPlaylistViewSort.Playlist -> rows
            BrinkPlaylistViewSort.Newest -> rows.sortedWith(compareBy<Episode> { !known(it.publishedAt) }.thenByDescending { it.publishedAt })
            BrinkPlaylistViewSort.Oldest -> rows.sortedWith(compareBy<Episode> { !known(it.publishedAt) }.thenBy { it.publishedAt })
            BrinkPlaylistViewSort.Shortest -> rows.sortedWith(compareBy<Episode> { !known(it.durationSeconds) }.thenBy { it.durationSeconds })
            BrinkPlaylistViewSort.Longest -> rows.sortedWith(compareBy<Episode> { !known(it.durationSeconds) }.thenByDescending { it.durationSeconds })
            BrinkPlaylistViewSort.Title -> rows.sortedWith { a, b -> collator.compare(a.title, b.title) }
            BrinkPlaylistViewSort.Show -> rows.sortedWith { a, b -> collator.compare(a.showTitle, b.showTitle).takeIf { it != 0 }
                ?: b.publishedAt.compareTo(a.publishedAt) }
        }
    }
}

internal object BrinkPlaylistOrder {
    /** New/restored entries lead in their incoming order; missing IDs don't occupy a slot. */
    fun ordered(ids: List<String>, stored: List<String>): List<String> {
        if (stored.isEmpty()) return ids
        val known = stored.toHashSet()
        val visible = ids.toHashSet()
        return ids.filterNot { it in known } + stored.filter { it in visible }.distinct()
    }

    fun move(ids: List<String>, source: String, target: String): List<String> {
        val from = ids.indexOf(source)
        val to = ids.indexOf(target)
        if (from < 0 || to < 0 || from == to) return ids
        return ids.toMutableList().apply { add(to, removeAt(from)) }
    }
}

/** A view preference, independent of playlist membership and library restores. */
internal class BrinkPlaylistLayoutStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "playlist-grid-layout.json"))

    fun read(): BrinkPlaylistLayout = runCatching {
        val document = JSONObject(file.readFully().toString(Charsets.UTF_8))
        val sort = PlaylistGridSort.valueOf(document.getString("sort"))
        val rows = document.getJSONArray("order")
        val views = document.optJSONObject("views")?.let { saved ->
            buildMap {
                saved.keys().asSequence().take(2_000).forEach { key ->
                    val row = saved.optJSONObject(key) ?: return@forEach
                    val viewSort = BrinkPlaylistViewSort.entries.firstOrNull { it.name == row.optString("sort") } ?: BrinkPlaylistViewSort.Playlist
                    put(key, BrinkPlaylistView(viewSort, row.optBoolean("showArchived", false)))
                }
            }
        }.orEmpty()
        BrinkPlaylistLayout(sort, List(rows.length(), rows::getString).distinct(), views)
    }.getOrElse { BrinkPlaylistLayout() }

    fun write(layout: BrinkPlaylistLayout) {
        val bytes = JSONObject().put("sort", layout.sort.name)
            .put("order", JSONArray(layout.order))
            .apply {
                if (layout.views.isNotEmpty()) put("views", JSONObject().apply {
                    layout.views.forEach { (key, view) -> put(key, JSONObject().put("sort", view.sort.name).put("showArchived", view.showArchived)) }
                })
            }.toString().toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }
}
