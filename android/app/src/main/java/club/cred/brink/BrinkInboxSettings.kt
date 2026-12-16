package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject

enum class BrinkInboxGrouping(val label: String) {
    Day("By day"), Show("By show"), Genre("By genre"), Flat("No grouping")
}

/** What the Home carousel shows (iPhone HomeCarouselSource). Never silently falls back to another source. */
enum class BrinkCarouselSource { NewEpisodes, UpNext, Starred }

enum class BrinkInboxSort(val label: String) {
    Newest("Newest"), Oldest("Oldest"), Shortest("Shortest"), Longest("Longest")
}

enum class BrinkInboxScope(val label: String) {
    All("All"), Today("Today"), Yesterday("Yesterday"), ThisWeek("This week"), Priority("Priority")
}

enum class BrinkInboxDailyLimit(val count: Int) {
    Unlimited(0), One(1), Two(2), Three(3), Five(5), Ten(10);

    companion object {
        internal fun decode(raw: Any): BrinkInboxDailyLimit = entries.firstOrNull {
            raw is Number && raw.toDouble() == it.count.toDouble()
        } ?: throw IllegalArgumentException("Invalid Inbox daily release limit")
    }
}

data class BrinkInboxSettings(
    val grouping: BrinkInboxGrouping = BrinkInboxGrouping.Day,
    val compact: Boolean = false,
    val windowDays: Int = 14,
    val contentFilters: Boolean = true,
    val hiddenScopes: Set<BrinkInboxScope> = setOf(BrinkInboxScope.Yesterday, BrinkInboxScope.ThisWeek),
    val hiddenShows: Set<String> = emptySet(),
    val sort: BrinkInboxSort = BrinkInboxSort.Newest,
    val showContinueListening: Boolean = true,
    val showFeaturedEpisodes: Boolean = true,
    /** iPhone 12-13 "Episodes per show": no limit by default. Older settings keep the value they stored. */
    val dailyReleaseLimit: BrinkInboxDailyLimit = BrinkInboxDailyLimit.Unlimited,
    val carouselSource: BrinkCarouselSource = BrinkCarouselSource.NewEpisodes,
    val carouselLimit: Int = 12,
    /** Simple mode: Home opens on Continue listening and the Inbox, without the carousel or extra cards. */
    val simpleMode: Boolean = false,
    val showExpectedReleases: Boolean = true,
    /** The pill the Inbox opens on when it has rows; All otherwise. */
    val defaultScope: BrinkInboxScope = BrinkInboxScope.All,
    /** A pill moved to the front of the strip ("Show first"). */
    val firstScope: BrinkInboxScope? = null,
) {
    /** The carousel is on only in the standard layout. */
    val carouselVisible: Boolean get() = showFeaturedEpisodes && !simpleMode
    val nextReleaseVisible: Boolean get() = showExpectedReleases && !simpleMode
    internal fun withScopeVisible(scope: BrinkInboxScope, visible: Boolean): BrinkInboxSettings {
        if (scope == BrinkInboxScope.All) return this
        if (visible) return copy(hiddenScopes = hiddenScopes - scope)
        return copy(hiddenScopes = hiddenScopes + scope,
            defaultScope = if (defaultScope == scope) BrinkInboxScope.All else defaultScope,
            firstScope = firstScope?.takeUnless { it == scope })
    }

    fun validated() = apply {
        require(windowDays in windows && BrinkInboxScope.All !in hiddenScopes) { "Invalid Inbox filters" }
        require(carouselLimit in carouselLimits) { "Invalid carousel size" }
        require(hiddenShows.size <= 150 && hiddenShows.sumOf { it.encodeToByteArray().size } <= 10_000 &&
            hiddenShows.all { it.isNotBlank() && it.length <= 512 }) { "Too many hidden shows" }
    }

    companion object {
        internal val windows = listOf(3, 7, 14)
        internal val carouselLimits = listOf(6, 9, 12)
    }
}

internal object BrinkInboxSettingsCodec {
    fun encode(settings: BrinkInboxSettings): JSONObject = JSONObject()
        .put("grouping", settings.grouping.name).put("compact", settings.compact)
        .put("windowDays", settings.windowDays).put("hidePlayed", true) // Older builds still read this preference.
        .put("contentFilters", settings.contentFilters).put("sort", settings.sort.name)
        .put("showContinueListening", settings.showContinueListening)
        .put("showFeaturedEpisodes", settings.showFeaturedEpisodes)
        .put("dailyReleaseLimit", settings.dailyReleaseLimit.count)
        .put("carouselSource", settings.carouselSource.name).put("carouselLimit", settings.carouselLimit)
        .put("simpleMode", settings.simpleMode).put("showExpectedReleases", settings.showExpectedReleases)
        .put("defaultScope", settings.defaultScope.name)
        .apply { settings.firstScope?.let { put("firstScope", it.name) } }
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
            contentFilters = json.optBoolean("contentFilters", defaults.contentFilters),
            hiddenScopes = strings("hiddenScopes", BrinkInboxScope.entries.size)?.map(BrinkInboxScope::valueOf)?.toSet()
                ?: defaults.hiddenScopes,
            hiddenShows = strings("hiddenShows", 150)?.toSet().orEmpty(),
            sort = BrinkInboxSort.valueOf(json.optString("sort", defaults.sort.name)),
            showContinueListening = json.optBoolean("showContinueListening", defaults.showContinueListening),
            showFeaturedEpisodes = json.optBoolean("showFeaturedEpisodes", defaults.showFeaturedEpisodes),
            // Settings saved before the default changed always stored their limit; a missing one predates the limit (3).
            dailyReleaseLimit = json.opt("dailyReleaseLimit")?.let(BrinkInboxDailyLimit::decode)
                ?: if (json.has("grouping")) BrinkInboxDailyLimit.Three else defaults.dailyReleaseLimit,
            // Newer builds' choices fall back to the default instead of failing a restore.
            carouselSource = BrinkCarouselSource.entries.firstOrNull { it.name == json.optString("carouselSource") } ?: defaults.carouselSource,
            carouselLimit = json.optInt("carouselLimit", defaults.carouselLimit).takeIf { it in BrinkInboxSettings.carouselLimits } ?: defaults.carouselLimit,
            simpleMode = json.optBoolean("simpleMode", defaults.simpleMode),
            showExpectedReleases = json.optBoolean("showExpectedReleases", defaults.showExpectedReleases),
            defaultScope = BrinkInboxScope.entries.firstOrNull { it.name == json.optString("defaultScope") } ?: defaults.defaultScope,
            firstScope = BrinkInboxScope.entries.firstOrNull { it.name == json.optString("firstScope") },
        ).validated()
    }
}

/** A message with Undo; [revert] runs only if the listener taps Undo before the message goes. Compared by identity. */
internal class BrinkUndo(@androidx.annotation.StringRes val message: Int, val epoch: Long, val revert: () -> Unit)

/** [queueAnchors]: episodes the archive took out of Up Next, each with the waiting episode it stood before (null: last). */
internal data class BrinkInboxArchiveReceipt(val ids: List<String>, val archivedAt: Long, val epoch: Long,
    val queueAnchors: Map<String, String?> = emptyMap())
