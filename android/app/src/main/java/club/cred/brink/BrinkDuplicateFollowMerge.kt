package club.cred.brink

import java.util.Locale

/**
 * The decisions behind folding one feed followed under several show IDs into a single follow (see
 * [BrinkFeedIdentity.duplicateFollows]). Everything here is pure so it can be tested; the view model reads the catalog
 * one show at a time, asks these functions what to do, and applies the answer in one storage transaction.
 *
 * Episode IDs are a hash of the show's feed URL spelling and the episode's guid, so copies spelled differently hold the
 * same episode under different IDs. Listening state (likes, progress, bookmarks, downloads, Up Next) is keyed by those
 * IDs, so a dropped copy's state has to be re-keyed onto the kept copy's episodes before the copy can be unfollowed.
 */
internal object BrinkDuplicateFollowMerge {
    /** What matching needs from a saved episode: its ID and the publisher's identity for it. */
    data class EpisodeKey(val id: String, val guid: String, val audio: String, val title: String, val publishedAt: Long) {
        companion object {
            fun of(key: BrinkEpisodeBrowseKey) = EpisodeKey(key.id, key.guid, key.audio, key.title, key.publishedAt)
        }
    }

    /** How a dropped copy's episode was found on the kept copy, strongest first. */
    enum class Tier { SameId, Guid, Audio, TitleAndDate }

    sealed interface Match {
        data class Found(val id: String, val tier: Tier) : Match
        /** More than one kept episode carries this identity, so picking one could attach state to the wrong episode. */
        data object Ambiguous : Match
        data object Missing : Match
    }

    /**
     * The kept copy's episodes by identity, built while its saved rows stream past. Only IDs and short keys are held,
     * never episode bodies, so a long feed costs a few hundred kilobytes for the length of one merge.
     */
    class KeptEpisodes {
        val ids = HashSet<String>()
        private val byGuid = HashMap<String, String>()
        private val byAudio = HashMap<String, String>()
        private val byTitle = HashMap<String, String>()
        /** Every kept ID behind a key two kept episodes share (prefix + key), for telling copies from collisions. */
        private val ambiguous = HashMap<String, MutableSet<String>>()
        /**
         * A hash of each kept episode's guid, audio and title keys, equal for one episode saved twice. Only episodes
         * with an audio URL get one: without it, a shared guid or title is too little to call two rows one episode.
         */
        private val signatures = HashMap<String, Int>()

        fun add(episode: EpisodeKey) {
            ids += episode.id
            audioKey(episode.audio)?.let { audio ->
                signatures[episode.id] = listOf(guidKey(episode.guid), audio, titleKey(episode)).hashCode()
            }
            guidKey(episode.guid)?.let { put(byGuid, "g:", it, episode.id) }
            audioKey(episode.audio)?.let { put(byAudio, "a:", it, episode.id) }
            titleKey(episode)?.let { put(byTitle, "t:", it, episode.id) }
        }

        private fun put(map: HashMap<String, String>, prefix: String, key: String, id: String) {
            val previous = map.putIfAbsent(key, id)
            if (previous != null && previous != id) ambiguous.getOrPut(prefix + key) { linkedSetOf(previous) } += id
        }

        /**
         * The kept copy can hold one publisher episode twice under two IDs (an older ID scheme beside the current
         * one), with the same guid, audio and title. That is one episode, not a collision: the smallest ID takes the
         * state, so every phone picks the same row. Lenny's Podcast stayed followed twice over one such pair. Keys
         * shared by episodes that differ anywhere stay ambiguous.
         */
        private fun resolve(key: String): Match {
            val candidates = ambiguous.getValue(key)
            val shapes = candidates.mapTo(HashSet()) { signatures[it] }
            return if (shapes.size == 1 && null !in shapes) Match.Found(candidates.min(), Tier.Guid)
            else Match.Ambiguous
        }

