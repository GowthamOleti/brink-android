package club.cred.brink

import androidx.core.net.toUri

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
enum class BrinkSmartStatus { Any, Unfinished, Unplayed, InProgress, Completed }
enum class BrinkSmartDownload { Any, Downloaded, NotDownloaded }
enum class BrinkSmartSort { Newest, Oldest, Shortest, Longest, TitleAscending, TitleDescending }
/** Publisher-declared media types take precedence; older saved episodes use URL fallback. */
enum class BrinkSmartMediaType { Any, Audio, Video }
internal object BrinkMediaTypePolicy {
    private val videoExtensions = setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp")
    private val mediaType = Regex("(?:audio|video)/[a-z0-9!#$&^_.+\\-]+|application/ogg")
    // Every decoded catalog episode normalizes its type, and a library has only a handful of distinct values.
    private val normalized = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""
        normalized[raw]?.let { return it }
        return normalizeUncached(raw).also { if (raw.length <= 100 && normalized.size < 64) normalized[raw] = it }
    }
    private fun normalizeUncached(raw: String): String {
        val type = raw.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
        if (BrinkPublisherVideo.isHlsType(type)) return BrinkPublisherVideo.HLS_TYPE
        return type.takeIf { it.length <= 100 && mediaType.matches(it) }.orEmpty()
    }
    fun isVideo(episode: Episode): Boolean = when {
        episode.publisherHlsUrl != null || BrinkPublisherVideo.isHls(episode.audio, episode.mimeType) -> true
        episode.mimeType.startsWith("video/") -> true
        episode.mimeType.startsWith("audio/") || episode.mimeType == "application/ogg" -> false
        else -> episode.audio.toUri().lastPathSegment.orEmpty()
            .substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in videoExtensions
    }
}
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
    val mediaType: BrinkSmartMediaType = BrinkSmartMediaType.Any,
    val genres: Set<String> = emptySet(),
    val resultLimit: Int? = null,
    /** iPhone's third Liked state: leave liked episodes out. Never both this and [likedOnly]. */
    val excludeLiked: Boolean = false,
    /** iPhone "Playlist Length": the whole playlist's time budget in minutes; episodes that don't fit are skipped. */
    val playlistMinutes: Int? = null,
    /** iPhone "Show Limits" inside the Podcasts rule: only a show's newest N matching episodes. */
    val showLimits: Map<String, Int> = emptyMap(),
) {
    fun validated(): BrinkSmartRules = apply {
        require(!(likedOnly && excludeLiked)) { "Choose liked only or exclude liked" }
        require(playlistMinutes == null || playlistMinutes in MIN_PLAYLIST_MINUTES..MAX_PLAYLIST_MINUTES) { "Invalid playlist length" }
        require(showLimits.size <= 10_000 && showLimits.all { (id, limit) -> id.isNotBlank() && id.length <= 4096 && limit in showLimitChoices }) {
            "Invalid show limit"
        }
        require(showIds.size <= 10_000 && showIds.all { it.isNotBlank() && it.length <= 4096 }) { "Invalid smart playlist shows" }
        require(folderId == null || folderId.isNotBlank() && folderId.length <= 4096) { "Invalid smart playlist folder" }
        require(minDurationSec in 0..31_536_000) { "Invalid minimum duration" }
        require(maxDurationSec == null || maxDurationSec in minDurationSec..31_536_000) { "Invalid maximum duration" }
        require(releasedWithinDays == null || releasedWithinDays in releaseWindows) { "Invalid release window" }
        require(genres.size <= MAX_GENRES && genres.all { it.length <= BrinkShowGenres.MAX_LENGTH && BrinkShowGenres.label(it) != null }) {
            "Invalid playlist genres"
        }
        require(resultLimit == null || resultLimit in resultLimits) { "Invalid playlist episode limit" }
    }

    companion object {
        internal const val MAX_GENRES = 40
        internal val releaseWindows = listOf(1, 3, 7, 14, 30, 31, 90)
        internal val resultLimits = listOf(10, 25, 50, 100, 200)
        internal const val MIN_PLAYLIST_MINUTES = 30
        internal const val MAX_PLAYLIST_MINUTES = 24 * 60
        internal val playlistMinuteChoices = listOf(30, 45, 60, 90, 120, 180, 240)
        internal val showLimitChoices = listOf(1, 2, 5, 10)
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
            .put("releasedWithinDays", rules.releasedWithinDays ?: JSONObject.NULL).put("sort", rules.sort.name).put("includeArchived", rules.includeArchived)
            .apply {
                if (rules.mediaType != BrinkSmartMediaType.Any) put("mediaType", rules.mediaType.name)
                if (rules.genres.isNotEmpty()) put("genres", JSONArray(rules.genres.sorted()))
                rules.resultLimit?.let { put("resultLimit", it) }
                if (rules.excludeLiked) put("excludeLiked", true)
                rules.playlistMinutes?.let { put("playlistMinutes", it) }
                if (rules.showLimits.isNotEmpty()) put("showLimits", JSONObject().apply {
                    rules.showLimits.toSortedMap().forEach { (id, limit) -> put(id, limit) }
                })
            })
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
        require(!raw.has("excludeLiked") || raw.get("excludeLiked") is Boolean)
        val showLimits = LinkedHashMap<String, Int>()
        if (raw.has("showLimits")) {
            val entries = raw.getJSONObject("showLimits")
            require(entries.length() <= 10_000)
            entries.keys().forEach { id -> showLimits[id] = number(entries, id) }
        }
        val genres = LinkedHashSet<String>()
        if (raw.has("genres")) {
            val entries = raw.getJSONArray("genres")
            require(entries.length() <= BrinkSmartRules.MAX_GENRES)
            repeat(entries.length()) { index ->
                val genre = entries.get(index)
                require(genre is String && genres.add(genre)) { "Invalid or duplicate playlist genre" }
            }
        }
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
            mediaType = if (raw.has("mediaType")) BrinkSmartMediaType.valueOf(text(raw, "mediaType")) else BrinkSmartMediaType.Any,
            genres = genres, resultLimit = if (raw.isNull("resultLimit")) null else number(raw, "resultLimit"),
            excludeLiked = raw.optBoolean("excludeLiked", false),
            playlistMinutes = if (raw.isNull("playlistMinutes")) null else number(raw, "playlistMinutes"),
            showLimits = showLimits,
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
    val genresForShow: (String) -> Set<String> = { emptySet() },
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
        val scope = scope(rules, context)
        if (scope.isEmpty()) return BrinkSmartPlaylistResult(emptyList(), 0)
        val collector = Collector(rules, context, scope, limit)
        var inspected = 0
        episodes.forEach { episode ->
            if (inspected++ % 64 == 0) checkCancelled()
            collector.offer(episode)
        }
        checkCancelled()
        return collector.finish(limit)
    }

    /**
     * Keeps the top matches in playlist order, at most [limit], or [MAX_RESULTS] when a time budget needs the ranked
     * head. Shows with an iPhone show limit keep only their newest N matches (by release, as on iPhone); a playlist
     * length then fills the budget in playlist order, skipping episodes that don't fit or have no known length.
     */
    private class Collector(val rules: BrinkSmartRules, val context: BrinkSmartPlaylistContext, val scope: Set<String>, limit: Int) {
        val comparator = comparator(rules.sort)
        private val budgeted = rules.playlistMinutes != null
        private val count = if (budgeted) MAX_RESULTS else limit.coerceIn(1, rules.resultLimit ?: MAX_RESULTS)
        private val retained = PriorityQueue(count, comparator.reversed())
        private val perShow = HashMap<String, PriorityQueue<Episode>>()
        private var total = 0

        fun offer(episode: Episode) {
            if (!club.cred.brink.thirdparty.PocketCastsSmartRules.matches(episode, rules, context, scope)) return
            val cap = rules.showLimits[episode.showId]
            if (cap == null) { keep(episode); return }
            val newest = perShow.getOrPut(episode.showId) { PriorityQueue(cap + 1, OLDEST_FIRST) }
            newest.add(episode)
            if (newest.size > cap) newest.poll()
        }

        private fun keep(episode: Episode) {
            if (total < Int.MAX_VALUE) total++
            if (retained.size < count) retained.add(episode)
            else if (comparator.compare(episode, retained.peek()) < 0) { retained.poll(); retained.add(episode) }
        }

        fun finish(page: Int): BrinkSmartPlaylistResult {
            perShow.values.forEach { it.forEach(::keep) }
            perShow.clear()
            val ranked = retained.toList().sortedWith(comparator)
            val minutes = rules.playlistMinutes ?: return BrinkSmartPlaylistResult(ranked, minOf(total, rules.resultLimit ?: Int.MAX_VALUE))
            val fitted = fit(ranked, minutes * 60L, rules.resultLimit ?: Int.MAX_VALUE)
            return BrinkSmartPlaylistResult(fitted.take(page.coerceAtLeast(1)), fitted.size)
        }
    }

    /** iPhone HomeEpisodeFilter: spend the budget in playlist order; skip what doesn't fit so shorter ones fill the gap. */
    internal fun fit(ranked: List<Episode>, budgetSeconds: Long, countLimit: Int): List<Episode> {
        var remaining = budgetSeconds
        val result = ArrayList<Episode>()
        for (episode in ranked) {
            if (episode.durationSeconds <= 0 || episode.durationSeconds > remaining) continue
            result += episode
            remaining -= episode.durationSeconds
            if (remaining == 0L || result.size == countLimit) break
        }
        return result
    }

    /** Weakest first: the oldest release, then the larger id, so a show keeps its newest N in a stable order. */
    private val OLDEST_FIRST = compareBy<Episode> { it.publishedAt }.thenByDescending { it.id }
    /**
     * Playlist-grid covers: the first [limit] matches of every playlist in one pass over the previews, so each card
     * shows its own episodes instead of the same followed shows. Same retention bound as [evaluate], per playlist.
     */
    fun top(episodes: Sequence<Episode>, playlists: Map<String, BrinkSmartRules>, context: BrinkSmartPlaylistContext,
        limit: Int, checkCancelled: () -> Unit = {}): Map<String, List<Episode>> {
        checkCancelled()
        val slots = playlists.mapNotNull { (id, rules) ->
            val valid = runCatching { rules.validated() }.isSuccess
            val scope = if (valid) scope(rules, context) else emptySet()
            if (scope.isEmpty()) null else id to Collector(rules, context, scope, limit)
        }
        if (slots.isEmpty()) return emptyMap()
        var inspected = 0
        episodes.forEach { episode ->
            if (inspected++ % 64 == 0) checkCancelled()
            for ((_, slot) in slots) slot.offer(episode)
        }
        checkCancelled()
        return slots.associate { (id, slot) -> id to slot.finish(limit).episodes }
    }

    fun scope(rules: BrinkSmartRules, context: BrinkSmartPlaylistContext): Set<String> {
        val scope = club.cred.brink.thirdparty.PocketCastsSmartRules.scope(rules, context).orEmpty()
        if (rules.genres.isEmpty()) return scope
        val genres = rules.genres.mapTo(HashSet(), BrinkPlaylistGenres::key)
        return scope.filterTo(LinkedHashSet()) { id -> context.genresForShow(id).any(genres::contains) }
    }

    /** Recheck a candidate after a download probe without retaining or sorting another result page. */
    fun contains(episode: Episode, rules: BrinkSmartRules, context: BrinkSmartPlaylistContext,
        candidates: (Set<String>) -> Sequence<Episode>): Boolean {
        val scope = scope(rules, context)
        if (!club.cred.brink.thirdparty.PocketCastsSmartRules.matches(episode, rules, context, scope)) return false
        // Show limits and a time budget depend on the other matches: rank them as the playlist page does.
        if (rules.playlistMinutes != null || episode.showId in rules.showLimits || rules.showLimits.isNotEmpty() && rules.resultLimit != null)
            return evaluate(candidates(scope), rules, context, MAX_RESULTS).episodes.any { it.id == episode.id }
        val limit = rules.resultLimit ?: return true
        val sort = comparator(rules.sort)
        var ahead = 0
        for (candidate in candidates(scope)) {
            if (sort.compare(candidate, episode) < 0 &&
                club.cred.brink.thirdparty.PocketCastsSmartRules.matches(candidate, rules, context, scope) &&
                ++ahead == limit) return false
        }
        return true
    }

    internal fun comparator(sort: BrinkSmartSort): Comparator<Episode> = Comparator { a, b ->
        val first = when (sort) {
            BrinkSmartSort.Newest, BrinkSmartSort.Oldest -> compareKnown(a.publishedAt, b.publishedAt,
                descending = sort == BrinkSmartSort.Newest)
            BrinkSmartSort.Shortest, BrinkSmartSort.Longest -> compareKnown(a.durationSeconds, b.durationSeconds,
                descending = sort == BrinkSmartSort.Longest)
            BrinkSmartSort.TitleAscending -> a.title.compareTo(b.title, ignoreCase = true)
            BrinkSmartSort.TitleDescending -> b.title.compareTo(a.title, ignoreCase = true)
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

/** Show-settings membership editing for smart playlists, matching upstream filter checkboxes. */
internal enum class BrinkSmartPlaylistMembership(val included: Boolean) {
    AllShows(true), Selected(true), NotSelected(false), Folder(false);
    companion object {
        fun of(rules: BrinkSmartRules, showId: String): BrinkSmartPlaylistMembership = when {
            rules.folderId != null -> Folder
            rules.showIds.isEmpty() -> AllShows
            showId in rules.showIds -> Selected
            else -> NotSelected
        }
        /** Removing one show from "all shows" keeps every other followed show explicitly. */
        fun toggle(rules: BrinkSmartRules, showId: String, include: Boolean, followed: Set<String>): BrinkSmartRules {
            if (rules.folderId != null) return rules
            val selected = if (rules.showIds.isEmpty()) followed.filterNot { it == "local-files" }.toSet() else rules.showIds
            val updated = if (include) selected + showId else selected - showId
            // An empty explicit selection would mean "all shows"; keep this show excluded by leaving the rule untouched.
            return if (updated.isEmpty()) rules else rules.copy(showIds = updated)
        }
    }
}
