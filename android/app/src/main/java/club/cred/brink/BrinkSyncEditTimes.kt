package club.cred.brink

import org.json.JSONObject

/**
 * When each part of the library was last edited, carried in the Google sync document as `editedAt`. When two phones
 * changed the same thing before either synced, the newer edit wins instead of the phone that happened to sync last.
 * Times are per document field (likes, playlists, folders, a setting), not per item.
 */
internal class BrinkSyncEditTimes(private val local: JSONObject?, private val remote: JSONObject?) {
    /** True when the other phone's version of a field changed by both was edited later. Ties keep this phone's. */
    fun remoteNewer(path: String): Boolean {
        val field = fieldOf(path) ?: return false
        return time(remote, field) > time(local, field)
    }

    /**
     * Which phone edited [field] later, by that field's own time only: positive for the other phone, negative for this
     * one, zero for a tie or when either phone has no time for it.
     */
    fun compareStrict(field: String): Int {
        val mine = (local?.opt(field) as? Number)?.toLong() ?: return 0
        val theirs = (remote?.opt(field) as? Number)?.toLong() ?: return 0
        return theirs.compareTo(mine)
    }

    /** Each field's newest edit on either phone, published with the merged version. */
    fun merged(): JSONObject = JSONObject().apply {
        for (times in listOfNotNull(local, remote)) times.keys().forEach { field ->
            val at = (times.opt(field) as? Number)?.toLong() ?: return@forEach
            if (at > optLong(field, 0)) put(field, at)
        }
    }

    companion object {
        const val FIELD = "editedAt"
        const val ANY = "*"
        /** Up Next order and membership. */
        const val QUEUE = "queue"
        /** The current episode and its position. */
        const val PLAYHEAD = "playhead"
        val NONE = BrinkSyncEditTimes(null, null)

        /** brink-native preference keys stored under the same name in the sync document. */
        val nativeFields = setOf("liked", "followed", "bookmarks", "playlists", "haptics", "dynamicColor", "skipSilence",
            "volumeBoost", "speed", "librarySettings", "playbackSettings", "sleepSettings")

        fun of(local: JSONObject, remote: JSONObject) =
            BrinkSyncEditTimes(local.optJSONObject(FIELD), remote.optJSONObject(FIELD))

        private fun fieldOf(path: String): String? = when (val field = path.substringBefore('.')) {
            "", "audio" -> null
            "folder" -> "folders"
            else -> field
        }

        private fun time(times: JSONObject?, field: String): Long {
            times ?: return 0
            // Only a field's own time counts: versions from earlier builds may carry a catch-all "*" time that was
            // stamped by unrelated writes.
            return (times.opt(field) as? Number)?.toLong() ?: 0
        }
    }
}
