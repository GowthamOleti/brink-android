package club.cred.brink

import java.util.PriorityQueue

internal data class BrinkShowEpisodeQuery(
    val filter: String,
    val display: BrinkShowDisplaySettings,
    val queryToken: String,
) {
    init {
        require(filter in setOf("Episodes", "In progress", "Liked", "Completed", "Archived")) { "Invalid show episode filter" }
        require(queryToken.isNotBlank() && queryToken.length <= 4096) { "Invalid show query token" }
    }
    internal val signature: String get() = "$filter|${display.sort.name}|${display.grouping.name}"
}

/** Callers capture immutable membership sets, and change queryToken when they change. */
internal data class BrinkShowEpisodeQueryContext(
    val completed: Set<String> = emptySet(),
    val archived: Set<String> = emptySet(),
    val liked: Set<String> = emptySet(),
    val inProgress: Set<String> = emptySet(),
    val downloaded: Set<String> = emptySet(),
)

internal data class BrinkShowEpisodeKey(
    val group: Long, val known: Boolean, val number: Long, val title: String, val id: String,
)
internal data class BrinkShowEpisodeCursor(
    val sourceGeneration: Long, val queryToken: String, val key: BrinkShowEpisodeKey,
    val querySignature: String,
)
internal data class BrinkShowEpisodeGroup(val key: String, val label: String?, val episodes: List<Episode>)
internal data class BrinkShowEpisodePage(
    val episodes: List<Episode>, val groups: List<BrinkShowEpisodeGroup>, val matchingCount: Int,
    val nextCursor: BrinkShowEpisodeCursor?, val sourceGeneration: Long,
)

/** Exact full-show ordering with <=128 input previews and <=40 retained previews, on a worker. */
internal object BrinkShowEpisodeQueries {
    const val PAGE_SIZE = 40
    private data class Entry(val episode: Episode, val key: BrinkShowEpisodeKey)

    fun page(
        request: BrinkShowEpisodeQuery,
        cursor: BrinkShowEpisodeCursor? = null,
        context: BrinkShowEpisodeQueryContext,
        readPreviewPage: (offset: Int, limit: Int) -> BrinkEpisodePreviewPage,
        checkActive: () -> Unit = {},
    ): BrinkShowEpisodePage {
        require(cursor == null || cursor.queryToken == request.queryToken && cursor.querySignature == request.signature) {
            "This show query changed; reload its first page"
        }
        val comparator = Comparator<Entry> { a, b -> checkActive(); compare(a.key, b.key, request.display.sort) }
        val retained = PriorityQueue(PAGE_SIZE, comparator.reversed())
        var offset = 0
        var total: Int? = null
        var generation: Long? = null
        var matchingCount = 0
        var afterCursorCount = 0
        do {
            checkActive()
            val page = readPreviewPage(offset, 128)
            checkActive()
            require(page.episodes.size <= 128 && page.total >= 0 && page.nextOffset.toLong() == offset.toLong() + page.episodes.size && page.nextOffset <= page.total) {
                "Invalid show preview page"
            }
            require(page.episodes.isNotEmpty() || offset == page.total) { "Show preview paging did not advance" }
            if (generation == null) {
                generation = page.generation
                total = page.total
                require(cursor == null || cursor.sourceGeneration == page.generation) { "The show catalogue changed; reload its first page" }
            }
            require(generation == page.generation && total == page.total) { "The show catalogue changed while loading" }
            for (episode in page.episodes) {
                checkActive()
                require(!episode.detailsLoaded && episode.notesHtml.isEmpty() && episode.chapters.isEmpty()) {
                    "Show browsing requires lightweight previews"
                }
                if (!BrinkShowEpisodeFilter.includes(request.filter, episode.id, context.completed, context.archived,
                        context.liked, if (episode.id in context.inProgress) 1 else 0)) continue
                matchingCount++
                val entry = Entry(episode, key(episode, request.display, context))
                if (cursor != null && compare(entry.key, cursor.key, request.display.sort) <= 0) continue
                afterCursorCount++
                if (retained.size < PAGE_SIZE) retained.add(entry)
                else if (comparator.compare(entry, retained.peek()) < 0) { retained.poll(); retained.add(entry) }
            }
            offset = page.nextOffset
        } while (offset < requireNotNull(total))
        checkActive()
        val ordered = retained.toList().sortedWith(comparator)
        val episodes = ordered.map { it.episode }
        val groups = ordered.groupBy { it.key.group }.map { (group, members) ->
            BrinkShowEpisodeGroup("${request.display.grouping.name}:$group", label(request.display.grouping, group), members.map { it.episode })
        }
        val sourceGeneration = requireNotNull(generation)
        val next = ordered.lastOrNull()?.takeIf { afterCursorCount > ordered.size }?.let {
            BrinkShowEpisodeCursor(sourceGeneration, request.queryToken, it.key, request.signature)
        }
        return BrinkShowEpisodePage(episodes, groups, matchingCount, next, sourceGeneration)
    }

