package club.cred.brink

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class InboxDayGroup(val id: String, val label: String, val episodes: List<Episode>)

/** Starred lists liked (heart) episodes; it is labelled "Liked" because the star means a priority show elsewhere. */
internal enum class BrinkInboxRefinement(val label: String) {
    All("All"), Unplayed("Unplayed"), Starred("Liked")
}

internal enum class BrinkInboxFacet(val label: String, vararg val terms: String) {
    Short("Under 30 min"), Long("30 min+"),
    TrueCrime("True Crime", "true crime"),
    Technology("Technology", "tech"),
    Business("Business", "business", "entrepreneur", "invest", "market"),
    Science("Science", "science"),
    History("History", "history"),
    Comedy("Comedy", "comedy", "humor", "humour"),
    News("News", "news", "politic"),
    Sport("Sport", "sport", "football", "cricket"),
    Health("Health & Fitness", "fitness", "nutrition", "health", "medicine", "mental"),
    Music("Music", "music"),
    Ideas("Ideas & Interviews", "interview", "philosoph", "education", "self-improvement", "learning"),
    Culture("Culture & Arts", "society", "culture", "arts", "film", "book", "design");

    fun matches(episode: Episode, genres: Map<String, BrinkInboxFacet>): Boolean = when (this) {
        Short -> episode.durationSeconds in 1 until 1_800L
        Long -> episode.durationSeconds >= 1_800L
        else -> genres[episode.showId] == this
    }

    companion object {
        fun forShow(show: Show): BrinkInboxFacet? =
            show.genres.ifEmpty { listOf(show.category) }
                .firstNotNullOfOrNull { raw ->
                    val genre = raw.lowercase(Locale.ROOT)
                    entries.firstOrNull { it.terms.any(genre::contains) }
                }
    }
}

