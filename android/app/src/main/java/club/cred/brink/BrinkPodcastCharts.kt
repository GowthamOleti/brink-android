package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject

internal data class BrinkRankedShow(val rank: Int, val show: Show)

internal data class BrinkChartCategory(val genre: Int, val name: String)

internal class BrinkHomeExclusions(shows: List<Show>, private val followed: Set<String>) {
    private val feeds = shows.asSequence().filter { it.id in followed }
        .mapNotNull { BrinkFeedIdentity.key(it.feedUrl) }.toHashSet()

    fun excludes(feed: String) = BrinkFeedIdentity.key(feed) in feeds
    fun excludes(show: Show) = show.id in followed || excludes(show.feedUrl)
    fun recommendations(rows: List<BrinkRankedShow>) =
        rows.filterNot { excludes(it.show) }
}

internal object BrinkPodcastCharts {
    private const val LikedShelfLimit = 3

    // Apple's genre IDs, also used by the iOS Discover catalog.
    private val mainCategories = mapOf(
        1301 to "Arts", 1303 to "Comedy", 1304 to "Education", 1305 to "Kids & Family",
        1309 to "TV & Film", 1310 to "Music", 1314 to "Religion & Spirituality", 1318 to "Technology",
        1321 to "Business", 1324 to "Society & Culture", 1483 to "Fiction", 1487 to "History",
        1488 to "True Crime", 1489 to "News", 1502 to "Leisure", 1511 to "Government",
        1512 to "Health & Fitness", 1533 to "Science", 1545 to "Sports",
    )
    private val subcategories = mapOf(
        1301 to mapOf(1306 to "Food", 1402 to "Design", 1405 to "Performing Arts", 1406 to "Visual Arts",
            1459 to "Fashion & Beauty", 1482 to "Books"),
        1303 to mapOf(1495 to "Improv", 1496 to "Comedy Interviews", 1497 to "Stand-Up"),
        1304 to mapOf(1498 to "Language Learning", 1499 to "How To", 1500 to "Self-Improvement", 1501 to "Courses"),
        1305 to mapOf(1519 to "Education for Kids", 1520 to "Stories for Kids", 1521 to "Parenting", 1522 to "Pets & Animals"),
        1309 to mapOf(1561 to "TV Reviews", 1562 to "After Shows", 1563 to "Film Reviews",
            1564 to "Film History", 1565 to "Film Interviews"),
        1310 to mapOf(1523 to "Music Commentary", 1524 to "Music History", 1525 to "Music Interviews"),
        1314 to mapOf(1438 to "Buddhism", 1439 to "Christianity", 1440 to "Islam", 1441 to "Judaism",
            1444 to "Spirituality", 1463 to "Hinduism", 1532 to "Religion"),
        1321 to mapOf(1410 to "Careers", 1412 to "Investing", 1491 to "Management", 1492 to "Marketing",
            1493 to "Entrepreneurship", 1494 to "Non-Profit"),
        1324 to mapOf(1302 to "Personal Journals", 1320 to "Places & Travel", 1443 to "Philosophy",
            1543 to "Documentary", 1544 to "Relationships"),
        1483 to mapOf(1484 to "Drama", 1485 to "Science Fiction", 1486 to "Comedy Fiction"),
        1489 to mapOf(1490 to "Business News", 1526 to "Daily News", 1527 to "Politics", 1528 to "Tech News",
            1529 to "Sports News", 1530 to "News Commentary", 1531 to "Entertainment News"),
        1502 to mapOf(1503 to "Automotive", 1504 to "Aviation", 1505 to "Hobbies", 1506 to "Crafts", 1507 to "Games",
            1508 to "Home & Garden", 1509 to "Video Games", 1510 to "Animation & Manga"),
        1512 to mapOf(1513 to "Alternative Health", 1514 to "Fitness", 1515 to "Nutrition", 1516 to "Sexuality",
            1517 to "Mental Health", 1518 to "Medicine"),
        1533 to mapOf(1534 to "Natural Sciences", 1535 to "Social Sciences", 1536 to "Mathematics",
            1537 to "Nature", 1538 to "Astronomy", 1539 to "Chemistry", 1540 to "Earth Sciences",
            1541 to "Life Sciences", 1542 to "Physics"),
        1545 to mapOf(1546 to "Soccer", 1547 to "Football", 1548 to "Basketball", 1549 to "Baseball",
            1550 to "Hockey", 1551 to "Running", 1552 to "Rugby", 1553 to "Golf", 1554 to "Cricket",
            1555 to "Wrestling", 1556 to "Tennis", 1557 to "Volleyball", 1558 to "Swimming",
            1559 to "Wilderness", 1560 to "Fantasy Sports"),
    )
    private val categoryNames = mainCategories + subcategories.values.flatMap { it.toList() }.toMap()
    private val genreIdsByName = buildMap {
        categoryNames.forEach { (id, name) -> put(genreKey(name), id) }
        put("american football", 1547)
        put("football soccer", 1546)
    }
    private val parentGenres = buildMap {
        subcategories.forEach { (parent, children) ->
            children.keys.forEach { put(it, parent) }
        }
    }

