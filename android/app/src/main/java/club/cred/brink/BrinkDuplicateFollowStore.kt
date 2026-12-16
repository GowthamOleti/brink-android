package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Storage side of folding a feed followed twice (decisions in [BrinkDuplicateFollowMerge]). Planning reads one show's
 * episode keys at a time; [apply] then moves the state and drops the follows in one transaction, so a crash leaves
 * either the old library or the merged one, never half of each. Every move is a normal edit of its store: Google sync
 * stamps and publishes it like a listener's own change, and a second phone doing the same move converges on it.
 *
 * Up Next while a session is loaded belongs to the playback service, which would overwrite a queue written under it.
 * Its moves are recorded in a small device-local journal in the same transaction, and the view model replaces those
 * items through the media controller and then settles the journal. Until then nothing is lost: the queued episodes
 * still resolve from the catalog, and the journal is retried on every launch.
 */
internal class BrinkDuplicateFollowStore(context: Context, private val downloads: BrinkDownloads) {
    private val app = context.applicationContext
    private val native by lazy { BrinkStorage.preferences(app, "brink-native") }

    /** Who holds Up Next while the merge runs: nobody (a saved queue), the loaded session, or not yet known. */
    enum class Timeline { Detached, Active, Unavailable }

    sealed interface Outcome {
        data object Merged : Outcome
        /** Nothing was written; the feed is tried again on a later launch. */
        data class Deferred(val reason: String) : Outcome
    }

    /** Episodes with any listening state: what a dropped copy may not keep without a matching kept episode. */
    fun statefulIds(): Set<String> = BrinkStorage.transaction(app) {
        HashSet<String>().apply {
            addAll(BrinkStorage.stringSet(app, "brink-native", "liked"))
            val progress = BrinkProgress(app).snapshot()
            addAll(progress.completed); addAll(progress.resumes.keys); progress.history.mapTo(this) { it.episodeId }
            addAll(BrinkArchiveStore(app).snapshot())
            BrinkBookmarksStore(app).snapshot().mapTo(this) { it.episodeId }
            val playlists = JSONArray(native.getString("playlists", "[]"))
            for (index in 0 until playlists.length()) {
                val episodes = playlists.getJSONObject(index).getJSONArray("episodes")
                for (at in 0 until episodes.length()) add(episodes.getString(at))
            }
            val playback = BrinkPlaybackStore(app).snapshot()
            addAll(playback.queue); playback.currentId?.let(::add)
            addAll(downloads.recordedIds())
        }
    }

    /**
     * Reads the kept copy's episode keys and each dropped copy's stateful ones, one show per transaction, and decides.
     * Null when a copy's saved record is missing (a show still being saved): the feed waits for a later launch.
     */
    fun plan(merge: BrinkFeedIdentity.DuplicateFollow, checkCurrent: () -> Unit = {}): BrinkDuplicateFollowMerge.Decision? {
        if ((listOf(merge.keep) + merge.drop).any { !BrinkCatalogStore.containsShow(app, it) }) return null
        val stateful = statefulIds()
        val kept = BrinkDuplicateFollowMerge.KeptEpisodes()
        BrinkStorage.transaction(app) {
            BrinkCatalogStore.browseKeys(app, merge.keep, checkCurrent).forEach { kept.add(BrinkDuplicateFollowMerge.EpisodeKey.of(it)) }
        }
        val dropped = merge.drop.associateWith { id ->
            BrinkStorage.transaction(app) {
                BrinkCatalogStore.browseKeys(app, id, checkCurrent).filter { it.id in stateful }
                    .map(BrinkDuplicateFollowMerge.EpisodeKey::of).toList()
            }
        }
        return BrinkDuplicateFollowMerge.decide(merge.keep, dropped, kept)
    }