/** Home owns a followed-show inbox, independent of Up Next or catalog discovery. */
internal object BrinkInboxPolicy {
    /**
     * Keeps previous instances of unchanged episodes, and the previous list when nothing changed, so a
     * catalog refresh that republishes identical releases doesn't recompose every Inbox card and hero.
     */
    fun reuseUnchanged(previous: List<Episode>?, next: List<Episode>): List<Episode> {
        if (previous == null) return next
        val old = HashMap<String, Episode>(previous.size * 2)
        for (episode in previous) old.putIfAbsent(episode.id, episode)
        var identical = previous.size == next.size
        val merged = next.mapIndexed { index, episode ->
            val kept = old[episode.id]?.takeIf { it == episode } ?: episode
            if (identical && previous[index] !== kept) identical = false
            kept
        }
        return if (identical) previous else merged
    }
    private val newest = compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }

    fun followedEpisodes(shows: List<Show>, followed: Set<String>, recentSince: Long = Long.MIN_VALUE,
        checkActive: () -> Unit = {}): List<Episode> = shows
        .asSequence().filter { it.id in followed && it.id != "local-files" }
        .flatMap { it.episodes.asSequence() }
        .filter { episode -> checkActive(); episode.publishedAt <= 0 || episode.publishedAt >= recentSince }
        .distinctBy { it.id }.sortedWith(newest).toList()

    fun window(episodes: List<Episode>, days: Int, today: LocalDate, zone: ZoneId): List<Episode> {
        val start = today.minusDays(days - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
        return episodes.filter { it.publishedAt >= start || (days == 14 && it.publishedAt <= 0) }
    }

    /**
     * iPhone 12-13: the Inbox lists releases you haven't decided on. Finished, archived and hand-queued episodes leave;
     * a row Auto Add queued stays until you act on it, and a started episode stays until you finish, archive or queue it.
     */
    fun available(episodes: List<Episode>, settings: BrinkInboxSettings, archived: Set<String>,
        completed: Set<String>, queue: Set<String>, currentId: String?, autoAdded: Set<String> = emptySet()): List<Episode> =
        episodes.filter { episode ->
            val id = episode.id
            episode.showId !in settings.hiddenShows && id !in archived && id !in completed &&
                (id !in queue || id in autoAdded || id == currentId)
        }

    /** Group archive spares only the playing and started episodes; an Auto Add row is archivable like any other. */
    fun canArchiveWithGroup(id: String, currentId: String?, resumes: Map<String, ListeningEntry>): Boolean =
        id != currentId && (resumes[id]?.positionMs ?: 0L) == 0L

    /** Inbox search: episode title, show title and description, every word must match (case and accent blind). */
    fun search(episodes: List<Episode>, query: String): List<Episode> {
        val words = BrinkSettingsSearch.fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return episodes
        return episodes.filter { episode ->
            val haystack = BrinkSettingsSearch.fold(episode.title + " " + episode.showTitle + " " + episode.description.take(600))
            words.all(haystack::contains)
        }
    }

    /** Offer length only when both buckets are populated and at most six genres. */
    fun facets(episodes: List<Episode>, genres: Map<String, BrinkInboxFacet>): Map<BrinkInboxFacet, Int> {
        val counts = mutableMapOf<BrinkInboxFacet, Int>()
        for (episode in episodes) {
            val length = when {
                BrinkInboxFacet.Short.matches(episode, genres) -> BrinkInboxFacet.Short
                BrinkInboxFacet.Long.matches(episode, genres) -> BrinkInboxFacet.Long
                else -> null
            }
            length?.let { counts.merge(it, 1, Int::plus) }
            genres[episode.showId]?.let { counts.merge(it, 1, Int::plus) }
        }
        val result = linkedMapOf<BrinkInboxFacet, Int>()
        val short = counts.remove(BrinkInboxFacet.Short)
        val long = counts.remove(BrinkInboxFacet.Long)
        if (short != null && long != null) {
            result[BrinkInboxFacet.Short] = short
            result[BrinkInboxFacet.Long] = long
        }
        if (counts.size > 1) counts.entries
            .sortedWith(compareByDescending<Map.Entry<BrinkInboxFacet, Int>> { it.value }.thenBy { it.key.name })
            .take(6).forEach { result[it.key] = it.value }
        return result
    }

    fun refine(episodes: List<Episode>, refinement: BrinkInboxRefinement, facet: BrinkInboxFacet?,
        genres: Map<String, BrinkInboxFacet>, completed: Set<String>, liked: Set<String>,
        resumes: Map<String, ListeningEntry>, sort: BrinkInboxSort): List<Episode> {
        val filtered = episodes.asSequence().filter { facet == null || facet.matches(it, genres) }.filter {
            when (refinement) {
                BrinkInboxRefinement.All -> true
                BrinkInboxRefinement.Unplayed -> it.id !in completed &&
                    (resumes[it.id]?.positionMs ?: 0L) <= it.durationSeconds.coerceAtLeast(0) * 5.0
                BrinkInboxRefinement.Starred -> it.id in liked
            }
        }
        return if (sort == BrinkInboxSort.Newest) filtered.toList() else filtered.sortedWith(episodeOrder(sort)).toList()
    }

    fun sort(episodes: List<Episode>, sort: BrinkInboxSort): List<Episode> =
        if (sort == BrinkInboxSort.Newest) episodes else episodes.sortedWith(episodeOrder(sort))

    private fun episodeOrder(sort: BrinkInboxSort): Comparator<Episode> = when (sort) {
        BrinkInboxSort.Newest -> newest
        BrinkInboxSort.Oldest -> compareBy<Episode> { it.publishedAt <= 0 }.thenBy { it.publishedAt }.thenBy { it.id }
        BrinkInboxSort.Shortest -> compareBy<Episode> { it.durationSeconds <= 0 }.thenBy { it.durationSeconds }.thenBy { it.id }
        BrinkInboxSort.Longest -> compareByDescending<Episode> { it.durationSeconds }.thenBy { it.id }
    }

    /** Groups follow the sort too: with Oldest, the oldest day (or show) comes first; it used to stay newest first. */
    fun displayGroups(episodes: List<Episode>, grouping: BrinkInboxGrouping, today: LocalDate,
        zone: ZoneId, locale: Locale, sort: BrinkInboxSort = BrinkInboxSort.Newest,
        genres: Map<String, BrinkInboxFacet> = emptyMap()): List<InboxDayGroup> = when (grouping) {
        // Genres appear in first-appearance order for the chosen sort; shows without a genre go under Other.
        BrinkInboxGrouping.Genre -> episodes.groupBy { genres[it.showId] }.entries
            .sortedBy { it.key == null }
            .map { (genre, rows) -> InboxDayGroup("genre:${genre?.name ?: "other"}", genre?.label ?: "Other", rows) }
        BrinkInboxGrouping.Flat -> listOf(InboxDayGroup("flat", "", episodes))
        BrinkInboxGrouping.Show -> episodes.groupBy { it.showId }.entries
            .sortedWith(if (sort == BrinkInboxSort.Oldest) compareBy<Map.Entry<String, List<Episode>>> { group -> group.value.minOf { it.publishedAt } }.thenBy { it.key }
                else compareByDescending<Map.Entry<String, List<Episode>>> { group -> group.value.maxOf { it.publishedAt } }.thenBy { it.key })
            .map { (id, rows) -> InboxDayGroup(id, rows.first().showTitle, rows) }
        BrinkInboxGrouping.Day -> dayGroups(episodes, today, zone, locale, oldestFirst = sort == BrinkInboxSort.Oldest)
    }

    /** Calendar dates use the device zone (including DST); week starts follow its locale. */
    fun filter(episodes: List<Episode>, selected: String, priorityShows: Set<String>, today: LocalDate,
        zone: ZoneId, locale: Locale = Locale.getDefault()): List<Episode> {
        if (selected == "All") return episodes
        if (selected == "Priority") return episodes.filter { it.showId in priorityShows }
        val start = when (selected) {
            "Today" -> today
            "Yesterday" -> today.minusDays(1)
            "This week" -> today.with(java.time.temporal.TemporalAdjusters.previousOrSame(
                java.time.temporal.WeekFields.of(locale).firstDayOfWeek))
            else -> return episodes
        }.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = (if (selected == "Yesterday") today else today.plusDays(1))
            .atStartOfDay(zone).toInstant().toEpochMilli()
        return episodes.filter { it.publishedAt > 0 && it.publishedAt >= start && it.publishedAt < end }
    }

    internal const val CAROUSEL_LIMIT = 12
    private const val CAROUSEL_DIVERSITY_SLOTS = 3
    private const val CAROUSEL_LISTENING_LIMIT = 48
    private const val MIN_LISTENED_MS = 30_000L
    private const val AFFINITY_POINT_MS = 6L * 60 * 60 * 1000
    private const val PRIORITY_BOOST_MS = 2 * AFFINITY_POINT_MS
    private const val MAX_AFFINITY = 6
    private const val LISTENING_WINDOW_MS = 30L * 24 * 60 * 60 * 1000

    /** Count distinct episodes with real listening time, including episodes whose playheads were cleared. */
    fun carouselAffinity(history: List<ListeningEntry>, liked: Set<String>, followed: Set<String>,
        hiddenShows: Set<String>, nowMs: Long, showIdForEpisode: (String) -> String?): Map<String, Int> {
        val cutoff = (nowMs - LISTENING_WINDOW_MS).coerceAtLeast(1L)
        val recent = history.asSequence()
            .filter { it.listenedMs >= MIN_LISTENED_MS && it.lastPlayedAt in cutoff..nowMs }
            .sortedWith(compareByDescending<ListeningEntry> { it.lastPlayedAt }.thenBy { it.episodeId })
            .distinctBy(ListeningEntry::episodeId)
            .take(CAROUSEL_LISTENING_LIMIT)
        val scores = mutableMapOf<String, Int>()
        for (entry in recent) {
            val showId = showIdForEpisode(entry.episodeId) ?: continue
            if (showId == "local-files" || showId !in followed || showId in hiddenShows) continue
            val recency = if (nowMs - entry.lastPlayedAt <= NEW_RELEASE_WINDOW_MS) 2 else 1
            val like = if (entry.episodeId in liked) 1 else 0
            scores[showId] = (scores.getOrDefault(showId, 0) + recency + like).coerceAtMost(MAX_AFFINITY)
        }
        return scores
    }

    fun carouselEligible(id: String, completed: Set<String>, archived: Set<String>) =
        id !in completed && id !in archived

    /** Follow new arrivals at the front without pulling a listener away from a later card. */
    fun updatedCarouselAnchor(previous: List<Episode>, next: List<Episode>, centered: String?,
        source: BrinkCarouselSource): String? {
        if (source == BrinkCarouselSource.UpNext || next.isEmpty()) return centered
        val before = previous.maxByOrNull { it.publishedAt }
        if (centered != null && centered != previous.firstOrNull()?.id && centered != before?.id &&
            next.any { it.id == centered }) return centered
        val newest = next.maxBy { it.publishedAt }
        return if (before == null || newest.publishedAt > before.publishedAt) newest.id else centered
    }

    fun carouselSelectionIndex(ids: List<String>, playerEpisodeId: String?, centeredId: String?, currentItem: Int): Int? {
        if (ids.isEmpty()) return null
        val playerIndex = ids.indexOf(playerEpisodeId)
        if (playerIndex >= 0) return playerIndex
        val centeredIndex = ids.indexOf(centeredId)
        return if (centeredIndex >= 0) centeredIndex else currentItem.coerceIn(ids.indices)
    }

    /** A bounded affinity boost can surface a favorite, with the freshest release kept in the first two cards. */
    fun carousel(episodes: List<Episode>, completed: Set<String>,
        nowMs: Long = System.currentTimeMillis(), archived: Set<String> = emptySet(),
        hiddenShows: Set<String> = emptySet(), priorities: Set<String> = emptySet(),
        affinity: Map<String, Int> = emptyMap(),
        olderAlternatives: (Set<String>) -> Sequence<Episode> = { emptySequence() }, checkActive: () -> Unit = {},
        limit: Int = CAROUSEL_LIMIT): List<Episode> {
        val CAROUSEL_LIMIT = limit.coerceIn(1, BrinkInboxPolicy.CAROUSEL_LIMIT)
        val cutoff = (nowMs - NEW_RELEASE_WINDOW_MS).coerceAtLeast(1L)
        val releaseOrder = compareByDescending<Episode> { it.publishedAt }.thenBy { it.showId !in priorities }.thenBy { it.id }
        val order = if (affinity.isEmpty()) releaseOrder else compareByDescending<Episode> { episode ->
            // Apply boosts only inside the release window. Older releases can still fill diversity slots in date order.
            val listeningBoost = affinity.getOrDefault(episode.showId, 0).coerceIn(0, MAX_AFFINITY) * AFFINITY_POINT_MS
            val priorityBoost = if (episode.showId in priorities) PRIORITY_BOOST_MS else 0L
            val boost = if (episode.publishedAt >= cutoff) listeningBoost + priorityBoost else 0L
            episode.publishedAt - cutoff + boost
        }.then(releaseOrder)
        fun eligible(episode: Episode) = episode.publishedAt in 1..nowMs && episode.showId !in hiddenShows &&
            carouselEligible(episode.id, completed, archived)
        val ranked = ArrayList<Episode>(CAROUSEL_LIMIT)
        var freshest: Episode? = null
        for (episode in episodes) {
            checkActive()
            if (episode.publishedAt < cutoff || !eligible(episode)) continue
            if (freshest == null || releaseOrder.compare(episode, freshest) < 0) freshest = episode
            if (ranked.size == CAROUSEL_LIMIT && order.compare(episode, ranked.last()) >= 0) continue
            val insertion = ranked.indexOfFirst { order.compare(episode, it) < 0 }
            if (ranked.size == CAROUSEL_LIMIT) ranked.removeAt(ranked.lastIndex)
            ranked.add(if (insertion == -1) ranked.size else insertion, episode)
        }
        val lead = ranked.firstOrNull() ?: return ranked
        val reserved = freshest?.takeUnless { it.id == lead.id }
        if (reserved != null) {
            ranked.removeAll { it.id == reserved.id }
            ranked.add(1, reserved)
            if (ranked.size > CAROUSEL_LIMIT) ranked.removeAt(ranked.lastIndex)
        }
        val front = ranked.take(CAROUSEL_DIVERSITY_SLOTS + 1)
        if (front.groupingBy(Episode::showId).eachCount().values.none { it >= CAROUSEL_DIVERSITY_SLOTS }) return ranked

        val leading = listOfNotNull(lead, reserved)
        val leadingShows = leading.mapTo(HashSet(), Episode::showId)
        val alternativeLimit = CAROUSEL_DIVERSITY_SLOTS + 1 - leading.size
        val alternatives = ArrayList<Episode>(alternativeLimit)
        fun offer(episode: Episode) {
            checkActive()
            if (episode.showId in leadingShows || !eligible(episode)) return
            val previous = alternatives.indexOfFirst { it.showId == episode.showId }
            if (previous >= 0) {
                if (order.compare(episode, alternatives[previous]) >= 0) return
                alternatives.removeAt(previous)
            }
            val index = alternatives.indexOfFirst { order.compare(episode, it) < 0 }.takeUnless { it < 0 } ?: alternatives.size
            if (index >= alternativeLimit) return
            alternatives.add(index, episode)
            if (alternatives.size > alternativeLimit) alternatives.removeAt(alternatives.lastIndex)
        }
        episodes.forEach(::offer)
        if (alternatives.size < alternativeLimit) {
            val represented = alternatives.mapTo(leadingShows.toMutableSet(), Episode::showId)
            olderAlternatives(represented).forEach(::offer)
        }
        val inserted = (leading + alternatives).mapTo(HashSet(), Episode::id)
        return (leading.asSequence() + alternatives.asSequence() + ranked.asSequence().filterNot { it.id in inserted })
            .take(CAROUSEL_LIMIT).toList()
    }

    internal const val NEW_RELEASE_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    const val CONTINUE_RAIL_LIMIT = 8

    fun continueListening(resumes: Map<String, ListeningEntry>, completed: Set<String>, archived: Set<String>,
        currentId: String?, catalog: Map<String, Episode>, limit: Int? = null, checkActive: () -> Unit = {}): List<Episode> =
        continueListening(resumes, completed, archived, currentId, limit, catalog::get, checkActive)

    fun continueListening(resumes: Map<String, ListeningEntry>, completed: Set<String>, archived: Set<String>,
        currentId: String?, limit: Int?, preview: (String) -> Episode?, checkActive: () -> Unit): List<Episode> {
        require(limit == null || limit > 0)
        val newest = compareByDescending<ListeningEntry> { it.lastPlayedAt }.thenBy { it.episodeId }
        val eligible = resumes.values.asSequence().filter { entry ->
            checkActive()
            val id = entry.episodeId
            entry.positionMs > 0 && id != currentId && id !in completed && id !in archived
        }
        if (limit == null) return eligible.sortedWith(newest).mapNotNull { checkActive(); preview(it.episodeId) }.toList()
        val ranked = compareBy<Pair<ListeningEntry, Episode>, ListeningEntry>(newest) { it.first }
        val top = java.util.PriorityQueue(limit, ranked.reversed())
        for (entry in eligible) {
            if (top.size == limit && newest.compare(entry, checkNotNull(top.peek()).first) >= 0) continue
            val episode = preview(entry.episodeId) ?: continue
            if (top.size == limit) top.poll()
            top.add(entry to episode)
        }
        return top.sortedWith(ranked).map { it.second }
    }

    fun groups(episodes: List<Episode>, today: LocalDate, zone: ZoneId, locale: Locale = Locale.getDefault()): List<InboxDayGroup> {
        return dayGroups(episodes.sortedWith(newest), today, zone, locale)
    }

    private fun dayGroups(episodes: List<Episode>, today: LocalDate, zone: ZoneId, locale: Locale, oldestFirst: Boolean = false): List<InboxDayGroup> {
        val dated = linkedMapOf<LocalDate, MutableList<Episode>>()
        val earlier = mutableListOf<Episode>()
        episodes.forEach { episode ->
            val date = episode.publishedAt.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            if (date == null) earlier += episode else dated.getOrPut(date) { mutableListOf() } += episode
        }
        val groups = (if (oldestFirst) dated.entries.sortedBy { it.key } else dated.entries.sortedByDescending { it.key }).map { (date, rows) ->
            val label = when {
                date == today -> "Today"
                date == today.minusDays(1) -> "Yesterday"
                // The rest of the last week reads as the weekday, as on iPhone.
                date.isAfter(today.minusDays(7)) && !date.isAfter(today) ->
                    date.format(DateTimeFormatter.ofPattern("EEEE", locale))
                else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE, d MMM" else "d MMM yyyy", locale))
            }
            InboxDayGroup(date.toString(), label, rows)
        }
        return groups + if (earlier.isNotEmpty()) listOf(InboxDayGroup("earlier", "Earlier releases", earlier)) else emptyList()
    }
}