    /** Pocket Casts' featured pills when the listener has picked no interests. */
    private val popularPills = listOf(1303, 1489, 1488, 1324, 1321, 1545, 1512, 1318, 1487, 1533)

    // Start with the listener’s storefront and a consistent set of major charts.
    const val MarketsPerPage = 6
    fun globalMarkets(region: String) =
        (listOf(region, "us", "gb", "in", "au", "ca", "de", "br", "jp", "mx", "fr", "za", "kr", "id") +
            BrinkRegions.codes).distinct()

    // Reciprocal rank fusion rewards sustained popularity across charts. A top-five
    // appearance in two markets beats a single #1. Each market contributes at most once.
    private class ChartCandidate(val show: Show, val batch: Int) {
        var score = 0.0
        var bestRank = Int.MAX_VALUE
        var localRank = Int.MAX_VALUE
        var lastMarket = -1
    }

    fun globalShows(charts: List<List<BrinkRankedShow>>, exclusions: BrinkHomeExclusions): List<BrinkRankedShow> {
        val ids = hashMapOf<String, ChartCandidate>()
        val feeds = hashMapOf<String, ChartCandidate>()
        val result = mutableListOf<BrinkRankedShow>()
        // Rank each newly fetched batch together without moving tiles under the listener's finger.
        for ((batch, page) in charts.chunked(MarketsPerPage).withIndex()) {
            val candidates = mutableListOf<ChartCandidate>()
            page.forEachIndexed { market, chart ->
                for ((rank, show) in chart.sortedBy { it.rank }) {
                    if (exclusions.excludes(show)) continue
                    val feed = BrinkFeedIdentity.key(show.feedUrl) ?: show.feedUrl
                    val candidate = ids[show.id] ?: feeds[feed] ?: ChartCandidate(show, batch).also { candidates.add(it) }
                    ids[show.id] = candidate
                    feeds[feed] = candidate
                    if (candidate.batch != batch || candidate.lastMarket == market) continue
                    candidate.lastMarket = market
                    candidate.score += 1.0 / (8 + rank)
                    candidate.bestRank = minOf(candidate.bestRank, rank)
                    if (market == 0 && batch == 0) candidate.localRank = rank
                }
            }
            candidates.sortWith(compareByDescending<ChartCandidate> { it.score }
                .thenBy { it.bestRank }.thenBy { it.localRank })
            candidates.forEach { result.add(BrinkRankedShow(result.size + 1, it.show)) }
        }
        return result
    }

    fun homeGenres(interests: Set<String>) = categories(interests).take(5)

    fun mainCategories(): List<BrinkChartCategory> = mainCategories.map { (genre, name) -> BrinkChartCategory(genre, name) }

