package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import java.util.PriorityQueue

/** Smart collections persist rules, never a stale materialized episode list. */
data class BrinkSmartPlaylist(val id: String, val name: String, val rules: BrinkSmartRules = BrinkSmartRules()) {
    fun validated(): BrinkSmartPlaylist = apply {
        require(id.isNotBlank() && id.length <= 4096) { "Invalid smart playlist ID" }
        require(name.isNotBlank() && name.length <= 80) { "Smart playlist name must contain 1–80 characters" }
        rules.validated()
    }
}
enum class BrinkSmartStatus { Any, Unplayed, InProgress, Completed }
enum class BrinkSmartDownload { Any, Downloaded, NotDownloaded }
enum class BrinkSmartSort { Newest, Oldest, Shortest, Longest }
data class BrinkSmartRules(
    val showIds: Set<String> = emptySet(),
    val folderId: String? = null,
    val status: BrinkSmartStatus = BrinkSmartStatus.Any,
    val downloaded: BrinkSmartDownload = BrinkSmartDownload.Any,
    val likedOnly: Boolean = false,
    val minDurationSec: Int = 0,
    val maxDurationSec: Int? = null,
    val releasedWithinDays: Int? = null,
    val sort: BrinkSmartSort = BrinkSmartSort.Newest,
    val includeArchived: Boolean = false,
) {
    fun validated(): BrinkSmartRules = apply {
        require(showIds.size <= 10_000 && showIds.all { it.isNotBlank() && it.length <= 4096 }) { "Invalid smart playlist shows" }
        require(folderId == null || folderId.isNotBlank() && folderId.length <= 4096) { "Invalid smart playlist folder" }
        require(minDurationSec in 0..31_536_000) { "Invalid minimum duration" }
        require(maxDurationSec == null || maxDurationSec in minDurationSec..31_536_000) { "Invalid maximum duration" }
        require(releasedWithinDays == null || releasedWithinDays in setOf(1, 3, 7, 14, 31)) { "Invalid release window" }
    }
}

/** Small explicit codec shared by storage, portable backup validation and the editor. */
object BrinkSmartPlaylistCodec {
    fun encode(value: BrinkSmartPlaylist): JSONObject {
        value.validated()
        val rules = value.rules
        return JSONObject().put("id", value.id).put("name", value.name).put("rules", JSONObject()
            .put("showIds", JSONArray(rules.showIds.sorted())).put("folderId", rules.folderId ?: JSONObject.NULL)
            .put("status", rules.status.name).put("downloaded", rules.downloaded.name)
            .put("likedOnly", rules.likedOnly).put("minDurationSec", rules.minDurationSec)
            .put("maxDurationSec", rules.maxDurationSec ?: JSONObject.NULL)
            .put("releasedWithinDays", rules.releasedWithinDays ?: JSONObject.NULL).put("sort", rules.sort.name).put("includeArchived", rules.includeArchived))
    }
    fun decode(json: JSONObject): BrinkSmartPlaylist {
        fun text(obj: JSONObject, key: String): String {
            val value = obj.get(key); require(value is String) { "Invalid smart playlist $key" }; return value
        }
        fun number(obj: JSONObject, key: String, fallback: Int? = null): Int {
            if (!obj.has(key) && fallback != null) return fallback
            val value = obj.get(key)
            require(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toInt().toDouble()) { "Invalid smart playlist $key" }
            return value.toInt()
        }
        val raw = json.getJSONObject("rules")
        val ids = raw.optJSONArray("showIds") ?: if (raw.has("showIds")) error("Invalid smart playlist shows") else JSONArray()
        require(ids.length() <= 10_000)
        val shows = LinkedHashSet<String>()
        repeat(ids.length()) { val id = ids.get(it); require(id is String && shows.add(id)) { "Invalid or duplicate smart playlist show" } }
        require(!raw.has("likedOnly") || raw.get("likedOnly") is Boolean)
        require(!raw.has("includeArchived") || raw.get("includeArchived") is Boolean)
        return BrinkSmartPlaylist(text(json, "id"), text(json, "name"), BrinkSmartRules(
            showIds = shows,
            folderId = if (raw.isNull("folderId")) null else text(raw, "folderId"),
            status = if (raw.has("status")) BrinkSmartStatus.valueOf(text(raw, "status")) else BrinkSmartStatus.Any,
            downloaded = if (raw.has("downloaded")) BrinkSmartDownload.valueOf(text(raw, "downloaded")) else BrinkSmartDownload.Any,
            likedOnly = raw.optBoolean("likedOnly", false), minDurationSec = number(raw, "minDurationSec", 0),
            maxDurationSec = if (raw.isNull("maxDurationSec")) null else number(raw, "maxDurationSec"),
            releasedWithinDays = if (raw.isNull("releasedWithinDays")) null else number(raw, "releasedWithinDays"),
            sort = if (raw.has("sort")) BrinkSmartSort.valueOf(text(raw, "sort")) else BrinkSmartSort.Newest,
            includeArchived = raw.optBoolean("includeArchived", false),
        )).validated()
    }
    fun validateRefs(value: BrinkSmartPlaylist, knownShow: (String) -> Boolean, folders: Set<String>) {
        value.validated()
        require(value.rules.showIds.all(knownShow)) { "Smart playlist references an unknown show" }
        require(value.rules.folderId == null || value.rules.folderId in folders) { "Smart playlist references an unknown folder" }
    }
}