    /**
     * Moves one feed's state onto the kept copy and unfollows the dropped copies. Must run on the persistence executor
     * inside its transaction. Everything that could make the merge unsafe is checked again here, against durable state,
     * before the first write: the follows, state added since planning, the current episode and running downloads.
     */
    fun apply(plan: BrinkDuplicateFollowMerge.FeedPlan, timeline: Timeline): Outcome = BrinkStorage.transaction(app) {
        // An automatic fold, not the listener's edit: it must not win sync conflicts over newer edits elsewhere.
        BrinkStorage.keepSyncEditTimes(app)
        val followed = BrinkStorage.stringSet(app, "brink-native", "followed")
        // The local zero-followed guard: never drop a copy unless the keeper is still followed. A dropped copy may
        // already be unfollowed (another phone's merge arrived by sync); its state still moves.
        if (plan.keep !in followed) return@transaction Outcome.Deferred("follows changed")
        val stateful = statefulIds()
        for (drop in plan.drop) for (id in BrinkCatalogStore.episodeIds(app, drop)) {
            if (id in stateful && id !in plan.moves && id !in plan.shared) return@transaction Outcome.Deferred("new state on $drop")
        }
        if (plan.moves.values.any { !BrinkCatalogStore.containsEpisode(app, it, excludeLocalFiles = false) })
            return@transaction Outcome.Deferred("kept episode missing")
        val playback = BrinkPlaybackStore(app).snapshot()
        // The playing (or paused) episode is owned by the playback service; re-keying it under the service would split
        // its progress between two IDs. The feed waits until the listener moves on.
        if (playback.currentId in plan.moves) return@transaction Outcome.Deferred("current episode")
        val queued = playback.queue.filter { it in plan.moves }
        if (queued.isNotEmpty() && when (timeline) {
                Timeline.Detached -> playback.currentId != null
                Timeline.Active -> playback.currentId == null
                Timeline.Unavailable -> true
            }) return@transaction Outcome.Deferred("Up Next unavailable")
        // A running transfer can't be re-keyed safely; decide every download before writing anything.
        val repoints = plan.moves.mapValues { (from, to) -> downloads.repointPlan(from, to) }
        if (BrinkDownloads.Repoint.Busy in repoints.values) return@transaction Outcome.Deferred("download in progress")

        for ((from, to) in plan.moves) {
            if (repoints[from] == BrinkDownloads.Repoint.Rekey || repoints[from] == BrinkDownloads.Repoint.MoveFile)
                check(downloads.repoint(from, to, plan.keep) == repoints[from]) { "A download changed during the merge" }
            downloads.moveSuppression(from, to)
        }
        moveEpisodeState(plan.moves)
        if (queued.isNotEmpty()) {
            if (playback.currentId == null) BrinkPlaybackStore(app).detachedQueue(BrinkDuplicateFollowMerge.moveQueue(playback.queue, null, plan.moves))
            else saveQueueMoves(queueMoves() + queued.associateWith { plan.moves.getValue(it) })
        }
        val settingsStore = BrinkLibrarySettingsStore(app)
        val settings = settingsStore.snapshot()
        val edit = BrinkDuplicateFollowMerge.followEdit(followed, settings.followedAt, settings.customOrder,
            listOf(BrinkFeedIdentity.DuplicateFollow(plan.keep, plan.drop)))
        check(native.commitChanges { putStringSet("followed", edit.followed) })
        if (edit.followedAt != settings.followedAt || edit.order != settings.customOrder)
            settingsStore.save(settings.copy(followedAt = edit.followedAt, customOrder = edit.order))
        BrinkLinkedLibrary.repointLocal(app, emptyMap(), plan.drop.associateWith { plan.keep })
        Outcome.Merged
    }

