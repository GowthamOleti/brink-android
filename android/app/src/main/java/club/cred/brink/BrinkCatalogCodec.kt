package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject

/** One metadata header or one episode at a time. Legacy reads preserve their raw text verbatim. */
internal object BrinkCatalogCodec {
    fun header(show: Show): JSONObject = JSONObject().put("id", show.id).put("title", show.title)
        .put("publisher", show.publisher).put("category", show.category).put("description", show.description)
        .put("artwork", show.artwork).put("feedUrl", show.feedUrl).put("artworkUrl", show.artworkUrl)
        .apply {
            if (show.link.isNotBlank()) put("link", show.link)
            if (show.podroll.isNotEmpty()) put("podroll", JSONArray().apply { show.podroll.forEach { put(JSONObject().put("feedUrl", it.feedUrl).put("title", it.title)) } })
            if (show.publisherFeeds.isNotEmpty()) put("publisherFeeds", JSONArray().apply { show.publisherFeeds.forEach { put(JSONObject().put("feedUrl", it.feedUrl).put("title", it.title)) } })
            if (show.genres.isNotEmpty()) put("genres", JSONArray(show.genres))
            if (show.persons.isNotEmpty()) put("persons", BrinkFeedMetadata.personsJson(show.persons))
            if (show.funding.isNotEmpty()) put("funding", BrinkFeedMetadata.fundingJson(show.funding))
            show.explicit?.let { put("explicit", it) }
            if (show.language.isNotEmpty()) put("language", show.language)
        }

    fun episode(episode: Episode): JSONObject = JSONObject().put("id", episode.id).put("showId", episode.showId)
        .put("title", episode.title).put("showTitle", episode.showTitle).put("description", episode.description)
        .put("audio", episode.audio).put("duration", episode.durationSeconds).put("date", episode.date)
        .put("notesHtml", episode.notesHtml).put("artwork", episode.artwork).put("artworkUrl", episode.artworkUrl)
        .put("feedUrl", episode.feedUrl).put("guid", episode.guid).put("publishedAt", episode.publishedAt)
        .apply { episode.seasonNumber?.takeIf { it > 0 }?.let { put("seasonNumber", it) } }
        .apply { if (episode.mimeType.isNotEmpty()) put("mimeType", episode.mimeType) }
        .apply { episode.publisherHlsUrl?.let { put("publisherHlsUrl", it) } }
        .apply { episode.episodeNumber?.takeIf { it > 0 }?.let { put("episodeNumber", it) } }
        .apply { if (episode.episodeType.isNotEmpty()) put("episodeType", episode.episodeType) }
        .apply { if (episode.persons.isNotEmpty()) put("persons", BrinkFeedMetadata.personsJson(episode.persons)) }
        .apply { if (episode.location.isNotEmpty()) put("location", episode.location) }
        .put("link", episode.link).put("chaptersUrl", episode.chaptersUrl).put("transcripts", JSONArray(episode.transcriptUrls))
        .put("chapters", JSONArray().apply {
            episode.chapters.forEach { chapter ->
                put(JSONObject().put("start", chapter.startMs).put("title", chapter.title).put("url", chapter.url)
                    .put("artworkUrl", chapter.artworkUrl))
            }
        })

    fun show(header: JSONObject, episodes: List<Episode>): Show = Show(
        header.getString("id"), header.getString("title"), header.optString("publisher"), header.optString("category"),
        headerDescription(header.optString("description")), BrinkArtworkFallback.forShow(header.getString("id")), episodes,
        header.optString("feedUrl"), BrinkArtworkLinks.secure(header.optString("artworkUrl")), header.optString("link"),
        BrinkShowLinksPolicy.podroll(header.optJSONArray("podroll")), BrinkShowLinksPolicy.podroll(header.optJSONArray("publisherFeeds")),
        BrinkShowGenres.fromJson(header.optJSONArray("genres")),
        persons = BrinkFeedMetadata.persons(header.optJSONArray("persons")),
        funding = BrinkFeedMetadata.funding(header.optJSONArray("funding")),
        explicit = header.opt("explicit") as? Boolean,
        language = BrinkFeedMetadata.language(header.optString("language")))

    // Episode rows carry their own show identity, even in legacy backups.
    fun episode(row: JSONObject, detailsLoaded: Boolean = true): Episode {
        val transcripts = row.optJSONArray("transcripts")
        val chapters = if (detailsLoaded) row.optJSONArray("chapters") else null
        val description = row.optString("description")
        return Episode(row.getString("id"), row.getString("showId"), row.getString("title"), row.optString("showTitle"),
            if (detailsLoaded) description else previewText(description, row.optString("notesHtml")), row.getString("audio"), row.optLong("duration"), row.optString("date"),
            BrinkArtworkFallback.forShow(row.getString("showId")), BrinkArtworkLinks.secure(row.optString("artworkUrl")), row.optString("feedUrl"),
            row.optString("guid"), row.optLong("publishedAt"), transcripts?.let { list -> List(list.length(), list::getString) }.orEmpty(),
            chapters?.let { list -> List(list.length()) { index -> list.getJSONObject(index).let {
                Chapter(it.optLong("start"), it.optString("title"), it.optString("url"), BrinkArtworkLinks.secure(it.optString("artworkUrl")))
            } } }.orEmpty(), row.optString("link"), row.optString("chaptersUrl"),
                notesHtml = if (detailsLoaded) row.optString("notesHtml") else "", detailsLoaded = detailsLoaded,
                seasonNumber = (row.opt("seasonNumber") as? Number)?.let { value ->
                    value.toInt().takeIf { it > 0 && value.toDouble() == it.toDouble() }
                }, mimeType = BrinkMediaTypePolicy.normalize(row.optString("mimeType")),
                publisherHlsUrl = BrinkPublisherVideo.httpsUrl(row.optString("publisherHlsUrl")),
                episodeNumber = episodeNumber(row),
                episodeType = BrinkFeedMetadata.episodeType(row.optString("episodeType")),
                persons = if (detailsLoaded) BrinkFeedMetadata.persons(row.optJSONArray("persons")) else emptyList(),
                location = if (detailsLoaded) BrinkFeedMetadata.location(row.optString("location")) else "")
    }