        /**
         * The guid is the publisher's own episode identity and wins. Without one (or when the kept copy has no episode
         * with it) the enclosure URL is compared, spelled the way [BrinkFeedIdentity] compares feeds. Title and date
         * are a last resort. A key two different kept episodes share is ambiguous and stops the search rather than
         * guessing.
         */
        fun match(episode: EpisodeKey): Match {
            if (episode.id in ids) return Match.Found(episode.id, Tier.SameId)
            guidKey(episode.guid)?.let { key ->
                if ("g:$key" in ambiguous) return resolve("g:$key").let { if (it is Match.Found) it.copy(tier = Tier.Guid) else it }
                byGuid[key]?.let { return Match.Found(it, Tier.Guid) }
            }
            audioKey(episode.audio)?.let { key ->
                if ("a:$key" in ambiguous) return resolve("a:$key").let { if (it is Match.Found) it.copy(tier = Tier.Audio) else it }
                byAudio[key]?.let { return Match.Found(it, Tier.Audio) }
            }
            titleKey(episode)?.let { key ->
                if ("t:$key" in ambiguous) return resolve("t:$key").let { if (it is Match.Found) it.copy(tier = Tier.TitleAndDate) else it }
                byTitle[key]?.let { return Match.Found(it, Tier.TitleAndDate) }
            }
            return Match.Missing
        }
    }

    private val whitespace = Regex("\\s+")
    internal fun guidKey(guid: String): String? = guid.trim().takeIf { it.isNotEmpty() }
    internal fun audioKey(audio: String): String? = BrinkFeedIdentity.key(audio)
    internal fun titleKey(episode: EpisodeKey): String? {
        if (episode.publishedAt <= 0) return null
        val title = episode.title.trim().replace(whitespace, " ").lowercase(Locale.ROOT)
        if (title.isEmpty() || title == "untitled episode") return null
        return "$title|${episode.publishedAt}"
    }

    /**
     * One feed's merge: [moves] re-keys each stateful dropped episode (from → to, never to itself) and [shared] holds
     * stateful dropped episodes whose ID the kept copy already has, which need no move.
     */
    data class FeedPlan(val keep: String, val drop: List<String>, val moves: Map<String, String>, val shared: Set<String>)

    sealed interface Decision {
        data class Merge(val plan: FeedPlan) : Decision
        /** The episode whose state could not be placed on the kept copy; the whole feed stays followed as it is. */
        data class LeaveAlone(val episodeId: String, val reason: Match) : Decision
    }

    /**
     * Whether refreshing the kept copy's feed could turn [decision] into a merge. Copies are refreshed apart, so the
     * kept one can lag the dropped one by a few new episodes; when a liked or played one of those is missing on the
     * keeper, the feed was left followed twice for good (Lenny's Podcast: 372 episodes against 374). An ambiguous
     * match is the feed's own data and a refresh won't change it.
     */
    fun refreshKeeperFirst(decision: Decision?): Boolean =
        decision is Decision.LeaveAlone && decision.reason == Match.Missing

    /**
     * Decides whether a feed can be merged. [stateful] holds, for each dropped copy, its episodes that carry listening
     * state. Every one must land on exactly one kept episode, or nothing is merged: an unfollowed copy would otherwise
     * keep that state off the show page. Two stateful episodes of one copy landing on the same kept episode by title
     * and date alone is treated as ambiguous too, since a guid or an audio URL would have told them apart.
     */
    fun decide(keep: String, stateful: Map<String, List<EpisodeKey>>, kept: KeptEpisodes): Decision {
        val moves = LinkedHashMap<String, String>()
        val shared = HashSet<String>()
        for ((_, episodes) in stateful) {
            val byTitle = HashMap<String, String>()
            for (episode in episodes) {
                when (val match = kept.match(episode)) {
                    is Match.Found -> {
                        if (match.tier == Tier.SameId) { shared += episode.id; continue }
                        if (match.tier == Tier.TitleAndDate) {
                            val other = byTitle.putIfAbsent(match.id, episode.id)
                            if (other != null && other != episode.id) return Decision.LeaveAlone(episode.id, Match.Ambiguous)
                        }
                        // The same ID on two dropped copies is one episode: it moves once.
                        val previous = moves.putIfAbsent(episode.id, match.id)
                        if (previous != null && previous != match.id) return Decision.LeaveAlone(episode.id, Match.Ambiguous)
                    }
                    else -> return Decision.LeaveAlone(episode.id, match)
                }
            }
        }
        // Targets are always the kept copy's own IDs and a kept ID is never moved (it matches as SameId), so no ID is
        // both a source and a target and the moves can be applied in any order.
        return Decision.Merge(FeedPlan(keep, stateful.keys.toList(), moves, shared))
    }

