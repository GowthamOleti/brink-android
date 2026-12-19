package club.cred.brink

import java.util.PriorityQueue

internal data class BrinkShowEpisodeQuery(
    val filter: String,
    val display: BrinkShowDisplaySettings,
    val queryToken: String,
    /** The season chip: only this season's episodes; null is "All seasons". */
    val season: Int? = null,
) {
    init {
        require(filter in setOf("Episodes", "All episodes", "In progress", "Liked", "Completed", "Archived")) { "Invalid show episode filter" }
        require(queryToken.isNotBlank() && queryToken.length <= 4096) { "Invalid show query token" }
        require(season == null || season > 0) { "Invalid show season" }
    }
    internal val signature: String get() = "$filter|${display.sort.name}|${display.grouping.name}|${season ?: 0}"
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

/** The show UI pages over existing previews. Its index owns primitive offsets, not copies of episodes. */
internal object BrinkShowEpisodeQueries {
    const val PAGE_SIZE = BrinkEpisodePaging.PAGE_SIZE
    internal data class Entry(val episode: Episode, val key: BrinkShowEpisodeKey)

    /** The scroll list can address stable row keys without keeping episode previews in memory. */
    internal class BrowseIndex(private val rows: List<BrinkShowEpisodeKey>,
        private val grouping: BrinkShowEpisodeGrouping, val sourceCount: Int, val generation: Long) {
        private val headers = if (grouping == BrinkShowEpisodeGrouping.None) emptyList() else
            rows.indices.filter { it == 0 || rows[it].group != rows[it - 1].group }
        val count: Int get() = rows.size
        fun idAt(position: Int) = rows[position].id
        fun rowCount(episodeCount: Int) = episodeCount + lowerBound(headers.size) { headers[it] >= episodeCount }
        private fun headerAt(row: Int) = lowerBound(headers.size) { headers[it] + it >= row }
        fun episodePosition(row: Int): Int {
            val header = headerAt(row)
            return (row - header).coerceIn(0, count)
        }
        fun rowLabel(row: Int): String? {
            val header = headerAt(row)
            return if (header < headers.size && headers[header] + header == row) label(grouping, rows[headers[header]].group) else null
        }
        fun rowKey(row: Int): String {
            val header = headerAt(row)
            return if (header < headers.size && headers[header] + header == row)
                "group:${grouping.name}:${rows[headers[header]].group}" else "episode:${idAt(row - header)}"
        }
    }

    fun browseIndex(request: BrinkShowEpisodeQuery, source: Sequence<BrinkEpisodeBrowseKey>, context: BrinkShowEpisodeQueryContext,
        generation: Long, checkActive: () -> Unit): BrowseIndex {
        var sourceCount = 0
        val (sort, grouping) = request.display
        val keys = source.mapNotNull { row ->
            checkActive(); sourceCount++
            if (request.season != null && row.seasonNumber != request.season) return@mapNotNull null
            if (!BrinkShowEpisodeFilter.includes(request.filter, row.id, context.completed, context.archived,
                    context.liked, if (row.id in context.inProgress) 1 else 0)) return@mapNotNull null
            val number = number(sort, row.publishedAt, row.durationSeconds, row.seasonNumber, row.episodeNumber)
            val title = when (sort) {
                BrinkShowEpisodeSort.TitleAscending, BrinkShowEpisodeSort.TitleDescending -> row.title
                BrinkShowEpisodeSort.Serial -> serialTieBreak(row.publishedAt)
                else -> ""
            }
            BrinkShowEpisodeKey(group(row.id, row.seasonNumber, grouping, context), known(sort, number, title), number, title, row.id)
        }.toMutableList()
        keys.sortWith { a, b -> checkActive(); compare(a, b, sort) }
        return BrowseIndex(keys, grouping, sourceCount, generation)
    }

    internal class Index internal constructor(private val request: BrinkShowEpisodeQuery,
        private val episodes: List<Episode>, private val order: IntArray, val count: Int,
        private val groupAt: (Episode) -> Long, private val headerOffsets: IntArray, private val generation: Long) {
        fun episodeAt(position: Int): Episode = episodes[order[position]]

        private fun keyAt(position: Int): BrinkShowEpisodeKey {
            val episode = episodeAt(position)
            return key(episode, request.display.sort, groupAt(episode))
        }

        fun page(cursor: BrinkShowEpisodeCursor?): BrinkShowEpisodePage {
            val start = if (cursor == null) 0 else {
                require(cursor.sourceGeneration == generation && cursor.queryToken == request.queryToken &&
                    cursor.querySignature == request.signature) { "This show query changed; reload its first page" }
                val index = lowerBound(count) { compare(keyAt(it), cursor.key, request.display.sort) >= 0 }
                require(index < count && keyAt(index) == cursor.key) { "The show catalogue changed; reload its first page" }
                index + 1
            }
            val end = minOf(start + PAGE_SIZE, count)
            val entries = (start until end).map { Entry(episodeAt(it), keyAt(it)) }
            return result(request, entries, count, end < count, generation)
        }

        fun rowCount(episodeCount: Int): Int {
            require(episodeCount in 0..count)
            return episodeCount + lowerBound(headerOffsets.size) { headerOffsets[it] >= episodeCount }
        }

        // A header precedes its first episode. Add its ordinal to convert an episode offset to a row offset.
        private fun headerAtOrAfter(row: Int) = lowerBound(headerOffsets.size) { headerOffsets[it] + it >= row }

        fun rowEpisode(row: Int): Episode? {
            val header = headerAtOrAfter(row)
            if (header < headerOffsets.size && headerOffsets[header] + header == row) return null
            return episodeAt(row - header)
        }

        fun rowKey(row: Int): String {
            val header = headerAtOrAfter(row)
            return if (header < headerOffsets.size && headerOffsets[header] + header == row)
                "group:${request.display.grouping.name}:${groupAt(episodeAt(headerOffsets[header]))}"
            else "episode:${episodeAt(row - header).id}"
        }

        fun rowLabel(row: Int): String? {
            val header = headerAtOrAfter(row)
            return if (header < headerOffsets.size && headerOffsets[header] + header == row)
                label(request.display.grouping, groupAt(episodeAt(headerOffsets[header])))
            else null
        }
    }

    fun index(request: BrinkShowEpisodeQuery, episodes: List<Episode>, context: BrinkShowEpisodeQueryContext,
        generation: Long, checkActive: () -> Unit): Index {
        val display = request.display
        var order = IntArray(if (request.filter == "Episodes") episodes.size else minOf(episodes.size, 256))
        var count = 0
        var sorted = true
        val groupAt: (Episode) -> Long = { group(it, display.grouping, context) }
        fun compareOffsets(left: Int, right: Int): Int {
            val a = episodes[left]
            val b = episodes[right]
            val grouping = if (display.grouping == BrinkShowEpisodeGrouping.None) 0 else groupAt(a).compareTo(groupAt(b))
            return if (grouping != 0) grouping else compareEpisodes(a, b, display.sort)
        }
        for (offset in episodes.indices) {
            checkActive()
            if (!includes(request, episodes[offset], context)) continue
            if (sorted && count > 0 && compareOffsets(order[count - 1], offset) > 0) sorted = false
            if (count == order.size) order = order.copyOf(minOf(episodes.size.toLong(), count * 2L).toInt())
            order[count++] = offset
        }
        if (!sorted) {
            val scratch = IntArray(count)
            sortOffsets(order, scratch, 0, count, ::compareOffsets, checkActive)
        }
        val headers = if (display.grouping == BrinkShowEpisodeGrouping.None || count == 0) IntArray(0) else {
            var offsets = IntArray(minOf(count, 16))
            var size = 0
            var previous = 0L
            for (position in 0 until count) {
                checkActive()
                val group = groupAt(episodes[order[position]])
                if (position == 0 || group != previous) {
                    if (size == offsets.size) offsets = offsets.copyOf(minOf(count.toLong(), size * 2L).toInt())
                    offsets[size++] = position
                    previous = group
                }
            }
            offsets.copyOf(size)
        }
        return Index(request, episodes, order, count, groupAt, headers, generation)
    }

    private inline fun lowerBound(size: Int, atOrAfter: (Int) -> Boolean): Int {
        var first = 0
        var end = size
        while (first < end) {
            val middle = first + (end - first) / 2
            if (atOrAfter(middle)) end = middle else first = middle + 1
        }
        return first
    }

    private fun sortOffsets(order: IntArray, scratch: IntArray, start: Int, end: Int,
        compare: (Int, Int) -> Int, checkActive: () -> Unit) {
        if (end - start < 2) return
        val middle = start + (end - start) / 2
        sortOffsets(order, scratch, start, middle, compare, checkActive)
        sortOffsets(order, scratch, middle, end, compare, checkActive)
        if (compare(order[middle - 1], order[middle]) <= 0) return
        var left = start
        var right = middle
        for (position in start until end) {
            checkActive()
            scratch[position] = if (right == end || left < middle && compare(order[left], order[right]) <= 0) {
                order[left++]
            } else order[right++]
        }
        scratch.copyInto(order, start, start, end)
    }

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
                if (!includes(request, episode, context)) continue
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
        return result(request, ordered, matchingCount, afterCursorCount > ordered.size, requireNotNull(generation))
    }

    private fun includes(request: BrinkShowEpisodeQuery, episode: Episode, context: BrinkShowEpisodeQueryContext): Boolean {
        require(!episode.detailsLoaded && episode.notesHtml.isEmpty() && episode.chapters.isEmpty()) {
            "Show browsing requires lightweight previews"
        }
        if (request.season != null && episode.seasonNumber != request.season) return false
        return BrinkShowEpisodeFilter.includes(request.filter, episode.id, context.completed, context.archived,
            context.liked, if (episode.id in context.inProgress) 1 else 0)
    }

    private fun result(request: BrinkShowEpisodeQuery, ordered: List<Entry>, matchingCount: Int,
        hasMore: Boolean, generation: Long): BrinkShowEpisodePage {
        val episodes = ordered.map { it.episode }
        val groups = ordered.groupBy { it.key.group }.map { (group, members) ->
            BrinkShowEpisodeGroup("${request.display.grouping.name}:$group", label(request.display.grouping, group), members.map { it.episode })
        }
        val next = ordered.lastOrNull()?.takeIf { hasMore }?.let {
            BrinkShowEpisodeCursor(generation, request.queryToken, it.key, request.signature)
        }
        return BrinkShowEpisodePage(episodes, groups, matchingCount, next, generation)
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

    /**
     * Same ordering contract as [nextEpisode], using compact [BrinkEpisodeBrowseKey] rows from SQLite
     * without inflating episode preview JSON.
     */
    fun nextEpisodeId(
        display: BrinkShowDisplaySettings,
        context: BrinkShowEpisodeQueryContext,
        currentId: String?,
        browseKeys: Sequence<BrinkEpisodeBrowseKey>,
        checkActive: () -> Unit = {},
    ): String? {
        val currentContext = if (currentId == null) context else
            context.copy(completed = context.completed - currentId, downloaded = context.downloaded + currentId)
        fun keyOf(row: BrinkEpisodeBrowseKey): BrinkShowEpisodeKey {
            val grp = group(row.id, row.seasonNumber, display.grouping, currentContext)
            val num = number(display.sort, row.publishedAt, row.durationSeconds, row.seasonNumber, row.episodeNumber)
            val title = if (display.sort == BrinkShowEpisodeSort.Serial) serialTieBreak(row.publishedAt) else row.title
            return BrinkShowEpisodeKey(grp, known(display.sort, num, title), num, title, row.id)
        }
        val rows = browseKeys.toList()
        val currentKey = if (currentId == null) null else rows.firstOrNull { it.id == currentId }?.let(::keyOf)
        var after: BrinkShowEpisodeKey? = null
        var first: BrinkShowEpisodeKey? = null
        for (row in rows) {
            checkActive()
            if (row.id == currentId || row.id in context.completed || row.id in context.archived) continue
            val candidate = keyOf(row)
            if (first == null || compare(candidate, first, display.sort) < 0) first = candidate
            if (currentKey != null && compare(candidate, currentKey, display.sort) > 0 &&
                (after == null || compare(candidate, after, display.sort) < 0)) after = candidate
        }
        return (after ?: first)?.id
    }

    private fun group(episode: Episode, grouping: BrinkShowEpisodeGrouping, context: BrinkShowEpisodeQueryContext): Long =
        group(episode.id, episode.seasonNumber, grouping, context)

    private fun group(id: String, season: Int?, grouping: BrinkShowEpisodeGrouping, context: BrinkShowEpisodeQueryContext): Long =
        when (grouping) {
            BrinkShowEpisodeGrouping.None -> 0L
            BrinkShowEpisodeGrouping.Downloaded -> if (id in context.downloaded) 0L else 1L
            BrinkShowEpisodeGrouping.Unplayed -> if (id !in context.completed) 0L else 1L
            BrinkShowEpisodeGrouping.Liked -> if (id in context.liked) 0L else 1L
            BrinkShowEpisodeGrouping.Season -> season?.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        }
    private fun number(episode: Episode, sort: BrinkShowEpisodeSort): Long =
        number(sort, episode.publishedAt, episode.durationSeconds, episode.seasonNumber, episode.episodeNumber)

    private fun number(sort: BrinkShowEpisodeSort, publishedAt: Long, duration: Long, season: Int? = null, episode: Int? = null): Long =
        when (sort) {
            BrinkShowEpisodeSort.Newest, BrinkShowEpisodeSort.Oldest -> publishedAt
            BrinkShowEpisodeSort.Shortest, BrinkShowEpisodeSort.Longest -> duration
            // Season in the high 31 bits, episode in the low 32; an unknown part sorts after every number.
            BrinkShowEpisodeSort.Serial -> (serialPart(season) shl 32) or serialPart(episode)
            else -> 0L
        }
    private fun serialPart(value: Int?): Long = value?.takeIf { it > 0 }?.toLong() ?: Int.MAX_VALUE.toLong()
    /** Within one season and number, iPhone breaks ties by date: zero-padded so text order is date order. */
    private fun serialTieBreak(publishedAt: Long): String = publishedAt.coerceAtLeast(0).toString().padStart(19, '0')

    private fun known(sort: BrinkShowEpisodeSort, number: Long, title: String): Boolean = when (sort) {
        BrinkShowEpisodeSort.TitleAscending, BrinkShowEpisodeSort.TitleDescending -> title.isNotBlank()
        BrinkShowEpisodeSort.Serial -> true
        else -> number > 0
    }

    private fun key(episode: Episode, display: BrinkShowDisplaySettings, context: BrinkShowEpisodeQueryContext): BrinkShowEpisodeKey =
        key(episode, display.sort, group(episode, display.grouping, context))

    private fun key(episode: Episode, sort: BrinkShowEpisodeSort, group: Long): BrinkShowEpisodeKey {
        val number = number(episode, sort)
        val title = sortTitle(episode, sort)
        return BrinkShowEpisodeKey(group, known(sort, number, title), number, title, episode.id)
    }
    private fun sortTitle(episode: Episode, sort: BrinkShowEpisodeSort): String =
        if (sort == BrinkShowEpisodeSort.Serial) serialTieBreak(episode.publishedAt) else episode.title

    private fun compareEpisodes(a: Episode, b: Episode, sort: BrinkShowEpisodeSort): Int {
        val aNumber = number(a, sort)
        val bNumber = number(b, sort)
        val aTitle = sortTitle(a, sort)
        val bTitle = sortTitle(b, sort)
        return compareOrder(sort, known(sort, aNumber, aTitle), known(sort, bNumber, bTitle),
            aNumber, bNumber, aTitle, bTitle, a.id, b.id)
    }

    private fun compare(a: BrinkShowEpisodeKey, b: BrinkShowEpisodeKey, sort: BrinkShowEpisodeSort): Int {
        val grouping = a.group.compareTo(b.group)
        if (grouping != 0) return grouping
        return compareOrder(sort, a.known, b.known, a.number, b.number, a.title, b.title, a.id, b.id)
    }

    private fun compareOrder(sort: BrinkShowEpisodeSort, aKnown: Boolean, bKnown: Boolean,
        aNumber: Long, bNumber: Long, aTitle: String, bTitle: String, aId: String, bId: String): Int {
        if (aKnown != bKnown) return if (aKnown) -1 else 1
        val order = if (!aKnown) 0 else when (sort) {
            BrinkShowEpisodeSort.Newest, BrinkShowEpisodeSort.Longest -> bNumber.compareTo(aNumber)
            BrinkShowEpisodeSort.Oldest, BrinkShowEpisodeSort.Shortest -> aNumber.compareTo(bNumber)
            BrinkShowEpisodeSort.Serial -> aNumber.compareTo(bNumber).takeIf { it != 0 } ?: aTitle.compareTo(bTitle)
            BrinkShowEpisodeSort.TitleAscending -> aTitle.compareTo(bTitle, ignoreCase = true)
            BrinkShowEpisodeSort.TitleDescending -> bTitle.compareTo(aTitle, ignoreCase = true)
        }
        return if (order != 0) order else aId.compareTo(bId)
    }

    private fun label(grouping: BrinkShowEpisodeGrouping, group: Long): String? = when (grouping) {
        BrinkShowEpisodeGrouping.None -> null
        BrinkShowEpisodeGrouping.Downloaded -> if (group == 0L) "Downloaded" else "Not downloaded"
        BrinkShowEpisodeGrouping.Unplayed -> if (group == 0L) "Unplayed" else "Completed"
        BrinkShowEpisodeGrouping.Liked -> if (group == 0L) "Liked" else "Not liked"
        BrinkShowEpisodeGrouping.Season -> if (group == Long.MAX_VALUE) "No season" else "Season $group"
    }
}
