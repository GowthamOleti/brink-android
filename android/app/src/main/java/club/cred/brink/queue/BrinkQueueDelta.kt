package club.cred.brink

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Apply the authenticated change log in cursor order, including our own echoes. A move
 * cannot restore a removed item. An offline clear removes only items its author saw.
 */
internal object BrinkQueueDelta {
    const val KIND = "brink-queue-edit-v1"
    private val digest = Regex("[a-f0-9]{64}")
    fun key(audio: String): String = MessageDigest.getInstance("SHA-256")
        .digest(audio.substringBefore('#').toByteArray()).joinToString("") { "%02x".format(it) }

    fun edit(id: String, after: String, episode: JSONObject? = null): JSONObject =
        JSONObject().put("kind", KIND).put("key", id).put("after", after).put("episode", episode)

    fun read(row: JSONObject): JSONObject? {
        if (row.optString("entityType") != "queue" || row.optString("operation") != "upsert") return null
        val payload = row.optJSONObject("payload") ?: return null
        val id = payload.optString("key")
        val after = payload.optString("after")
        if (payload.optString("kind") != KIND || !digest.matches(id) || row.optString("entityID") != "item:$id" ||
            after == id || (after !in setOf("first", "last", "remove") && !digest.matches(after))) return null
        payload.optJSONObject("episode")?.let {
            val audio = it.optString("audioURL")
            if (audio.length !in 1..4096 || key(audio) != id || !BrinkLinkedPrivacy.canShareMedia(audio) ||
                !BrinkLinkedPrivacy.canShareFeed(it.optString("feedURL"))) return null
        }
        return payload
    }

    fun apply(order: MutableList<String>, change: JSONObject) {
        val id = change.getString("key")
        val after = change.getString("after")
        val existed = order.remove(id)
        if (after == "remove" || (!existed && !change.has("episode"))) return
        val index = when (after) {
            "first" -> 0
            "last" -> order.size
            else -> order.indexOf(after).takeIf { it >= 0 }?.plus(1) ?: order.size
        }
        order.add(index, id)
    }

    // Keep metadata out of moves and deletions. A new device seeds its queue by appending.
    fun diff(before: List<String>, next: List<String>, emit: (String, String, Boolean) -> Unit) {
        if (before == next) return
        val keep = next.toHashSet()
        val work = before.filterTo(ArrayList()) { id ->
            (id in keep).also { if (!it) emit(id, "remove", false) }
        }
        val existing = work.toHashSet()
        next.forEachIndexed { index, id ->
            if (work.getOrNull(index) == id) return@forEachIndexed
            val add = id !in existing
            if (!add) work.remove(id)
            val after = when {
                index == work.size -> "last"
                index == 0 -> "first"
                else -> next[index - 1]
            }
            work.add(index, id)
            emit(id, after, add)
        }
    }
}