    /** Small browse row: no rich notes or chapter payload. IDs and media URLs stay exact. */
    fun preview(raw: JSONObject): JSONObject = JSONObject().apply {
        // Whitelist browse fields: an unknown legacy rich-body field must not leak into previews.
        for (key in listOf("id", "showId", "title", "showTitle", "audio", "duration", "date", "artwork", "artworkUrl",
            "feedUrl", "guid", "publishedAt", "link", "chaptersUrl", "transcripts", "seasonNumber", "mimeType", "publisherHlsUrl",
            "episodeNumber", "episodeType")) {
            if (raw.has(key)) put(key, raw.get(key))
        }
        put("description", previewText(raw.optString("description"), raw.optString("notesHtml")))
        put("notesHtml", "")
        put("chapters", JSONArray())
    }
    /**
     * Headers saved by builds that decoded only five entities still hold "&nbsp;" or "&#8217;", and search and
     * Discover rows reuse a saved header's description, so a show page showed them as typed until its feed was
     * parsed again. Decoding on read fixes those headers without rewriting the catalog; text that is already clean
     * has no entities and comes back unchanged.
     */
    internal fun headerDescription(value: String): String =
        if ('&' !in value) value else BrinkFeedParser.decodeEntities(value).replace(collapsedSpace, " ").trim()
    private val collapsedSpace = Regex("[ \\t]{2,}")
    private fun previewText(description: String, notes: String): String {
        val value = description.ifBlank { BrinkFeedParser.clean(notes.take(8192)) }
        if (value.length <= 500) return value
        val end = if (Character.isHighSurrogate(value[499]) && Character.isLowSurrogate(value[500])) 499 else 500
        return value.substring(0, end)
    }
    fun uiEpisode(episode: Episode): Episode = if (!episode.detailsLoaded) episode else
        episode.copy(description = previewText(episode.description, episode.notesHtml), notesHtml = "", chapters = emptyList(), detailsLoaded = false,
            persons = emptyList(), location = "")
    internal fun episodeNumber(row: JSONObject): Int? = (row.opt("episodeNumber") as? Number)?.let { value ->
        value.toInt().takeIf { it > 0 && value.toDouble() == it.toDouble() }
    }
    fun uiShow(show: Show): Show = if (show.episodes.none { it.detailsLoaded }) show else
        show.copy(episodes = show.episodes.map(::uiEpisode))

    /** Explicit compatibility/export shape. Normal repository loading/saving must use structured rows. */
    fun legacyShow(show: Show): JSONObject = header(show).put("episodes", JSONArray().apply {
        show.episodes.forEach { put(episode(it)) }
    })
    fun legacyShow(json: JSONObject): Show {
        val entries = json.optJSONArray("episodes") ?: JSONArray()
        return show(json, List(entries.length()) { episode(entries.getJSONObject(it)) })
    }
}

/** Website/podroll links are publisher data: https only, bounded, never fetched until tapped. */
internal object BrinkShowLinksPolicy {
    const val MAX_PODROLL = 50
    fun web(raw: String): String = raw.trim().takeIf { it.length <= 4096 && it.startsWith("https://", true) }.orEmpty()
    fun podroll(rows: JSONArray?): List<BrinkPodrollItem> {
        if (rows == null) return emptyList()
        return (0 until minOf(rows.length(), MAX_PODROLL)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val url = row.optString("feedUrl").trim().let { if (it.startsWith("http://", true)) "https://" + it.substring(7) else it }
            web(url).takeIf { it.isNotEmpty() }?.let { BrinkPodrollItem(it, row.optString("title").trim().take(200)) }
        }.distinctBy { it.feedUrl }
    }

    /**
     * Chip labels for [picks]. Podroll entries usually carry only a feed URL, and these links are never fetched
     * until tapped, so a missing title falls back to a show already in the library at that feed, then to the
     * feed's host, numbered when several picks share it (otherwise six chips all read "feeds.buzzsprout.com").
     */
    fun labels(picks: List<BrinkPodrollItem>, known: List<Show>, numbered: (Int) -> String = { "Podcast $it" }): Map<String, String> {
        fun key(url: String) = url.trim().trimEnd('/').lowercase(java.util.Locale.ROOT).removePrefix("http://").removePrefix("https://")
        val titles = known.asSequence().filter { it.feedUrl.isNotBlank() && it.title.isNotBlank() }.associate { key(it.feedUrl) to it.title }
        val named = picks.associate { it.feedUrl to it.title.ifBlank { titles[key(it.feedUrl)].orEmpty() } }
        fun host(url: String) = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().lowercase(java.util.Locale.ROOT)
            .let { host -> listOf("www.", "feeds.", "feed.", "rss.").fold(host) { name, prefix -> name.removePrefix(prefix) } }
        val unnamed = picks.filter { named.getValue(it.feedUrl).isBlank() }.groupBy { host(it.feedUrl) }
        return picks.associate { pick ->
            pick.feedUrl to named.getValue(pick.feedUrl).ifBlank {
                val host = host(pick.feedUrl)
                val same = unnamed.getValue(host)
                when {
                    host.isBlank() -> numbered(same.indexOf(pick) + 1)
                    same.size == 1 -> host
                    else -> "$host ${same.indexOf(pick) + 1}"
                }
            }
        }
    }
}
