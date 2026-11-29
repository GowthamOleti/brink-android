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
)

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
        BrinkPlaylistLayout(sort, List(rows.length(), rows::getString).distinct())
    }.getOrElse { BrinkPlaylistLayout() }

    fun write(layout: BrinkPlaylistLayout) {
        val bytes = JSONObject().put("sort", layout.sort.name)
            .put("order", JSONArray(layout.order)).toString().toByteArray(Charsets.UTF_8)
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
