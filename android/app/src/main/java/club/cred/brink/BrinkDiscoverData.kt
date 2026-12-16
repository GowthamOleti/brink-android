package club.cred.brink

import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.sqrt

/** One Discover rail Brink loads for itself: rows, or why there are none yet. */
internal data class BrinkDiscoverRail<T>(val rows: List<T>, val loading: Boolean = false, val failed: Boolean = false)

/** A topic rail from Brink's edge (`/v1/topic-show-discovery`), as on iPhone's Discover. */
internal data class BrinkTopicRail(val id: String, val title: String, val subtitle: String, val shows: List<Show>)

/**
 * A curated publisher shown in Discover's Networks row, matched by its iTunes artist names (iPhone
 * `PodcastNetworkCatalog`): multi-word aliases match inside the artist, single-word aliases must match exactly.
 */
internal data class BrinkPodcastNetwork(val id: String, val name: String, val searchTerm: String, val aliases: List<String>,
    @StringRes val tagline: Int, val pinnedCollectionId: Long? = null) {
    fun matches(artist: String): Boolean = matchesNormalized(normalize(artist))
    fun matchesNormalized(author: String): Boolean = author.isNotEmpty() && aliases.any { alias ->
        if (' ' in alias) author.contains(alias) else author == alias
    }
    companion object {
        fun normalize(raw: String) = raw.lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
    }
}

internal object BrinkPodcastNetworks {
    val all = listOf(
        BrinkPodcastNetwork("npr", "NPR", "NPR", listOf("npr"), R.string.brink_p15_network_npr, 290783428),
        BrinkPodcastNetwork("wondery", "Wondery", "Wondery", listOf("wondery"), R.string.brink_p15_network_wondery, 1546027998),
        BrinkPodcastNetwork("vox-media", "Vox Media", "Vox Media Podcast Network", listOf("vox media"), R.string.brink_p15_network_vox, 1799868725),
        BrinkPodcastNetwork("pushkin", "Pushkin Industries", "Pushkin Industries", listOf("pushkin industries", "pushkin"), R.string.brink_p15_network_pushkin),
        BrinkPodcastNetwork("ted", "TED", "TED", listOf("ted", "ted conferences", "ted conferences llc", "ted audio collective"), R.string.brink_p15_network_ted),
        BrinkPodcastNetwork("iheart", "iHeartPodcasts", "iHeartPodcasts", listOf("iheartpodcasts", "iheartradio", "iheart podcasts", "iheart"), R.string.brink_p15_network_iheart),
    )

    fun network(id: String?): BrinkPodcastNetwork? = all.firstOrNull { it.id == id }

    /** Networks with a show in [shows], in catalogue order, with their counts: the Search Shows filter's pills. */
    fun facets(shows: List<Show>): List<Pair<BrinkPodcastNetwork, Int>> {
        if (shows.isEmpty()) return emptyList()
        val counts = HashMap<String, Int>()
        for (show in shows) {
            val author = BrinkPodcastNetwork.normalize(show.publisher)
            if (author.isEmpty()) continue
            for (network in all) if (network.matchesNormalized(author)) counts[network.id] = (counts[network.id] ?: 0) + 1
        }
        return all.mapNotNull { network -> counts[network.id]?.let { network to it } }
    }

    /** [shows] narrowed to one network, order kept. A null or unknown id is "All networks". */
    fun filter(shows: List<Show>, networkId: String?): List<Show> {
        val network = network(networkId) ?: return shows
        return shows.filter { network.matches(it.publisher) }
    }

    /** The network's shows from a directory search, alias-filtered, pinned hero first (iPhone `fetchPodcastsForNetwork`). */
    fun shelf(network: BrinkPodcastNetwork, results: List<Pair<Long, Show>>, limit: Int = SHELF_LIMIT): List<Show> {
        val seen = HashSet<Long>()
        val picked = ArrayList<Pair<Long, Show>>()
        for ((id, show) in results) {
            if (!network.matches(show.publisher)) continue
            if (id > 0 && !seen.add(id)) continue
            picked += id to show
            if (picked.size >= limit) break
        }
        val pinned = network.pinnedCollectionId?.let { id -> picked.indexOfFirst { it.first == id } } ?: -1
        if (pinned > 0) picked.add(0, picked.removeAt(pinned))
        return picked.map { it.second }
    }

