package club.cred.brink

import android.content.Context
import org.json.JSONArray

/** Local ordered IDs for reading a playlist after access lapses. Rules and synced data stay separate. */
internal class BrinkSmartPlaylistMembershipStore(
    private val app: Context,
    private val entitled: () -> Boolean = { BrinkPlusAccess.unlocked.value },
) {
    fun read(id: String): List<String>? {
        val raw = BrinkStorage.read(app, BrinkCollectionsStore.smartMembershipKey(id)) ?: return null
        return runCatching {
            val rows = JSONArray(raw)
            List(minOf(rows.length(), BrinkSmartPlaylistEngine.MAX_RESULTS)) { rows.getString(it) }
        }.getOrNull()
    }

    /** Older versions stored only rules. Materialize once from the local catalog when first read. */
    fun record(playlist: BrinkSmartPlaylist, ids: List<String>, epoch: Long, legacyRead: Boolean): List<String> =
        BrinkStorage.transaction(app) {
            val saved = read(playlist.id)
            if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring ||
                BrinkCollectionsStore(app).snapshot().smartPlaylists.none { it == playlist } ||
                (!entitled() && (!legacyRead || saved != null))) return@transaction saved.orEmpty()
            val bounded = ids.distinct().take(BrinkSmartPlaylistEngine.MAX_RESULTS)
            if (saved != bounded) BrinkStorage.write(app, BrinkCollectionsStore.smartMembershipKey(playlist.id), JSONArray(bounded).toString())
            bounded
        }
}