/** Rotate a small batch across visits, even when a publisher fails. Times use elapsed realtime. */
internal class BrinkHomeReleaseChecks {
    private val attempted = mutableMapOf<String, Long>()
    private var cursor = 0
    private var lastBatch: Long? = null

    fun clear() {
        attempted.clear()
        cursor = 0
        lastBatch = null
    }

    // A cancelled Home visit can leave some selected feeds untouched.
    fun recordAttempt(id: String, now: Long) {
        attempted[id] = now
    }

    fun take(state: BrinkState, refreshed: Map<String, Long>, now: Long, metered: Boolean): List<String> {
        if (state.shows.isEmpty() || lastBatch?.let { now - it < 60_000L } == true) return emptyList()
        val interval = if (metered) 900_000L else 300_000L
        val limit = if (metered) 2 else 6
        attempted.keys.retainAll(state.followed)
        val batch = ArrayList<String>(limit)
        repeat(state.shows.size) {
            cursor %= state.shows.size
            val show = state.shows[cursor++]
            if (show.feedUrl.isBlank() || !eligible(state, show.id)) return@repeat
            val last = maxOf(attempted[show.id] ?: -interval, refreshed[show.id] ?: -interval)
            if (now - last >= interval) {
                lastBatch = now
                batch.add(show.id)
                if (batch.size == limit) return batch
            }
        }
        return batch
    }

    companion object {
        fun enabled(state: BrinkState): Boolean {
            val inbox = state.librarySettings.inbox
            return state.loaded && !state.restoring && !state.loadFailed && !state.refreshing &&
                state.librarySettings.backgroundRefresh && inbox.carouselVisible && inbox.carouselSource != BrinkCarouselSource.UpNext
        }

        fun eligible(state: BrinkState, id: String): Boolean =
            enabled(state) && id != "local-files" && id in state.followed &&
                id !in state.librarySettings.inbox.hiddenShows && id !in state.loadingShows
    }
}