    const val SHELF_LIMIT = 18
}

/**
 * Discover rails that iPhone loads for itself: trending episodes (Brink's own score over Apple's chart, as
 * `RegionTrendingEpisodesService`), publisher networks, topic rails and Editor's Choice. Each result is held in a
 * small, bounded in-memory cache with iPhone's refresh intervals; rows are directory headers, never feeds.
 */
internal object BrinkDiscoverData {
    private const val EDGE = "https://brink-recent-releases.oletigowtham8803.workers.dev"
    private const val EDITORS_CHOICE = "https://trybrink.app/api/editors-choice"
    private const val TRENDING_TTL = 30 * 60_000L
    private const val TOPICS_TTL = 15 * 60_000L
    private const val NETWORKS_TTL = 60 * 60_000L
    private const val EDITORS_TTL = 15 * 60_000L
    const val TRENDING_SEEDS = 12
    const val TRENDING_SEEDS_CONSTRAINED = 6
    const val TRENDING_RESULTS = 10
    const val TRENDING_MAX_DAYS = 21
    private const val MAX_KEYS = 6

    val trending = mutableStateMapOf<String, BrinkDiscoverRail<BrinkRemoteEpisode>>()
    val networks = mutableStateMapOf<String, BrinkDiscoverRail<Pair<BrinkPodcastNetwork, List<Show>>>>()
    val topics = mutableStateMapOf<String, BrinkDiscoverRail<BrinkTopicRail>>()
    val editorsChoice = mutableStateMapOf<String, BrinkDiscoverRail<Show>>()
    private val loadedAt = HashMap<String, Long>()
    private val requests = Semaphore(3)

    fun trendingKey(region: String, genre: Int?) = "$region:${genre ?: "all"}"

    private fun fresh(key: String, ttl: Long) = loadedAt[key]?.let { System.currentTimeMillis() - it < ttl } == true

    private fun <T> trim(map: MutableMap<String, T>) {
        while (map.size > MAX_KEYS) {
            val oldest = map.keys.minByOrNull { loadedAt[it] ?: 0L } ?: return
            map.remove(oldest); loadedAt.remove(oldest)
        }
    }

    /** Called on the main thread; network and parsing run on IO. A failed refresh keeps the rows it had. */
    private suspend fun <T> load(map: MutableMap<String, BrinkDiscoverRail<T>>, key: String, ttl: Long, force: Boolean,
        fetch: suspend () -> List<T>) {
        val previous = map[key]
        if (!force && previous != null && !previous.loading && fresh(key, ttl)) return
        map[key] = BrinkDiscoverRail(previous?.rows.orEmpty(), loading = true)
        val rows = try { withContext(Dispatchers.IO) { fetch() } }
            catch (cancelled: CancellationException) { map[key] = BrinkDiscoverRail(previous?.rows.orEmpty()); throw cancelled }
            catch (_: Exception) { null }
        if (rows.isNullOrEmpty()) {
            map[key] = BrinkDiscoverRail(previous?.rows.orEmpty(), failed = rows == null && previous?.rows.isNullOrEmpty())
            if (rows != null) loadedAt["$key"] = System.currentTimeMillis()
        } else {
            map[key] = BrinkDiscoverRail(rows)
            loadedAt[key] = System.currentTimeMillis()
        }
        trim(map)
    }

    // region Trending episodes

    /**
     * Each chart show's newest episode from Apple's episode index, scored `1/√rank × (1 − days/21)`: rank dominates
     * with diminishing returns, and a fresh episode from #25 can outrank a two-week-old one from #1. Older than 21
     * days is left out. iPhone also reads a missing show's feed; Brink skips that so the rail never downloads feeds.
     */
    suspend fun loadTrending(region: String, genre: Int?, chart: List<BrinkRankedShow>, constrained: Boolean, force: Boolean = false) {
        if (chart.isEmpty()) return
        load(trending, trendingKey(region, genre), TRENDING_TTL, force) {
            trendingEpisodes(chart, constrained, System.currentTimeMillis()) { seed ->
                val id = seed.id.removePrefix("itunes-").toLongOrNull() ?: return@trendingEpisodes null
                requests.withPermit { latestEpisodes(id, seed, region).maxByOrNull { it.publishedAt } }
            }
        }
    }