    /**
     * Likes, played marks, positions, History, bookmarks with their notes and folders, archive choices and manual
     * playlists, re-keyed. Each store is read and written once and only when something moves. Idempotent.
     */
    internal fun moveEpisodeState(moves: Map<String, String>) = BrinkStorage.transaction(app) {
        if (moves.isEmpty()) return@transaction
        val liked = BrinkStorage.stringSet(app, "brink-native", "liked")
        val likes = BrinkDuplicateFollowMerge.moveIds(liked, moves)
        if (likes !== liked) check(native.commitChanges { putStringSet("liked", likes) })
        val progress = BrinkProgress(app)
        val before = progress.snapshot()
        if (BrinkDuplicateFollowMerge.moveProgress(before, moves) !== before) progress.update { BrinkDuplicateFollowMerge.moveProgress(it, moves) }
        val bookmarks = BrinkBookmarksStore(app)
        BrinkDuplicateFollowMerge.moveBookmarks(bookmarks.snapshot(), moves)?.let(bookmarks::applyMoves)
        val playlists = JSONArray(native.getString("playlists", "[]"))
        var playlistsMoved = false
        for (index in 0 until playlists.length()) {
            val row = playlists.getJSONObject(index)
            val episodes = row.getJSONArray("episodes").let { rows -> List(rows.length(), rows::getString) }
            val moved = BrinkDuplicateFollowMerge.moveOrdered(episodes, moves)
            if (moved !== episodes) { row.put("episodes", JSONArray(moved)); playlistsMoved = true }
        }
        if (playlistsMoved) check(native.commitChanges { putString("playlists", playlists.toString()) })
        BrinkArchiveStore(app).moveEntries(moves)
        BrinkLinkedLibrary.repointLocal(app, moves, emptyMap())
    }

    /** Up Next moves still waiting for the playback service (dropped episode → kept episode). */
    fun queueMoves(): Map<String, String> = BrinkStorage.transaction(app) {
        val raw = BrinkStorage.read(app, QUEUE_MOVES) ?: return@transaction emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@transaction emptyMap()
        json.keys().asSequence().associateWith { json.getString(it) }
    }

    private fun saveQueueMoves(moves: Map<String, String>) {
        if (moves.isEmpty()) BrinkStorage.removeCollectionRecord(app, QUEUE_MOVES)
        else BrinkStorage.write(app, QUEUE_MOVES, JSONObject(moves.entries.take(MAX_QUEUE_MOVES).associate { it.key to it.value }).toString())
    }

    /** With no session loaded, the saved queue is rewritten directly. False when a session owns Up Next. */
    fun settleDetachedQueue(): Boolean = BrinkStorage.transaction(app) {
        BrinkStorage.keepSyncEditTimes(app)
        val moves = queueMoves()
        if (moves.isEmpty()) return@transaction true
        val store = BrinkPlaybackStore(app)
        val playback = store.snapshot()
        if (playback.currentId != null) return@transaction false
        val queue = BrinkDuplicateFollowMerge.moveQueue(playback.queue, null, moves)
        if (queue != playback.queue) store.detachedQueue(queue)
        settled(moves.keys)
        true
    }

    /**
     * After the controller replaced the queued items, keeps only moves the saved timeline still references (the
     * service may not have saved yet, or the listener started a dropped episode meanwhile). A settled move also re-runs
     * the state move for its episode, so anything the service recorded under the old ID in between joins the kept one.
     */
    fun settleQueue() = BrinkStorage.transaction(app) {
        BrinkStorage.keepSyncEditTimes(app)
        val moves = queueMoves()
        if (moves.isEmpty()) return@transaction
        val playback = BrinkPlaybackStore(app).snapshot()
        val referenced = (playback.queue + listOfNotNull(playback.currentId)).filterTo(HashSet()) { it in moves }
        settled(moves.keys - referenced)
    }

    private fun settled(ids: Set<String>) {
        val moves = queueMoves().filterKeys { it in ids }
        moveEpisodeState(moves)
        saveQueueMoves(queueMoves() - ids)
    }

    private companion object {
        /** Device-local, like queue history: other phones re-key their own queue when they run the same merge. */
        const val QUEUE_MOVES = "collections-v1/duplicate-follows/queue"
        const val MAX_QUEUE_MOVES = 4_000
    }
}