internal data class BrinkSmartPlaylistContext(
    val followed: Set<String>, val folders: List<BrinkFolder>, val completed: Set<String>,
    val inProgress: Set<String>, val downloaded: Set<String>, val liked: Set<String>, val nowMs: Long,
    val archived: Set<String> = emptySet(),
)
internal data class BrinkSmartPlaylistResult(val episodes: List<Episode>, val totalCount: Int) {
    val ids: List<String> = episodes.map { it.id }
}

/** A single pass over immutable catalog previews, retaining at most the requested top K.
 * Catalog episode identities are unique. No notes, full bodies, downloads or SQL are read here. */
internal object BrinkSmartPlaylistEngine {
    const val PAGE_SIZE = 50
    const val MAX_RESULTS = 1000
    fun evaluate(episodes: Sequence<Episode>, rules: BrinkSmartRules, context: BrinkSmartPlaylistContext,
        limit: Int = PAGE_SIZE, checkCancelled: () -> Unit = {}): BrinkSmartPlaylistResult {
        rules.validated()
        checkCancelled()
        val scope = club.cred.brink.thirdparty.PocketCastsSmartRules.scope(rules, context) ?: return BrinkSmartPlaylistResult(emptyList(), 0)
        if (scope.isEmpty()) return BrinkSmartPlaylistResult(emptyList(), 0)
        val count = limit.coerceIn(1, MAX_RESULTS)
        val comparator = comparator(rules.sort)
        val retained = PriorityQueue(count, comparator.reversed())
        var total = 0
        var inspected = 0
        episodes.forEach { episode ->
            if (inspected++ % 64 == 0) checkCancelled()
            if (club.cred.brink.thirdparty.PocketCastsSmartRules.matches(episode, rules, context, scope)) {
                if (total < Int.MAX_VALUE) total++
                if (retained.size < count) retained.add(episode)
                else if (comparator.compare(episode, retained.peek()) < 0) { retained.poll(); retained.add(episode) }
            }
        }
        checkCancelled()
        return BrinkSmartPlaylistResult(retained.toList().sortedWith(comparator), total)
    }
    private fun comparator(sort: BrinkSmartSort): Comparator<Episode> = Comparator { a, b ->
        val first = when (sort) {
            BrinkSmartSort.Newest, BrinkSmartSort.Oldest -> compareKnown(a.publishedAt, b.publishedAt,
                descending = sort == BrinkSmartSort.Newest)
            BrinkSmartSort.Shortest, BrinkSmartSort.Longest -> compareKnown(a.durationSeconds, b.durationSeconds,
                descending = sort == BrinkSmartSort.Longest)
        }
        if (first != 0) first else a.id.compareTo(b.id)
    }
    private fun compareKnown(a: Long, b: Long, descending: Boolean): Int = when {
        a <= 0 && b > 0 -> 1
        b <= 0 && a > 0 -> -1
        descending -> b.compareTo(a)
        else -> a.compareTo(b)
    }
}