    // State moves. Each is idempotent: run again over its own output it changes nothing, so a retry after a crash or
    // a second phone making the same move cannot double anything.

    /** [ids] with each moved ID replaced by its target. Returns the same instance when nothing moved. */
    fun moveIds(ids: Set<String>, moves: Map<String, String>): Set<String> {
        if (moves.isEmpty() || ids.none(moves::containsKey)) return ids
        val result = LinkedHashSet<String>(ids.size)
        for (id in ids) result += moves[id] ?: id
        return result
    }

    /** An ordered list re-keyed in place; an episode now listed twice keeps its first place. */
    fun moveOrdered(ids: List<String>, moves: Map<String, String>): List<String> {
        if (moves.isEmpty() || ids.none(moves::containsKey)) return ids
        val seen = HashSet<String>(ids.size)
        return ids.mapNotNull { id -> (moves[id] ?: id).takeIf(seen::add) }
    }

    /** Up Next keeps its order and never lists the current episode, which the playback snapshot also rejects. */
    fun moveQueue(queue: List<String>, current: String?, moves: Map<String, String>): List<String> {
        val moved = moveOrdered(queue, moves)
        return if (current != null && current in moved) moved.filter { it != current } else moved
    }

    /**
     * Saved positions, played marks and History re-keyed. When both copies hold a position for one episode, the more
     * recently played one wins and their listened time adds up (each copy's time was real listening). History keeps one
     * row per episode, at its most recent place.
     */
    fun moveProgress(snapshot: ListeningSnapshot, moves: Map<String, String>): ListeningSnapshot {
        if (moves.isEmpty()) return snapshot
        val touched = moves.keys.any { it in snapshot.resumes || it in snapshot.completed } ||
            snapshot.history.any { it.episodeId in moves }
        if (!touched) return snapshot
        val resumes = LinkedHashMap(snapshot.resumes)
        val merged = HashSet<String>()
        for ((from, to) in moves) {
            val moved = resumes.remove(from) ?: continue
            val kept = resumes[to]
            resumes[to] = if (kept == null) moved.copy(episodeId = to) else {
                val newer = if (moved.lastPlayedAt > kept.lastPlayedAt) moved else kept
                newer.copy(episodeId = to, listenedMs = BrinkProgressPolicy.plus(kept.listenedMs, moved.listenedMs))
            }
            merged += to
        }
        val seen = HashSet<String>()
        val history = snapshot.history.mapNotNull { entry ->
            val id = moves[entry.episodeId] ?: entry.episodeId
            if (!seen.add(id)) null
            else if (id in merged) resumes[id] ?: entry.copy(episodeId = id)
            else if (id != entry.episodeId) entry.copy(episodeId = id)
            else entry
        }
        return snapshot.copy(history = history, resumes = resumes, completed = moveIds(snapshot.completed, moves))
    }

    /** A moved bookmark and where its folder membership goes. */
    data class BookmarkMove(val from: Bookmark, val to: Bookmark)
    data class BookmarkPlan(val rows: List<Bookmark>, val moved: List<BookmarkMove>)

    /**
     * Bookmarks re-keyed in place. A bookmark at the same moment of the same episode on both copies is one bookmark
     * when its note and excerpt match; when they differ the moved one shifts a millisecond later so neither note is
     * lost (a bookmark is identified by its episode and position everywhere, sync included).
     */
    fun moveBookmarks(rows: List<Bookmark>, moves: Map<String, String>): BookmarkPlan? {
        if (moves.isEmpty() || rows.none { it.episodeId in moves }) return null
        val taken = rows.filter { it.episodeId !in moves }.mapTo(HashSet()) { it.episodeId to it.positionMs }
        val byKey = rows.filter { it.episodeId !in moves }.associateBy { it.episodeId to it.positionMs }.toMutableMap()
        val result = ArrayList<Bookmark>(rows.size)
        val moved = ArrayList<BookmarkMove>()
        for (row in rows) {
            val to = moves[row.episodeId]
            if (to == null) { result += row; continue }
            val same = byKey[to to row.positionMs]
            if (same != null && same.note == row.note && same.excerpt == row.excerpt) {
                moved += BookmarkMove(row, same)
                continue
            }
            var position = row.positionMs
            while (!taken.add(to to position)) position++
            val placed = row.copy(episodeId = to, positionMs = position)
            byKey[to to position] = placed
            result += placed
            moved += BookmarkMove(row, placed)
        }
        return BookmarkPlan(result, moved)
    }