    internal suspend fun trendingEpisodes(chart: List<BrinkRankedShow>, constrained: Boolean, now: Long,
        newest: suspend (Show) -> BrinkRemoteEpisode?): List<BrinkRemoteEpisode> {
        val batchSize = if (constrained) TRENDING_SEEDS_CONSTRAINED else TRENDING_SEEDS
        val seeds = chart.sortedBy { it.rank }.distinctBy { it.show.id }.take(batchSize * 2)
        val collected = mutableListOf<Pair<Int, BrinkRemoteEpisode>>()
        var ranked = emptyList<BrinkRemoteEpisode>()
        // Only look past the first batch for missing slots. Keep the same concurrency cap on both passes.
        for (batch in seeds.chunked(batchSize)) {
            val results = coroutineScope {
                batch.map { seed ->
                    async {
                        try { seed.rank to newest(seed.show) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }.awaitAll().filterNotNull()
            }
            // An outage should keep cached episodes and allow a retry, not cache an empty list.
            if (results.isEmpty()) {
                if (ranked.isEmpty()) error("Trending episode lookups failed")
                break
            }
            results.forEach { (rank, row) -> if (row != null) collected.add(rank to row) }
            ranked = score(collected, now)
            if (ranked.size >= TRENDING_RESULTS) break
        }
        return ranked
    }

    internal fun score(collected: List<Pair<Int, BrinkRemoteEpisode>>, now: Long): List<BrinkRemoteEpisode> {
        val cutoff = now - TRENDING_MAX_DAYS * 86_400_000L
        val seen = HashSet<String>()
        return collected.sortedBy { it.first }.mapNotNull { (rank, episode) ->
            if (episode.publishedAt < cutoff || episode.audio.isBlank() && episode.guid.isBlank()) return@mapNotNull null
            if (!seen.add(episode.audio.ifBlank { episode.feedUrl + "|" + episode.guid }.lowercase(Locale.ROOT))) return@mapNotNull null
            val days = maxOf(0.0, (now - episode.publishedAt) / 86_400_000.0)
            val score = (1.0 / sqrt(rank.toDouble())) * maxOf(0.0, 1.0 - days / TRENDING_MAX_DAYS)
            Triple(episode, rank, score)
        }.sortedWith(compareByDescending<Triple<BrinkRemoteEpisode, Int, Double>> { it.third }.thenBy { it.second })
            .take(TRENDING_RESULTS).map { it.first }
    }

    private fun latestEpisodes(collectionId: Long, seed: Show, region: String): List<BrinkRemoteEpisode> {
        val json = JSONObject(get("https://itunes.apple.com/lookup?id=$collectionId&entity=podcastEpisode&limit=3&country=$region"))
        // Episode rows usually carry the feed; the chart's header fills it in when they don't.
        json.optJSONArray("results")?.let { rows ->
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                if (row.optString("feedUrl").isBlank() && seed.feedUrl.startsWith("https://")) row.put("feedUrl", seed.feedUrl)
                if (row.optString("collectionName").isBlank()) row.put("collectionName", seed.title)
                if (row.optString("artworkUrl600").isBlank() && seed.artworkUrl.isNotBlank()) row.put("artworkUrl600", seed.artworkUrl)
            }
        }
        return BrinkRemoteEpisodes.parse(json.toString())
    }

    // endregion
    // region Networks

    suspend fun loadNetworks(region: String, force: Boolean = false) = load(networks, region, NETWORKS_TTL, force) {
        coroutineScope {
            BrinkPodcastNetworks.all.map { network ->
                async {
                    val results = try { requests.withPermit { directorySearch(network.searchTerm, region, 54) } }
                        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
                    network to BrinkPodcastNetworks.shelf(network, results)
                }
            }.awaitAll().filter { it.second.isNotEmpty() }
        }
    }

    private fun directorySearch(term: String, region: String, limit: Int): List<Pair<Long, Show>> {
        val rows = JSONObject(get("https://itunes.apple.com/search?term=${URLEncoder.encode(term, "UTF-8")}&media=podcast&entity=podcast" +
            "&limit=$limit&country=$region")).optJSONArray("results") ?: JSONArray()
        return (0 until minOf(rows.length(), limit)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optLong("collectionId")
            directoryShow(id, row.optString("collectionName"), row.optString("artistName"), row.optString("primaryGenreName"),
                row.optString("feedUrl"), row.optString("artworkUrl600").ifBlank { row.optString("artworkUrl100") },
                BrinkShowGenres.fromJson(row.optJSONArray("genres")))?.let { id to it }
        }
    }

    // endregion
    // region Topic rails and Editor's Choice

    suspend fun loadTopics(region: String, force: Boolean = false) = load(topics, region, TOPICS_TTL, force) {
        val json = JSONObject(get("$EDGE/v1/topic-show-discovery?region=$region&limit=10"))
        if (!json.optBoolean("ok")) error("Topic rails unavailable")
        val rows = json.optJSONArray("topics") ?: JSONArray()
        // Older workers can still return the retired static collections; null entries are skipped one by one.
        (0 until minOf(rows.length(), 16)).mapNotNull { index ->
            val topic = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = topic.optString("id").takeIf { it.isNotBlank() && it != "ai-now" && it != "space-now" } ?: return@mapNotNull null
            val shows = topic.optJSONArray("shows")?.let { list ->
                (0 until minOf(list.length(), 16)).mapNotNull { at -> list.optJSONObject(at)?.optJSONObject("podcast")?.let(::edgeShow) }
            }.orEmpty().distinctBy { BrinkFeedIdentity.key(it.feedUrl) ?: it.feedUrl }
            if (shows.isEmpty()) null
            else BrinkTopicRail(id, topic.optString("title").trim().take(80), topic.optString("subtitle").trim().take(160), shows)
        }
    }

    suspend fun loadEditorsChoice(force: Boolean = false) = load(editorsChoice, "all", EDITORS_TTL, force) {
        val rows = JSONObject(get(EDITORS_CHOICE)).optJSONArray("podcasts") ?: JSONArray()
        val picked = (0 until minOf(rows.length(), 40)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val show = directoryShow(row.optLong("id"), row.optString("name"), row.optString("artistName"),
                row.optJSONArray("genres")?.optString(0).orEmpty(), row.optString("feedUrl"), row.optString("artworkUrl"),
                BrinkShowGenres.fromJson(row.optJSONArray("genres"))) ?: return@mapNotNull null
            show to row.optBoolean("isHero")
        }.distinctBy { BrinkFeedIdentity.key(it.first.feedUrl) ?: it.first.feedUrl }
        // The hero leads; the rest keep the editors' order.
        picked.sortedBy { if (it.second) 0 else 1 }.map { it.first }
    }

    private fun edgeShow(podcast: JSONObject): Show? = directoryShow(podcast.optLong("collection_id"), podcast.optString("title"),
        podcast.optString("author"), podcast.optString("primary_genre_name"), podcast.optString("feed_url"),
        podcast.optString("artwork_url"), BrinkShowGenres.fromJson(podcast.optJSONArray("genres")))

    // endregion

    /** A directory header like Brink's chart rows: `itunes-<id>` when Apple's ID is known, otherwise keyed by feed. */
    internal fun directoryShow(collectionId: Long, title: String, artist: String, genre: String, feed: String, artwork: String,
        genres: List<String>): Show? {
        val feedUrl = feed.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
        if (!BrinkLinkedPrivacy.canShareFeed(feedUrl)) return null
        val name = title.trim().take(300).ifBlank { return null }
        val id = if (collectionId > 0) "itunes-$collectionId" else "directory-" + BrinkFeedParser.stableId(feedUrl)
        return Show(id, name, artist.trim().take(300), genre.ifBlank { "Podcast" }, "", R.drawable.brink_podcast_placeholder,
            emptyList(), feedUrl, artwork.trim().takeIf { it.startsWith("https://") }.orEmpty(), genres = genres)
    }

    private fun get(url: String, limit: Int = 512 * 1024): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000; connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    check(out.size() <= limit) { "Response too large" }
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally { connection.disconnect() }
    }
}