    /** Interest shelves first, then popular categories, capped like Pocket Casts' featured pill row. */
    fun pills(shelves: List<BrinkChartCategory>, limit: Int = 10): List<BrinkChartCategory> =
        (shelves + popularPills.map { BrinkChartCategory(it, mainCategories.getValue(it)) }).distinctBy { it.genre }.take(limit)

    /** Large-list shelves: the listener's categories, or three popular ones so a fresh install still browses. */
    fun shelves(interestCategories: List<BrinkChartCategory>): List<BrinkChartCategory> =
        interestCategories.ifEmpty { popularPills.take(3).map { BrinkChartCategory(it, mainCategories.getValue(it)) } }

    fun category(genre: Int): BrinkChartCategory? = categoryNames[genre]?.let { BrinkChartCategory(genre, it) }
    /** A main category's narrower Apple genres, for the category page's "Narrower topics". */
    fun subcategoriesOf(genre: Int): List<BrinkChartCategory> =
        subcategories[genre].orEmpty().map { (id, name) -> BrinkChartCategory(id, name) }

    fun categories(interests: Set<String>, likedGenres: Map<Int, Int> = emptyMap()): List<BrinkChartCategory> {
        val selected = (BrinkOnboardingPolicy.allTopics.filter { it.name in interests }.flatMap {
            if (it.name == "Gaming") listOf(1509) else it.genres
        } + listOfNotNull(
            1318.takeIf { "AI" in interests },
        )).toSet()
        val inferred = likedGenres.entries.asSequence()
            .filter { (genre, count) -> count > 0 && genre in categoryNames && genre !in selected }
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { categoryNames.getValue(it.key) })
            .take(LikedShelfLimit)
            .map { it.key }
        return (selected.asSequence() + inferred).mapNotNull { genre ->
            categoryNames[genre]?.let { BrinkChartCategory(genre, it) }
        }.toList()
    }

    fun likedGenreCounts(shows: List<Show>, likedShowIds: Sequence<String>, checkCurrent: () -> Unit): Map<Int, Int> {
        val likesByShow = likedShowIds.groupingBy { it }.eachCount()
        if (likesByShow.isEmpty()) return emptyMap()
        return buildMap {
            for (show in shows) {
                checkCurrent()
                if (show.id == "local-files") continue
                val likes = likesByShow[show.id] ?: continue
                val genres = (show.genres.asSequence() + show.category)
                    .flatMap { it.splitToSequence('>') }
                    .mapNotNull { genreIdsByName[genreKey(it)] }
                    .toSet()
                val parents = genres.mapNotNullTo(HashSet(), parentGenres::get)
                for (genre in genres) {
                    if (genre !in parents) put(genre, (get(genre) ?: 0) + likes)
                }
            }
        }
    }

    private fun genreKey(name: String) = BrinkSearchPolicy.normalizedText(name.replace("&", " and "))

    fun legacyRanks(json: String): Map<String, Int> = ranks(JSONObject(json).getJSONObject("feed").optJSONArray("entry")) {
        it.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id")
    }

    fun currentRanks(json: String): Map<String, Int> = ranks(JSONObject(json).getJSONObject("feed").optJSONArray("results")) {
        it.optString("id")
    }

    private fun ranks(rows: JSONArray?, idOf: (JSONObject) -> String?): Map<String, Int> = buildMap {
        if (rows == null) return@buildMap
        for (index in 0 until minOf(rows.length(), 24)) {
            val id = rows.optJSONObject(index)?.let(idOf)?.toLongOrNull()?.takeIf { it > 0L }?.toString() ?: continue
            if (id !in this) put(id, index + 1)
        }
    }

    fun ranked(positions: Map<String, Int>, lookup: List<Show>): List<BrinkRankedShow> {
        val byId = lookup.associateBy { it.id.removePrefix("itunes-") }
        return positions.mapNotNull { (id, rank) -> byId[id]?.let { BrinkRankedShow(rank, it) } }
            .distinctBy { it.show.feedUrl }
    }
}
