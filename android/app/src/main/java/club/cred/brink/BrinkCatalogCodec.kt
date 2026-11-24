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
            if (show.fundingUrl.isNotBlank()) put("fundingUrl", show.fundingUrl)
            if (show.podroll.isNotEmpty()) put("podroll", JSONArray().apply { show.podroll.forEach { put(JSONObject().put("feedUrl", it.feedUrl).put("title", it.title)) } })
            if (show.publisherFeeds.isNotEmpty()) put("publisherFeeds", JSONArray().apply { show.publisherFeeds.forEach { put(JSONObject().put("feedUrl", it.feedUrl).put("title", it.title)) } })
        }

    fun episode(episode: Episode): JSONObject = JSONObject().put("id", episode.id).put("showId", episode.showId)
        .put("title", episode.title).put("showTitle", episode.showTitle).put("description", episode.description)
        .put("audio", episode.audio).put("duration", episode.durationSeconds).put("date", episode.date)
        .put("notesHtml", episode.notesHtml).put("artwork", episode.artwork).put("artworkUrl", episode.artworkUrl)
        .put("feedUrl", episode.feedUrl).put("guid", episode.guid).put("publishedAt", episode.publishedAt)
        .apply { episode.seasonNumber?.takeIf { it > 0 }?.let { put("seasonNumber", it) } }
        .apply { if (episode.mimeType.isNotEmpty()) put("mimeType", episode.mimeType) }
        .put("link", episode.link).put("chaptersUrl", episode.chaptersUrl).put("transcripts", JSONArray(episode.transcriptUrls))
        .put("chapters", JSONArray().apply {
            episode.chapters.forEach { chapter ->
                put(JSONObject().put("start", chapter.startMs).put("title", chapter.title).put("url", chapter.url)
                    .put("artworkUrl", chapter.artworkUrl))
            }
        })

    fun show(header: JSONObject, episodes: List<Episode>): Show = Show(
        header.getString("id"), header.getString("title"), header.optString("publisher"), header.optString("category"),
        header.optString("description"), BrinkArtworkFallback.forShow(header.getString("id")), episodes,
        header.optString("feedUrl"), header.optString("artworkUrl"), header.optString("link"), header.optString("fundingUrl"),
        BrinkShowLinksPolicy.podroll(header.optJSONArray("podroll")), BrinkShowLinksPolicy.podroll(header.optJSONArray("publisherFeeds")))

    @Suppress("UNUSED_PARAMETER") // Legacy episodes carry their own required showId/showTitle; never synthesize or rewrite IDs.
    fun episode(json: JSONObject, header: JSONObject, detailsLoaded: Boolean = true): Episode {
        val row = if (detailsLoaded) json else preview(json)
        val transcripts = row.optJSONArray("transcripts") ?: JSONArray()
        val chapters = row.optJSONArray("chapters") ?: JSONArray()
        return Episode(row.getString("id"), row.getString("showId"), row.getString("title"), row.optString("showTitle"),
            row.optString("description"), row.getString("audio"), row.optLong("duration"), row.optString("date"),
            BrinkArtworkFallback.forShow(row.getString("showId")), row.optString("artworkUrl"), row.optString("feedUrl"),
            row.optString("guid"), row.optLong("publishedAt"), List(transcripts.length()) { transcripts.getString(it) },
            List(chapters.length()) { index -> chapters.getJSONObject(index).let {
                Chapter(it.optLong("start"), it.optString("title"), it.optString("url"), it.optString("artworkUrl"))
            } }, row.optString("link"), row.optString("chaptersUrl"), notesHtml = row.optString("notesHtml"), detailsLoaded = detailsLoaded,
                seasonNumber = (row.opt("seasonNumber") as? Number)?.let { value ->
                    value.toInt().takeIf { it > 0 && value.toDouble() == it.toDouble() }
                }, mimeType = BrinkMediaTypePolicy.normalize(row.optString("mimeType")))
    }

    /** Small browse row: no rich notes or chapter payload. IDs and media URLs stay exact. */
    fun preview(raw: JSONObject): JSONObject = JSONObject().apply {
        // Whitelist browse fields: an unknown legacy rich-body field must not leak into previews.
        for (key in listOf("id", "showId", "title", "showTitle", "audio", "duration", "date", "artwork", "artworkUrl",
            "feedUrl", "guid", "publishedAt", "link", "chaptersUrl", "transcripts", "seasonNumber", "mimeType")) {
            if (raw.has(key)) put(key, raw.get(key))
        }
        put("description", previewText(raw.optString("description")))
        put("notesHtml", "")
        put("chapters", JSONArray())
    }
    private fun previewText(value: String): String {
        if (value.length <= 500) return value
        val end = if (Character.isHighSurrogate(value[499]) && Character.isLowSurrogate(value[500])) 499 else 500
        return value.substring(0, end)
    }
    fun uiEpisode(episode: Episode): Episode = if (!episode.detailsLoaded) episode else
        episode.copy(description = previewText(episode.description), notesHtml = "", chapters = emptyList(), detailsLoaded = false)
    fun uiShow(show: Show): Show = if (show.episodes.none { it.detailsLoaded }) show else
        show.copy(episodes = show.episodes.map(::uiEpisode))

    /** Explicit compatibility/export shape. Normal repository loading/saving must use structured rows. */
    fun legacyShow(show: Show): JSONObject = header(show).put("episodes", JSONArray().apply {
        show.episodes.forEach { put(episode(it)) }
    })
    fun legacyShow(json: JSONObject): Show {
        val entries = json.optJSONArray("episodes") ?: JSONArray()
        return show(json, List(entries.length()) { episode(entries.getJSONObject(it), json) })
    }
}

/** Website/funding/podroll links are publisher data: https only, bounded, never fetched until tapped. */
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
}
