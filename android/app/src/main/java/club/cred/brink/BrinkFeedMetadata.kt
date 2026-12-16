package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Bounds and codecs for Podcasting 2.0 / iTunes metadata. Publisher data: https links only, short text, small lists. */
internal object BrinkFeedMetadata {
    const val TRAILER = "trailer"
    const val BONUS = "bonus"
    const val MAX_PERSONS = 8
    const val MAX_FUNDING = 4
    private const val MAX_NAME = 120
    private const val MAX_ROLE = 60
    private const val MAX_LABEL = 120
    private const val MAX_LOCATION = 160
    private const val MAX_URL = 2048

    fun https(raw: String): String {
        val value = raw.trim().let { if (it.startsWith("http://", true)) "https://" + it.substring(7) else it }
        return value.takeIf { it.length <= MAX_URL && it.startsWith("https://", true) && ' ' !in it }.orEmpty()
    }
    private fun text(raw: String, limit: Int): String =
        raw.trim().replace(Regex("\\s+"), " ").take(limit).dropLastWhile { Character.isHighSurrogate(it) }

    fun person(name: String, role: String, image: String, href: String): BrinkPerson? =
        text(name, MAX_NAME).takeIf { it.isNotEmpty() }?.let {
            BrinkPerson(it, text(role, MAX_ROLE).lowercase(Locale.ROOT), https(image), https(href))
        }
    fun funding(url: String, label: String): BrinkFunding? =
        https(url).takeIf { it.isNotEmpty() }?.let { BrinkFunding(it, text(label, MAX_LABEL)) }
    fun location(raw: String): String = text(raw, MAX_LOCATION)
    fun language(raw: String): String = raw.trim().takeIf { it.length <= 35 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }.orEmpty()
    fun episodeNumber(raw: String?): Int? = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 9 && it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it > 0 }
    fun episodeType(raw: String?): String = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        TRAILER -> TRAILER
        BONUS -> BONUS
        else -> ""
    }
    fun explicit(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "true", "yes", "explicit" -> true
        "false", "no", "clean" -> false
        else -> null
    }

    fun persons(rows: JSONArray?): List<BrinkPerson> {
        if (rows == null) return emptyList()
        return (0 until minOf(rows.length(), MAX_PERSONS * 2)).mapNotNull { index ->
            rows.optJSONObject(index)?.let { person(it.optString("name"), it.optString("role"), it.optString("image"), it.optString("href")) }
        }.distinctBy { it.name.lowercase(Locale.ROOT) to it.role }.take(MAX_PERSONS)
    }
    fun personsJson(persons: List<BrinkPerson>): JSONArray = JSONArray().apply {
        persons.take(MAX_PERSONS).forEach { person ->
            put(JSONObject().put("name", person.name).apply {
                if (person.role.isNotEmpty()) put("role", person.role)
                if (person.image.isNotEmpty()) put("image", person.image)
                if (person.href.isNotEmpty()) put("href", person.href)
            })
        }
    }
    fun funding(rows: JSONArray?): List<BrinkFunding> {
        if (rows == null) return emptyList()
        return (0 until minOf(rows.length(), MAX_FUNDING * 2)).mapNotNull { index ->
            rows.optJSONObject(index)?.let { funding(it.optString("url"), it.optString("label")) }
        }.distinctBy { it.url }.take(MAX_FUNDING)
    }
    fun fundingJson(funding: List<BrinkFunding>): JSONArray = JSONArray().apply {
        funding.take(MAX_FUNDING).forEach { put(JSONObject().put("url", it.url).apply { if (it.label.isNotEmpty()) put("label", it.label) }) }
    }

    /** Hosts first, then guests, then everyone else: the order the show and episode pages read them in. */
    fun ordered(persons: List<BrinkPerson>): List<BrinkPerson> = persons.sortedBy {
        when (it.role) { "", "host" -> 0; "co-host" -> 1; "guest" -> 2; else -> 3 }
    }
}

/** iPhone PodcastTrailer.preferred: the newest trailer, else nothing. Works on browse previews. */
internal object BrinkShowTrailer {
    fun preferred(episodes: List<Episode>): Episode? =
        episodes.filter { it.episodeType == BrinkFeedMetadata.TRAILER }.maxByOrNull { it.publishedAt }
}

/** "S2 E14", "S2" or "E14"; null when the feed numbers neither. */
internal fun brinkSeasonEpisodeLabel(season: Int?, episode: Int?): String? = when {
    season != null && season > 0 && episode != null && episode > 0 -> "S$season E$episode"
    season != null && season > 0 -> "S$season"
    episode != null && episode > 0 -> "E$episode"
    else -> null
}