    /**
     * Continuous playback: the first unplayed, unarchived episode after [currentId] in this show's exact
     * order, wrapping to the first. The finished episode keeps its unplayed/downloaded group, as upstream.
     * Two bounded passes over lightweight previews; nothing beyond one page is retained.
     */
    fun nextEpisode(
        display: BrinkShowDisplaySettings,
        context: BrinkShowEpisodeQueryContext,
        currentId: String?,
        readPreviewPage: (offset: Int, limit: Int) -> BrinkEpisodePreviewPage,
        checkActive: () -> Unit = {},
    ): Episode? {
        val currentContext = if (currentId == null) context else
            context.copy(completed = context.completed - currentId, downloaded = context.downloaded + currentId)
        fun scan(action: (Episode) -> Unit): Long? {
            var offset = 0; var generation: Long? = null
            do {
                checkActive()
                val page = readPreviewPage(offset, 128)
                require(generation == null || generation == page.generation) { "The show catalogue changed while loading" }
                generation = page.generation
                page.episodes.forEach(action)
                if (page.episodes.isEmpty()) break
                offset = page.nextOffset
            } while (offset < page.total)
            return generation
        }
        var currentKey: BrinkShowEpisodeKey? = null
        val firstGeneration = if (currentId == null) null else scan { if (it.id == currentId) currentKey = key(it, display, currentContext) }
        var after: Pair<Episode, BrinkShowEpisodeKey>? = null
        var first: Pair<Episode, BrinkShowEpisodeKey>? = null
        val secondGeneration = scan { episode ->
            if (episode.id == currentId || episode.id in context.completed || episode.id in context.archived) return@scan
            val candidate = key(episode, display, currentContext)
            if (first == null || compare(candidate, first!!.second, display.sort) < 0) first = episode to candidate
            val pivot = currentKey
            if (pivot != null && compare(candidate, pivot, display.sort) > 0 &&
                (after == null || compare(candidate, after!!.second, display.sort) < 0)) after = episode to candidate
        }
        require(firstGeneration == null || firstGeneration == secondGeneration) { "The show catalogue changed while loading" }
        return (after ?: first)?.first
    }

    private fun key(episode: Episode, display: BrinkShowDisplaySettings, context: BrinkShowEpisodeQueryContext): BrinkShowEpisodeKey {
        val group = when (display.grouping) {
            BrinkShowEpisodeGrouping.None -> 0L
            BrinkShowEpisodeGrouping.Downloaded -> if (episode.id in context.downloaded) 0L else 1L
            BrinkShowEpisodeGrouping.Unplayed -> if (episode.id !in context.completed) 0L else 1L
            BrinkShowEpisodeGrouping.Liked -> if (episode.id in context.liked) 0L else 1L
            BrinkShowEpisodeGrouping.Season -> episode.seasonNumber?.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        }
        val number = when (display.sort) {
            BrinkShowEpisodeSort.Newest, BrinkShowEpisodeSort.Oldest -> episode.publishedAt
            BrinkShowEpisodeSort.Shortest, BrinkShowEpisodeSort.Longest -> episode.durationSeconds
            else -> 0L
        }
        val known = when (display.sort) {
            BrinkShowEpisodeSort.TitleAscending, BrinkShowEpisodeSort.TitleDescending -> episode.title.isNotBlank()
            else -> number > 0
        }
        return BrinkShowEpisodeKey(group, known, number, episode.title, episode.id)
    }

    private fun compare(a: BrinkShowEpisodeKey, b: BrinkShowEpisodeKey, sort: BrinkShowEpisodeSort): Int {
        val grouping = a.group.compareTo(b.group)
        if (grouping != 0) return grouping
        if (a.known != b.known) return if (a.known) -1 else 1
        val order = if (!a.known) 0 else when (sort) {
            BrinkShowEpisodeSort.Newest, BrinkShowEpisodeSort.Longest -> b.number.compareTo(a.number)
            BrinkShowEpisodeSort.Oldest, BrinkShowEpisodeSort.Shortest -> a.number.compareTo(b.number)
            BrinkShowEpisodeSort.TitleAscending -> a.title.compareTo(b.title, ignoreCase = true)
            BrinkShowEpisodeSort.TitleDescending -> b.title.compareTo(a.title, ignoreCase = true)
        }
        return if (order != 0) order else a.id.compareTo(b.id)
    }

    private fun label(grouping: BrinkShowEpisodeGrouping, group: Long): String? = when (grouping) {
        BrinkShowEpisodeGrouping.None -> null
        BrinkShowEpisodeGrouping.Downloaded -> if (group == 0L) "Downloaded" else "Not downloaded"
        BrinkShowEpisodeGrouping.Unplayed -> if (group == 0L) "Unplayed" else "Completed"
        BrinkShowEpisodeGrouping.Liked -> if (group == 0L) "Liked" else "Not liked"
        BrinkShowEpisodeGrouping.Season -> if (group == Long.MAX_VALUE) "No season" else "Season $group"
    }
}