    /**
     * The kept episode's archive entry after a dropped copy's entry joins it. The archive choice (archived, kept from
     * the episode limit, waiting for deletion) is the more recent of the two decisions; dates take the earliest first
     * sighting and the latest activity.
     */
    fun mergeArchive(kept: BrinkArchiveEntry?, moved: BrinkArchiveEntry, to: String): BrinkArchiveEntry {
        if (kept == null) return moved.copy(id = to)
        val choice = if (moved.interaction > kept.interaction) moved else kept
        return BrinkArchiveEntry(to, archived = choice.archived, seen = minOf(kept.seen, moved.seen),
            completed = maxOf(kept.completed, moved.completed), played = maxOf(kept.played, moved.played),
            downloaded = maxOf(kept.downloaded, moved.downloaded), interaction = maxOf(kept.interaction, moved.interaction),
            excludeLimit = choice.excludeLimit, pendingDelete = choice.pendingDelete)
    }

    /** The follow edit: copies dropped, the earliest follow date and a custom-order slot moved to the kept copy. */
    data class FollowEdit(val followed: Set<String>, val followedAt: Map<String, Long>, val order: List<String>)

    /**
     * Applies [merges] to the saved follow list. A merge whose kept copy is no longer followed is skipped, so this can
     * never leave a feed with no followed copy, even if the listener unfollowed the keeper while the merge was planned.
     */
    fun followEdit(followed: Set<String>, followedAt: Map<String, Long>, order: List<String>,
        merges: List<BrinkFeedIdentity.DuplicateFollow>): FollowEdit {
        var dates = followedAt
        var ordered = order
        val removed = HashSet<String>()
        for (merge in merges) {
            if (merge.keep !in followed) continue
            val drop = merge.drop.filter { it in followed && it != merge.keep }
            if (drop.isEmpty()) continue
            (listOf(merge.keep) + drop).mapNotNull { dates[it] }.minOrNull()?.let { dates = dates + (merge.keep to it) }
            if (merge.keep !in ordered) ordered.indexOfFirst { it in drop }.takeIf { it >= 0 }?.let { at ->
                ordered = ordered.toMutableList().apply { set(at, merge.keep) }
            }
            removed += drop
        }
        if (removed.isEmpty()) return FollowEdit(followed, followedAt, order)
        return FollowEdit(followed - removed, dates - removed, ordered.filterNot { it in removed })
    }

    /**
     * The zero-followed guard for a sync merge. Two phones that each folded a duplicate before their show headers
     * agreed can keep different copies: one drops X and keeps Y, the other drops Y and keeps X, and a three-way merge
     * of the follow list takes both removals. When both sides still follow a feed under some copy but the merge would
     * follow it under none, every copy either side kept is followed again. The next cleanup on each phone then picks
     * the same keeper from the merged (now shared) headers and moves the state, so the phones converge instead of
     * unfollowing the feed. A feed one side unfollowed entirely is a real unfollow and stays unfollowed.
     */
    fun guardFollowed(local: Set<String>, remote: Set<String>, merged: Set<String>, identity: (String) -> String?): Set<String> {
        val mergedFeeds = merged.mapNotNullTo(HashSet()) { identity(it) }
        fun byFeed(ids: Set<String>) = ids.groupBy { identity(it) }.filterKeys { it != null }
        val localFeeds = byFeed(local)
        val remoteFeeds = byFeed(remote)
        var result = merged
        for ((feed, mine) in localFeeds) {
            val theirs = remoteFeeds[feed] ?: continue
            if (feed in mergedFeeds) continue
            result = result + mine + theirs
        }
        return result
    }
}
