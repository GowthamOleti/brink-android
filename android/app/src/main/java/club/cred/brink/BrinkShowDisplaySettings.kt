package club.cred.brink

import org.json.JSONObject

/** [Serial] is iPhone's "Season and Episode": season, then episode number, then date; unnumbered last. */
internal enum class BrinkShowEpisodeSort { Newest, Oldest, TitleAscending, TitleDescending, Shortest, Longest, Serial }
internal enum class BrinkShowEpisodeGrouping { None, Downloaded, Unplayed, Season, Liked }
internal data class BrinkShowDisplaySettings(
    val sort: BrinkShowEpisodeSort = BrinkShowEpisodeSort.Newest,
    val grouping: BrinkShowEpisodeGrouping = BrinkShowEpisodeGrouping.None,
)

/** Additive settings only. Device cursors and query membership never enter portable settings. */
internal object BrinkShowDisplaySettingsCodec {
    fun encode(value: BrinkShowDisplaySettings): JSONObject = JSONObject()
        .put("sort", value.sort.name).put("grouping", value.grouping.name)

    fun decode(json: JSONObject): BrinkShowDisplaySettings {
        fun text(key: String, fallback: String): String {
            if (!json.has(key)) return fallback
            return (json.get(key) as? String)?.takeIf { it.length <= 64 }
                ?: throw IllegalArgumentException("Invalid show display $key")
        }
        return BrinkShowDisplaySettings(
            BrinkShowEpisodeSort.valueOf(text("sort", BrinkShowEpisodeSort.Newest.name)),
            BrinkShowEpisodeGrouping.valueOf(text("grouping", BrinkShowEpisodeGrouping.None.name)),
        )
    }
}
