package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject

enum class BrinkInboxGrouping(val label: String) {
    Day("By day"), Show("By show"), Flat("No grouping")
}

enum class BrinkInboxSort(val label: String) {
    Newest("Newest"), Oldest("Oldest"), Shortest("Shortest"), Longest("Longest")
}

enum class BrinkInboxScope(val label: String) {
    All("All"), Today("Today"), Yesterday("Yesterday"), ThisWeek("This week"), Priority("Priority")
}

data class BrinkInboxSettings(
    val grouping: BrinkInboxGrouping = BrinkInboxGrouping.Day,
    val compact: Boolean = false,
    val windowDays: Int = 14,
    val hidePlayed: Boolean = false,
    val contentFilters: Boolean = true,
    val hiddenScopes: Set<BrinkInboxScope> = setOf(BrinkInboxScope.Yesterday, BrinkInboxScope.ThisWeek),
    val hiddenShows: Set<String> = emptySet(),
    val sort: BrinkInboxSort = BrinkInboxSort.Newest,
    val showContinueListening: Boolean = true,
    val showFeaturedEpisodes: Boolean = true,
) {
    fun validated() = apply {
        require(windowDays in windows && BrinkInboxScope.All !in hiddenScopes) { "Invalid Inbox filters" }
        require(hiddenShows.size <= 150 && hiddenShows.sumOf { it.encodeToByteArray().size } <= 10_000 &&
            hiddenShows.all { it.isNotBlank() && it.length <= 512 }) { "Too many hidden shows" }
    }

    companion object {
        internal val windows = listOf(3, 7, 14)
    }
}

internal object BrinkInboxSettingsCodec {
    fun encode(settings: BrinkInboxSettings): JSONObject = JSONObject()
        .put("grouping", settings.grouping.name).put("compact", settings.compact)
        .put("windowDays", settings.windowDays).put("hidePlayed", settings.hidePlayed)
        .put("contentFilters", settings.contentFilters).put("sort", settings.sort.name)
        .put("showContinueListening", settings.showContinueListening)
        .put("showFeaturedEpisodes", settings.showFeaturedEpisodes)
        .put("hiddenScopes", JSONArray(settings.hiddenScopes.map { it.name }.sorted()))
        .put("hiddenShows", JSONArray(settings.hiddenShows.sorted()))

    fun decode(json: JSONObject): BrinkInboxSettings {
        val defaults = BrinkInboxSettings()
        fun strings(key: String, limit: Int): List<String>? {
            if (!json.has(key)) return null
            val array = json.getJSONArray(key)
            require(array.length() <= limit) { "Too many Inbox entries" }
            return List(array.length()) { array.getString(it) }
        }
        return BrinkInboxSettings(
            grouping = BrinkInboxGrouping.valueOf(json.optString("grouping", defaults.grouping.name)),
            compact = json.optBoolean("compact", defaults.compact),
            windowDays = json.optInt("windowDays", defaults.windowDays),
            hidePlayed = json.optBoolean("hidePlayed", defaults.hidePlayed),
            contentFilters = json.optBoolean("contentFilters", defaults.contentFilters),
            hiddenScopes = strings("hiddenScopes", BrinkInboxScope.entries.size)?.map(BrinkInboxScope::valueOf)?.toSet()
                ?: defaults.hiddenScopes,
            hiddenShows = strings("hiddenShows", 150)?.toSet().orEmpty(),
            sort = BrinkInboxSort.valueOf(json.optString("sort", defaults.sort.name)),
            showContinueListening = json.optBoolean("showContinueListening", defaults.showContinueListening),
            showFeaturedEpisodes = json.optBoolean("showFeaturedEpisodes", defaults.showFeaturedEpisodes),
        ).validated()
    }
}

/** A message with Undo; [revert] runs only if the listener taps Undo before the message goes. Compared by identity. */
internal class BrinkUndo(@androidx.annotation.StringRes val message: Int, val epoch: Long, val revert: () -> Unit)

/** [queueAnchors]: episodes the archive took out of Up Next, each with the waiting episode it stood before (null: last). */
internal data class BrinkInboxArchiveReceipt(val ids: List<String>, val archivedAt: Long, val epoch: Long,
    val queueAnchors: Map<String, String?> = emptyMap())
