package club.cred.brink

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Durable projection and outbox for the shared library. Drive still stores recovery versions. */
internal object BrinkLinkedLibrary {
    private const val CHUNK = 36 * 1024
    private const val MAX_QUEUE = 2 * 1024 * 1024
    private const val MAX_OUTBOX = 20
    private const val SEED_TIME = "2000-01-01T00:00:00.000Z"
    /** Marks a feed-identity entry among wire keys in [Pass.captureRemovals]; no wire key starts with a NUL. */
    private const val IDENTITY = "\u0000identity:"
    private val timestamp = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    private val generation = AtomicLong()

    // Media hosts may bind the playback service without starting any activity.
    @Volatile internal var service = java.lang.ref.WeakReference<BrinkPlaybackService>(null)

    fun invalidate() { generation.incrementAndGet(); BrinkLiveChannel.credentialsChanged() }

    /** True asks a background worker to retry a transient failure or unfinished page. */
    suspend fun synchronize(context: Context, model: BrinkViewModel? = null, queueOnly: Boolean = false, positionId: String? = null): Boolean = BrinkDriveBackup.mutex.withLock {
        if (!BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED || !BrinkGoogleSyncClient.available || model?.canCheckCloud == false ||
            BrinkGoogleSync.recoveringOnSignIn(context)) return@withLock false
        if (model == null && withContext(Dispatchers.IO) {
            BrinkStorage.googleSyncState(context).owner == null &&
                BrinkStorage.preferences(context, "brink-linked-sync-owner").getString("account", null) == null
        }) return@withLock false
        val lease = generation.get()
        val epoch = BrinkStorage.restoreEpoch()
        val coroutine = currentCoroutineContext()
        fun checkCurrent() {
            coroutine.ensureActive()
            if (generation.get() != lease || epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring)
                throw CancellationException("The account or library changed")
        }
        try {
            val email = BrinkGoogleAccounts.email(context) ?: return@withLock false
            val session = withContext(Dispatchers.IO) {
                BrinkGoogleSyncSessionStore.read(context)?.takeIf { it.email.equals(email, true) && it.expiresAt > Instant.now() }
            } ?: return@withLock false
            // The same guard as Drive sync: a library another Google account owns is never shared into this one.
            withContext(Dispatchers.IO) { BrinkGoogleSync.checkOwner(context, email, session.userId) }
            val link = BrinkGoogleSyncClient.linkedLibrary(session)
            val scope = link ?: "google:${session.userId}"
            checkCurrent()
            withContext(Dispatchers.IO) {
                BrinkStorage.linkedLibrary(context) { db ->
                    checkCurrent()
                    requireLocalOwner(context, session.userId)
                    Pass(context, db, scope).capture(queueOnly, positionId)
                }
            }
            repeat(12) {
                checkCurrent()
                val request = withContext(Dispatchers.IO) {
                    BrinkStorage.linkedLibrary(context) { db ->
                        val store = Pass(context, db, scope)
                        JSONObject().put("cursor", store.cursor()).put("mutations", store.pending())
                            .put("deviceID", BrinkGoogleSyncSessionStore.deviceId(context)).put("limit", 100)
                    }
                }
                val reply = if (link == null) BrinkGoogleSyncClient.exchangeGoogleLibrary(session, request)
                    else BrinkGoogleSyncClient.exchangeLibrary(session, link, request)
                checkCurrent()
                withContext(Dispatchers.IO) {
                    BrinkStorage.linkedLibrary(context) { db ->
                        checkCurrent()
                        val pass = Pass(context, db, scope)
                        pass.capture(queueOnly) // Preserve commits made while the request was in flight.
                        pass.apply(reply, request.getJSONArray("mutations"))
                    }
                }
                if (model != null && reply.getJSONArray("changes").length() > 0) model.refreshLinkedLibrary()
                if (!reply.getBoolean("hasMore")) {
                    val drained = withContext(Dispatchers.IO) {
                        BrinkStorage.linkedLibrary(context) { db -> Pass(context, db, scope).pending().length() == 0 }
                    }
                    if (drained) {
                        applyPendingQueue(context, model, scope, ::checkCurrent)
                        return@withLock false
                    }
                }
            }
            true
        } catch (cancelled: CancellationException) {
            if (!coroutine.isActive) throw cancelled
            false
        } catch (failure: BrinkGoogleSyncHttp) {
            failure.status == 409 || failure.status == 429 || failure.status >= 500
        } catch (_: java.io.IOException) {
            true
        } catch (_: Exception) {
            // Cursor and outstanding mutations are durable. Leave authentication and data errors to foreground sync.
            false
        }
    }

    // A Drive-free linked profile still needs an ownership fence. Account signing out is not a
    // request to upload that same device library into a different person's cloud partition.
    internal fun requireLocalOwner(context: Context, userId: String) {
        require(userId.isNotBlank() && userId.length <= 128)
        val prefs = BrinkStorage.preferences(context, "brink-linked-sync-owner")
        val stored = prefs.getString("account", null)
        check(stored == null || stored == userId) { "A different Brink account owns this local library" }
        if (stored == null) check(prefs.commitChanges { putString("account", userId) })
    }

    private suspend fun applyPendingQueue(context: Context, model: BrinkViewModel?, scope: String, checkCurrent: () -> Unit) {
        val pending = withContext(Dispatchers.IO) {
            BrinkStorage.linkedLibrary(context) { db -> Pass(context, db, scope).pendingQueue() }
        } ?: return
        checkCurrent()
        val applied = withContext(Dispatchers.Main.immediate) {
            checkCurrent()
            val player = service.get()
            when {
                player != null -> player.applyLinkedQueue(pending, checkCurrent)
                model != null -> model.applyLinkedQueue(pending.expected, pending.episodes)
                else -> withContext(Dispatchers.IO) {
                    BrinkStorage.linkedLibrary(context) { db ->
                        checkCurrent()
                        if (service.get() != null || BrinkStorage.restoring) return@linkedLibrary false
                        val pass = Pass(context, db, scope)
                        if (pass.pendingQueue()?.revision != pending.revision) return@linkedLibrary false
                        val store = BrinkPlaybackStore(context)
                        val before = store.snapshot()
                        val target = queueTarget(pending.expected, pending.episodes, before,
                            before.queue.filter { localOnlyEpisode(context, it) })
                        if (before.queue != target) store.save(before.copy(queue = target))
                        pass.didApplyQueue(pending.revision)
                        false // Already acknowledged atomically with the cold timeline.
                    }
                }
            }
        }
        if (!applied) return
        checkCurrent()
        withContext(Dispatchers.IO) {
            BrinkStorage.linkedLibrary(context) { db ->
                checkCurrent()
                Pass(context, db, scope).didApplyQueue(pending.revision)
            }
        }
    }

    /**
     * Points shared-library items at the kept copy when a feed followed twice is folded into one (see
     * [BrinkDuplicateFollowMerge]). Runs inside the merge's transaction. The moved like, position or bookmark then still
     * has its shared item, so the next pass neither deletes it (other phones would unlike the episode, since they match
     * both spellings to one episode) nor sends it again; the item's wire identity names the same episode either way.
     */
    internal fun repointLocal(context: Context, episodes: Map<String, String>, shows: Map<String, String>) =
        BrinkStorage.linkedLibrary(context) { db ->
            for ((from, to) in episodes) db.execSQL("UPDATE linked_library_items SET local_id = ? WHERE kind IN ('episode', 'history', 'bookmark') AND local_id = ?",
                arrayOf(to, from))
            for ((from, to) in shows) db.execSQL("UPDATE linked_library_items SET local_id = ? WHERE kind = 'follow' AND local_id = ?", arrayOf(to, from))
        }

    internal fun queueTarget(expected: List<String>, shared: List<String>, before: PlaybackSnapshot,
        deviceOnly: List<String>): List<String> {
        val merged = if (before.queue == expected) shared else
            BrinkCloudLibraryMerge.mergeQueues(expected, before.queue, shared, remoteFirst = false)
        return (merged + deviceOnly).distinct().filterNot { it == before.currentId }
    }

    internal data class PendingQueue(val revision: String, val expected: List<String>, val episodes: List<String>)

    internal class Pass(val context: Context, val db: SQLiteDatabase, val scope: String) {
        private var seeding = false
        private val prefs = BrinkStorage.preferences(context, "brink-native")
        private val headers by lazy { BrinkCatalogStore.headers(context).orEmpty() }
        private val showIdsByFeed by lazy {
            headers.mapNotNull { show -> feedKey(show.feedUrl)?.let { it to show.id } }.toMap().toMutableMap()
        }
        // The wire key keeps its scheme and query spelling, so a feed saved as http:// here and sent as https:// got a
        // new artwork-less "feed-" show and a second follow. Local lookups use feed identity, a followed copy first.
        private val showIdsByIdentity by lazy {
            BrinkFeedIdentity.ids(headers, prefs.getStringSet("followed", emptySet()).orEmpty())
        }

        private data class Item(val local: String?, val value: String?, val modified: String, val winner: String, val device: String)

        fun cursor(): Long = db.rawQuery("SELECT cursor FROM linked_library_state WHERE scope = ?", arrayOf(scope)).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

        private fun item(kind: String, id: String): Item? = db.rawQuery(
            "SELECT local_id, value, modified, winner, device FROM linked_library_items WHERE scope = ? AND kind = ? AND id = ?",
            arrayOf(scope, kind, id),
        ).use { if (it.moveToFirst()) Item(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4)) else null }

        private fun put(kind: String, id: String, item: Item) {
            db.execSQL("INSERT OR REPLACE INTO linked_library_items(scope,kind,id,local_id,value,modified,winner,device) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf(scope, kind, id, item.local, item.value, item.modified, item.winner, item.device))
        }

        private fun localKey(kind: String, localId: String): String? = db.rawQuery(
            "SELECT id FROM linked_library_items WHERE scope = ? AND kind = ? AND local_id = ? AND value IS NOT NULL LIMIT 1",
            arrayOf(scope, kind, localId),
        ).use { if (it.moveToFirst()) it.getString(0) else null }

        private fun enqueue(kind: String, entity: String, id: String, operation: String, changed: String, payload: JSONObject) {
            val json = JSONObject().put("id", id).put("entityType", kind).put("entityID", entity)
                .put("operation", operation).put("clientModifiedAt", changed).put("payload", payload)
            require(payload.toString().toByteArray().size <= 64 * 1024) { "The shared library item exceeds its transfer limit" }
            db.execSQL("INSERT INTO linked_library_outbox(scope,kind,entity,mutation,payload) VALUES(?,?,?,?,?)",
                arrayOf(scope, kind, entity, id, json.toString()))
        }

        fun pending(): JSONArray = JSONArray().apply {
            db.rawQuery("SELECT payload FROM linked_library_outbox WHERE scope = ? ORDER BY seq LIMIT $MAX_OUTBOX", arrayOf(scope)).use { rows ->
                while (rows.moveToNext()) put(JSONObject(rows.getString(0)))
            }
        }

        fun capture(queueOnly: Boolean = false, positionId: String? = null) {
            if (positionId != null) captureResumes(positionId)
            val revision = BrinkStorage.googleSyncState(context).revision
            val captured = db.rawQuery("SELECT captured FROM linked_library_state WHERE scope = ?", arrayOf(scope)).use {
                if (it.moveToFirst()) it.getLong(0) else -1
            }
            captureQueueEdits()
            if (queueOnly || captured == revision) return
            seeding = captured < 0 && cursor() == 0L
            val followed = prefs.getStringSet("followed", emptySet()).orEmpty()
            val liked = prefs.getStringSet("liked", emptySet()).orEmpty()
            val followedFeeds = HashMap<String, String>()
            for (id in followed) {
                if (id == "local-files" || !BrinkCatalogStore.containsShow(context, id)) continue
                val show = BrinkCatalogStore.header(context, id)
                val feed = show.optString("feedUrl")
                BrinkFeedIdentity.key(feed)?.let { followedFeeds.putIfAbsent(IDENTITY + it, id) }
                val key = feedKey(feed)?.takeIf { it.length <= 512 } ?: continue
                val payload = JSONObject().put("kind", "follow").put("feedURL", feed)
                    .put("title", show.optString("title").take(1000)).put("artistName", show.optString("publisher").take(1000))
                    .put("artworkURL", publicMedia(show.optString("artworkUrl")).orEmpty())
                    .put("genres", show.optJSONArray("genres") ?: JSONArray()).put("itunesID", 0)
                    .put("followedAt", SEED_TIME)
                followedFeeds.putIfAbsent(key, id)
                captureItem("follow", key, id, payload)
            }
            val linked = !scope.startsWith("google:")
            for (id in if (linked) liked else emptySet()) {
                if (localKey("episode", id) != null) continue
                val episode = BrinkCatalogStore.preview(context, id) ?: continue
                val wire = queueEpisode(episode) ?: continue
                val feed = feedKey(wire.optString("feedURL")) ?: continue
                val starID = "feed:$feed|episode:${wire.getString("id")}"
                val payload = JSONObject().put("kind", "star").put("starID", starID)
                    .put("feedURL", wire.getString("feedURL")).put("episodeID", wire.getString("id"))
                    .put("audioURL", wire.getString("audioURL")).put("episodeTitle", wire.getString("title"))
                    .put("podcastTitle", wire.optString("podcastTitle")).put("durationSeconds", wire.getInt("duration"))
                    .put("artworkURL", wire.optString("artworkURL")).put("starredAt", SEED_TIME)
                captureItem("episode", "star:" + sha(starID.toByteArray()), id, payload)
            }
            captureRemovals("follow", followed, followedFeeds)
            captureResumes()
            if (linked) {
                captureRemovals("episode", liked)
                captureBookmarks()
                capturePlaylists()
                captureFolders()
                captureQueue()
            }
            db.execSQL("INSERT INTO linked_library_state(scope,captured) VALUES(?,?) ON CONFLICT(scope) DO UPDATE SET captured=excluded.captured",
                arrayOf<Any>(scope, revision))
        }

        /**
         * When this phone made the change being sent: the field's last edit, never later than now. Another phone that
         * synced first must not lose to an older edit only because this phone came online later.
         */
        private fun editedAt(field: String): String {
            val now = System.currentTimeMillis()
            val at = BrinkStorage.editTime(db, field)?.takeIf { it in 1..now } ?: now
            return timestamp.format(Instant.ofEpochMilli(at))
        }

        private fun fieldOf(kind: String) = if (kind == "follow") "followed" else "liked"

        private fun captureItem(kind: String, key: String, local: String, value: JSONObject) {
            val previous = item(kind, key)
            if (previous?.value != null) return
            val revision = UUID.randomUUID().toString()
            val time = if (previous == null && seeding) SEED_TIME else editedAt(fieldOf(kind))
            enqueue(kind, key, revision, "upsert", time, value)
            put(kind, key, Item(local, value.toString(), time, revision, ""))
        }

        /**
         * [liveKeys] maps a still-followed feed to the show that follows it, by wire key and by feed identity. Unfollowing
         * one copy of a feed saved twice (or the duplicate cleanup) must not unfollow the feed everywhere while another
         * copy is still followed; the item moves to that copy instead. The identity entry matters when the copies' wire
         * keys differ (one spelled with a default port, say): a delete sent for one spelling reaches phones that match
         * both spellings to their one followed copy, and two phones that each kept a different copy would unfollow the
         * feed on both.
         */
        private fun captureRemovals(kind: String, live: Set<String>, liveKeys: Map<String, String> = emptyMap()) {
            db.rawQuery("SELECT id, local_id, value FROM linked_library_items WHERE scope = ? AND kind = ? AND value IS NOT NULL", arrayOf(scope, kind)).use { rows ->
                val deleted = buildList {
                    while (rows.moveToNext()) if (rows.getString(1) !in live) add(Triple(rows.getString(0), rows.getString(1), rows.getString(2)))
                }
                for ((id, local, value) in deleted) {
                    val keeper = liveKeys[id] ?: if (kind != "follow" || liveKeys.isEmpty()) null else
                        BrinkFeedIdentity.key(JSONObject(value).optString("feedURL"))?.let { liveKeys[IDENTITY + it] }
                    if (keeper != null) {
                        item(kind, id)?.let { put(kind, id, it.copy(local = keeper)) }
                        continue
                    }
                    val revision = UUID.randomUUID().toString()
                    val time = editedAt(fieldOf(kind))
                    val old = JSONObject(value)
                    if (kind == "follow" && feedKey(old.optString("feedURL")) == null ||
                        kind != "follow" && !publicEpisode(old)) continue
                    val payload = if (kind == "follow") JSONObject().put("kind", "follow").put("feedURL", old.getString("feedURL"))
                        else JSONObject().put("kind", "star").put("starID", old.getString("starID"))
                    enqueue(kind, id, revision, "delete", time, payload)
                    put(kind, id, Item(local, null, time, revision, ""))
                }
            }
        }

        private fun captureResumes(positionId: String? = null) {
            BrinkProgress(context).forEachLinkedResume(positionId) { resume, completed ->
                if (resume.lastPlayedAt <= 0) return@forEachLinkedResume
                val time = timestamp.format(Instant.ofEpochMilli(resume.lastPlayedAt))
                val previousID = localKey("history", resume.episodeId)
                if (previousID != null && (item("history", previousID)?.modified ?: "") >= time) return@forEachLinkedResume
                val episode = BrinkCatalogStore.preview(context, resume.episodeId) ?: return@forEachLinkedResume
                val wire = queueEpisode(episode) ?: return@forEachLinkedResume
                val id = previousID ?: "resume:" + sha(audioKey(wire.getString("audioURL")).toByteArray())
                val prior = item("history", id)
                if (prior != null && prior.modified >= time) return@forEachLinkedResume
                val payload = wire.put("kind", "linked-resume-v1").put("positionMs", resume.positionMs)
                payload.put("completed", completed)
                val mutation = UUID.randomUUID().toString()
                enqueue("history", id, mutation, "upsert", time, payload)
                put("history", id, Item(resume.episodeId, payload.toString(), time, mutation, ""))
            }
        }

        private fun captureBookmarks() {
            val live = hashSetOf<String>()
            val bookmarks = BrinkBookmarksStore(context).snapshot()
            val localKeys = bookmarks.mapTo(hashSetOf()) { it.episodeId to it.positionMs }
            for (bookmark in bookmarks) {
                val episode = BrinkCatalogStore.preview(context, bookmark.episodeId) ?: continue
                val wire = queueEpisode(episode) ?: continue
                val id = bookmarkKey(wire.getString("audioURL"), bookmark.positionMs)
                if (!live.add(id)) continue
                val previous = item("bookmark", id)
                val payload = JSONObject().put("kind", "linked-bookmark-v1").put("episode", wire)
                    .put("positionMs", bookmark.positionMs).put("clipSeconds", bookmark.clipSeconds)
                    .put("note", bookmark.note).put("excerpt", bookmark.excerpt)
                    // Android's own key: the iPhone payload's "title" is the episode title, and it ignores unknown keys.
                    .apply { if (bookmark.title.isNotEmpty()) put("bookmarkTitle", bookmark.title) }
                val old = previous?.value?.let(::JSONObject)
                if (old != null && old.optString("note") == bookmark.note && old.optString("excerpt") == bookmark.excerpt &&
                    old.optString("bookmarkTitle") == bookmark.title &&
                    old.optInt("clipSeconds", 30) == bookmark.clipSeconds) continue
                val time = if (previous == null && seeding) SEED_TIME else editedAt("bookmarks")
                val mutation = UUID.randomUUID().toString()
                enqueue("bookmark", id, mutation, "upsert", time, payload)
                put("bookmark", id, Item(bookmark.episodeId, payload.toString(), time, mutation, ""))
            }
            val deleted = db.rawQuery("SELECT id,local_id,value FROM linked_library_items WHERE scope = ? AND kind = 'bookmark' AND value IS NOT NULL",
                arrayOf(scope)).use { rows ->
                buildList {
                    while (rows.moveToNext()) if (rows.getString(0) !in live) add(Triple(rows.getString(0), rows.getString(1), rows.getString(2)))
                }
            }
            for ((key, local, value) in deleted) {
                val old = JSONObject(value)
                // An unreadable catalog row is not evidence that a bookmark was deleted.
                if ((local to old.getLong("positionMs")) in localKeys || !publicEpisode(old.getJSONObject("episode"))) continue
                val mutation = UUID.randomUUID().toString()
                val time = editedAt("bookmarks")
                enqueue("bookmark", key, mutation, "delete", time,
                    old.apply { remove("note"); remove("excerpt"); remove("bookmarkTitle"); remove("clipSeconds") })
                put("bookmark", key, Item(local, null, time, mutation, ""))
            }
        }

        private fun capturePlaylists() {
            val local = JSONArray(prefs.getString("playlists", "[]"))
            val live = hashSetOf<String>()
            for (index in 0 until local.length()) {
                val row = local.getJSONObject(index)
                val native = row.getString("id")
                if (native.isBlank() || native.length > 200) continue
                val key = playlistKey(native)
                if (!live.add(key)) continue
                val episodes = row.getJSONArray("episodes")
                val portable = JSONArray()
                for (ordinal in 0 until episodes.length()) {
                    val episode = BrinkCatalogStore.preview(context, episodes.getString(ordinal))
                    if (episode == null) continue
                    queueEpisode(episode)?.let(portable::put)
                }
                val name = row.getString("name").take(1000)
                val fingerprint = playlistIdentity(name, portable)
                val old = item("playlist", key)
                if (old?.value == fingerprint) continue
                val time = if (old == null && seeding) SEED_TIME else editedAt("playlists")
                val revision = UUID.randomUUID().toString()
                val manifest = encodeChunks("playlist", revision, "linked-playlist-chunk-v1", portable, time)
                    .put("kind", "linked-playlist-v1").put("playlistID", native).put("name", name)
                enqueue("playlist", key, revision, "upsert", time, manifest)
                put("playlist", key, Item(native, fingerprint, time, revision, ""))
            }
            val deleted = db.rawQuery("SELECT id,local_id FROM linked_library_items WHERE scope = ? AND kind = 'playlist' AND value IS NOT NULL", arrayOf(scope)).use {
                buildList { while (it.moveToNext()) if (it.getString(0) !in live) add(it.getString(0) to it.getString(1)) }
            }
            for ((key, id) in deleted) {
                val time = editedAt("playlists")
                val revision = UUID.randomUUID().toString()
                enqueue("playlist", key, revision, "delete", time, JSONObject().put("kind", "linked-playlist-v1").put("playlistID", id))
                put("playlist", key, Item(id, null, time, revision, ""))
            }
        }

        private fun captureFolders() {
            val folders = BrinkCollectionsStore(context).snapshot().folders
            val previous = item("folder", "podcast-folders")
            val definitions = JSONArray()
            val priorRows = previous?.value?.let { JSONObject(it).optJSONArray("definitions") } ?: JSONArray()
            val priorById = (0 until priorRows.length()).map(priorRows::getJSONObject)
                .associateBy { it.optString("id").lowercase(Locale.ROOT) }
            for (folder in folders) {
                val id = runCatching { UUID.fromString(folder.id).toString() }.getOrNull() ?: continue
                val members = folder.showIds.mapNotNull { member ->
                    if (!BrinkCatalogStore.containsShow(context, member)) null
                    else BrinkCatalogStore.header(context, member).optString("feedUrl").takeIf { feedKey(it) != null }
                }
                val row = JSONObject().put("id", id.uppercase(Locale.ROOT)).put("name", folder.name)
                    .put("contents", JSONObject().put("manual", JSONObject().put("feedURLs", JSONArray(members))))
                priorById[id]?.optString("accentHex")?.takeIf(String::isNotBlank)?.let { row.put("accentHex", it) }
                definitions.put(row)
            }
            // Preserve iOS smart folders that Android cannot edit.
            for (index in 0 until priorRows.length()) {
                val row = priorRows.getJSONObject(index)
                if (row.getJSONObject("contents").has("smart")) definitions.put(row)
            }
            if (previous == null && definitions.length() == 0) return
            val payload = JSONObject().put("kind", "podcast-folder-state").put("definitions", definitions)
            val data = payload.toString()
            if (previous != null && equivalent(JSONObject(previous.value ?: "{}"), payload)) return
            val revision = UUID.randomUUID().toString()
            val time = if (previous == null && seeding) SEED_TIME else editedAt("folders")
            enqueue("folder", "podcast-folders", revision, "upsert", time, payload)
            put("folder", "podcast-folders", Item(null, data, time, revision, ""))
        }

        private fun order(name: String): List<String> {
            val values = item("queue-state", name)?.value?.let(::JSONArray) ?: return emptyList()
            return List(values.length(), values::getString)
        }

        private fun saveOrder(name: String, ids: List<String>) =
            put("queue-state", name, Item(null, JSONArray(ids).toString(), "", "", ""))

        // "local" is the last observed device order, "sent" its public keys and "server" the
        // ordered echo. Never diff against a partial server page or a deferred player replacement.
        private fun captureQueueEdits() {
            val local = BrinkPlaybackStore(context).existingSnapshot()?.queue ?: return
            val previous = order("local")
            if (local == previous) return
            val before = order("sent")
            val byKey = linkedMapOf<String, String>()
            for (id in local) {
                val known = localKey("queue-episode", id)
                val key = known ?: BrinkCatalogStore.preview(context, id)?.let(::queueEpisode)?.let {
                    BrinkQueueDelta.key(it.getString("audioURL"))
                } ?: continue
                byKey.putIfAbsent(key, id)
            }
            val time = editedAt(BrinkSyncEditTimes.QUEUE)
            val next = byKey.keys.toList()
            BrinkQueueDelta.diff(before, next) { key, after, add ->
                val episode = if (add) BrinkCatalogStore.preview(context, byKey.getValue(key))?.let(::queueEpisode) else null
                if (!add || episode != null) {
                    val mutation = UUID.randomUUID().toString()
                    if (add) put("queue-episode", key, Item(byKey[key], "1", time, mutation, ""))
                    enqueue("queue", "item:$key", mutation, "upsert", time, BrinkQueueDelta.edit(key, after, episode))
                }
            }
            saveOrder("local", local)
            saveOrder("sent", next)
        }

        private fun receiveQueueEdits(rows: JSONArray) {
            var server: MutableList<String>? = null
            var revision = ""
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val change = BrinkQueueDelta.read(row) ?: continue
                val key = change.getString("key")
                val episode = change.optJSONObject("episode")
                if (episode != null) {
                    val local = item("queue-episode", key)?.local?.takeIf { BrinkCatalogStore.containsEpisode(context, it) }
                        ?: episodeFor(episode) ?: continue
                    put("queue-episode", key, Item(local, "1", "", "", ""))
                }
                val list = server ?: order("server").toMutableList().also { server = it }
                BrinkQueueDelta.apply(list, change)
                revision = row.getString("mutationID")
            }
            val keys = server ?: return
            saveOrder("server", keys)
            val episodes = keys.mapNotNull { item("queue-episode", it)?.local }.distinct()
            val expected = BrinkPlaybackStore(context).existingSnapshot()?.queue.orEmpty()
            val value = JSONObject().put("episodes", JSONArray(episodes)).put("expected", JSONArray(expected))
                .put("delta", true)
            put("queue", "pending", Item(null, value.toString(), "", revision, ""))
        }

        private fun captureQueue() {
            val previous = item("queue", "up-next")
            if (item("queue", "pending")?.value != null) return
            val playback = BrinkPlaybackStore(context).snapshot()
            val queue = JSONArray()
            var bytes = 2
            for (id in playback.queue) {
                val row = BrinkCatalogStore.preview(context, id)?.let(::queueEpisode) ?: continue
                bytes += row.toString().toByteArray().size + if (queue.length() == 0) 0 else 1
                // An oversize queue must not block progress or publish a truncated replacement.
                if (bytes > MAX_QUEUE) return
                queue.put(row)
            }
            val fingerprint = queueIdentity(queue)
            if (previous?.value == fingerprint || previous == null && queue.length() == 0) return
            val id = UUID.randomUUID().toString()
            val time = if (previous == null && seeding) SEED_TIME else editedAt(BrinkSyncEditTimes.QUEUE)
            val manifest = encodeChunks("queue", id, "up-next-chunk", queue, time).put("kind", "up-next-manifest")
                .put("androidEdits", true)
            enqueue("queue", "up-next", id, "upsert", time, manifest)
            put("queue", "up-next", Item(null, fingerprint, time, id, ""))
        }

        private fun encodeChunks(kind: String, id: String, tag: String, rows: JSONArray, time: String): JSONObject {
            val data = rows.toString().toByteArray()
            require(data.size <= MAX_QUEUE) { "The shared episode list exceeds its transfer limit" }
            val hash = sha(data)
            var count = 0
            for (start in data.indices step CHUNK) {
                val part = Base64.encodeToString(data.copyOfRange(start, minOf(start + CHUNK, data.size)), Base64.NO_WRAP)
                enqueue(kind, chunkKey(kind, id, count), "$id.chunk.$count", "upsert", time,
                    JSONObject().put("kind", tag).put("revision", id).put("metadataRevision", "yt1:$hash")
                        .put("index", count++).put("data", part))
            }
            return JSONObject().put("revision", id).put("metadataRevision", "yt1:$hash")
                .put("chunkCount", count).put("itemCount", rows.length()).put("digest", hash)
        }

        fun apply(response: JSONObject, sent: JSONArray) {
            val next = response.getLong("cursor")
            require(next >= cursor())
            val rows = response.getJSONArray("changes")
            for (index in 0 until rows.length()) applyChange(rows.getJSONObject(index))
            receiveQueueEdits(rows)
            // A successful response covers submitted IDs even on retry, when the server
            // may already have accepted an ID and omits it from acceptedMutationIDs.
            for (index in 0 until sent.length()) {
                db.delete("linked_library_outbox", "scope = ? AND mutation = ?", arrayOf(scope, sent.getJSONObject(index).getString("id")))
            }
            db.execSQL("INSERT INTO linked_library_state(scope,cursor) VALUES(?,?) ON CONFLICT(scope) DO UPDATE SET cursor=excluded.cursor",
                arrayOf<Any>(scope, next))
        }

        private fun applyChange(change: JSONObject) {
            val kind = change.getString("entityType")
            if (scope.startsWith("google:") && kind != "follow" && kind != "history") return
            val key = change.getString("entityID")
            val payload = change.optJSONObject("payload") ?: return
            val tag = payload.optString("kind")
            val revision = change.getString("mutationID")
            val upsert = change.getString("operation") == "upsert"
            val time = timestamp.format(Instant.parse(change.getString("clientModifiedAt")))
            val device = change.getString("deviceID")
            if (kind == "queue" && key.startsWith("up-next-chunk:") && tag == "up-next-chunk" ||
                kind == "playlist" && key.startsWith("linked-playlist-chunk:") && tag == "linked-playlist-chunk-v1") {
                val id = payload.getString("revision")
                if (item("queue", "up-next")?.winner == id) return
                val index = payload.getInt("index")
                val data = payload.getString("data")
                require(index in 0..511 && key == chunkKey(kind, id, index) && data.length <= CHUNK * 4 / 3 + 4)
                db.execSQL("INSERT OR IGNORE INTO linked_library_queue(scope,revision,slot,data) VALUES(?,?,?,?)",
                    arrayOf<Any>(scope, assemblyKey(payload), index, data))
                return
            }
            val previous = item(kind, key)
            if (previous != null) {
                val order = compareValuesBy(Item(null, null, time, revision, device), previous, Item::modified, Item::winner, Item::device)
                if (order <= 0 || previous.winner == revision) {
                    if (kind == "queue" && tag == "up-next-manifest") {
                        db.delete("linked_library_queue", "scope = ? AND revision = ?", arrayOf(scope, assemblyKey(payload)))
                    }
                    return
                }
            }
            // Writing another phone's change here is not an edit made now on this phone.
            BrinkStorage.appliedEdit(context, when (kind) {
                "follow" -> "followed"; "episode" -> "liked"; "history" -> "progress"; "bookmark" -> "bookmarks"
                "playlist" -> "playlists"; "folder" -> "folders"; "queue" -> BrinkSyncEditTimes.QUEUE; else -> null
            }, Instant.parse(change.getString("clientModifiedAt")).toEpochMilli())
            when {
                kind == "follow" && tag == "follow" -> {
                    val feed = payload.getString("feedURL")
                    if (feedKey(feed) != key) return
                    val local = if (upsert) showFor(feed, payload.optString("title"), payload.optString("artistName"),
                        payload.optString("artworkURL")) else previous?.local ?: showIdsByFeed[key]
                    if (local != null) membership("followed", local, upsert)
                    put(kind, key, Item(local, payload.toString().takeIf { upsert && local != null }, time, revision, device))
                }
                kind == "episode" && tag == "star" -> {
                    val star = payload.getString("starID")
                    if (key != "star:" + sha(star.toByteArray())) return
                    val local = if (upsert) episodeFor(payload) else previous?.local
                    if (local != null) membership("liked", local, upsert)
                    put(kind, key, Item(local, payload.toString().takeIf { upsert && local != null }, time, revision, device))
                }
                kind == "history" && tag == "linked-resume-v1" && upsert -> {
                    val audio = payload.getString("audioURL")
                    val position = payload.getLong("positionMs")
                    require(position in 0..31_536_000_000L)
                    if (key != "resume:" + sha(audioKey(audio).toByteArray())) return
                    val local = episodeFor(payload) ?: return
                    BrinkProgress(context).acceptLinkedResume(local, position, Instant.parse(time).toEpochMilli(),
                        completed = payload.opt("completed") as? Boolean)
                    put(kind, key, Item(local, payload.toString(), time, revision, device))
                }
                kind == "bookmark" && tag == "linked-bookmark-v1" -> {
                    val wire = payload.getJSONObject("episode")
                    val position = payload.getLong("positionMs")
                    if (key != bookmarkKey(wire.getString("audioURL"), position)) return
                    val local = if (upsert) episodeFor(wire) else previous?.local
                    if (local != null) {
                        BrinkBookmarksStore(context).applyLinked(Bookmark(local, position,
                            payload.optString("note").take(20_000), payload.optString("excerpt").take(20_000),
                            payload.optString("bookmarkTitle").take(Bookmark.TITLE_MAX)), upsert,
                            payload.optInt("clipSeconds", -1).takeIf { it in 0..300 })
                    }
                    put(kind, key, Item(local, payload.toString().takeIf { upsert && local != null }, time, revision, device))
                }
                kind == "playlist" && tag == "linked-playlist-v1" -> {
                    val id = payload.getString("playlistID")
                    if (id.isBlank() || id.length > 200 || key != playlistKey(id)) return
                    val rows = JSONArray(prefs.getString("playlists", "[]"))
                    val before = (0 until rows.length()).map(rows::getJSONObject)
                    val existing = before.firstOrNull { it.getString("id") == id }
                    val updated = if (upsert) {
                        val wire = assembleQueue(payload)
                        val ids = List(wire.length()) { index -> episodeFor(wire.getJSONObject(index)) }.filterNotNull()
                        val oldEpisodes = existing?.optJSONArray("episodes")
                        val localFiles = if (oldEpisodes == null) emptyList() else List(oldEpisodes.length(), oldEpisodes::getString)
                            .filter { localOnlyEpisode(context, it) }
                        val name = payload.getString("name").take(1000)
                        put(kind, key, Item(id, playlistIdentity(name, wire), time, revision, device))
                        JSONObject().put("id", id).put("name", name).put("episodes", JSONArray((ids + localFiles).distinct()))
                    } else {
                        put(kind, key, Item(id, null, time, revision, device))
                        null
                    }
                    val remaining = before.filter { it.getString("id") != id }
                    val next = if (updated == null) remaining else remaining + updated
                    check(prefs.commitChanges { putString("playlists", JSONArray(next).toString()) })
                }
                kind == "folder" && key == "podcast-folders" && tag == "podcast-folder-state" && upsert -> {
                    val rows = payload.getJSONArray("definitions")
                    require(rows.length() <= 500)
                    val seen = hashSetOf<String>()
                    val folders = buildList {
                        for (index in 0 until rows.length()) {
                            val row = rows.getJSONObject(index)
                            val feeds = row.getJSONObject("contents").optJSONObject("manual")?.getJSONArray("feedURLs") ?: continue
                            val id = UUID.fromString(row.getString("id")).toString()
                            val members = (0 until feeds.length()).mapNotNull {
                                showFor(feeds.getString(it), "", "", "")?.takeIf(seen::add)
                            }
                            add(BrinkFolder(id, row.getString("name").take(80), members))
                        }
                    }
                    val local = BrinkCollectionsStore(context)
                    local.save(local.snapshot().copy(folders = folders))
                    put(kind, key, Item(null, payload.toString(), time, revision, device))
                }
                kind == "queue" && key == "up-next" && tag == "up-next-manifest" && upsert -> {
                    val queue = assembleQueue(payload)
                    if (payload.optBoolean("androidEdits")) {
                        put(kind, key, Item(null, queueIdentity(queue), time, revision, device))
                        return
                    }
                    val episodes = List(queue.length()) { index -> episodeFor(queue.getJSONObject(index)) }.filterNotNull().distinct()
                    // An unreadable/private-only manifest is not an explicit Clear Up Next.
                    if (queue.length() > 0 && episodes.isEmpty()) return
                    val pending = JSONObject().put("episodes", JSONArray(episodes))
                        .put("expected", JSONArray(BrinkPlaybackStore(context).snapshot().queue))
                    put("queue", "pending", Item(null, pending.toString(), time, revision, device))
                    put(kind, key, Item(null, queueIdentity(queue), time, revision, device))
                }
            }
        }

        private fun membership(pref: String, id: String, enabled: Boolean) {
            val before = prefs.getStringSet(pref, emptySet()).orEmpty()
            val next = if (enabled) before + id else before - id
            if (next != before) check(prefs.commitChanges { putStringSet(pref, next) })
        }

        private fun showFor(feed: String, name: String, artist: String, art: String): String? {
            val key = feedKey(feed) ?: return null
            (BrinkFeedIdentity.key(feed)?.let(showIdsByIdentity::get) ?: showIdsByFeed[key])?.let { showIdsByFeed[key] = it; return it }
            val url = web(feed) ?: return null
            val id = "feed-" + BrinkFeedParser.stableId(key)
            if (!BrinkCatalogStore.containsShow(context, id)) BrinkCatalogStore.upsertShow(context,
                Show(id, name.take(1000).ifBlank { URI(url).host }, artist.take(1000), "Podcasts", "",
                    R.drawable.brink_podcast_placeholder, emptyList(), feedUrl = url, artworkUrl = publicMedia(art).orEmpty()))
            showIdsByFeed[key] = id
            BrinkFeedIdentity.key(url)?.let { showIdsByIdentity[it] = id }
            return id
        }

        private fun episodeFor(payload: JSONObject): String? {
            val rawAudio = payload.optString("audioURL")
            val audio = publicMedia(rawAudio) ?: return null
            val feed = payload.optString("feedURL")
            val name = payload.optString("podcastTitle")
            val showId = showFor(feed, name, "", "") ?: return null
            for (url in listOf(rawAudio, audio).distinct()) {
                val existing = BrinkStorage.episodeForAudio(context, url)?.let { BrinkCatalogStore.preview(context, it) }
                if (existing?.showId == showId) return existing.id
            }
            val id = BrinkFeedParser.stableId("$showId|${audioKey(audio)}")
            if (BrinkCatalogStore.containsEpisode(context, id)) return id
            val header = BrinkCatalogStore.header(context, showId)
            val show = BrinkCatalogCodec.show(header, emptyList())
            val published = payload.opt("publishedAt")
            val date = when (published) {
                is Number -> ((published.toDouble() + 978307200.0) * 1000.0).toLong().coerceAtLeast(0)
                is String -> runCatching { Instant.parse(published).toEpochMilli().coerceAtLeast(0) }.getOrDefault(0)
                else -> 0
            }
            val episode = Episode(id, showId, payload.optString("title", payload.optString("episodeTitle")).take(1000).ifBlank { "Episode" },
                show.title, "", audio, payload.optLong("duration", payload.optLong("durationSeconds")).coerceIn(0, 31_536_000), "",
                R.drawable.brink_podcast_placeholder, artworkUrl = publicMedia(payload.optString("artworkURL")).orEmpty(),
                feedUrl = web(feed).orEmpty(), guid = payload.optString("guid", payload.optString("episodeID")).take(2048),
                publishedAt = date, mimeType = BrinkMediaTypePolicy.normalize(payload.optString("enclosureType")))
            BrinkCatalogStore.upsertShow(context, show.copy(episodes = listOf(episode)))
            return id
        }

        private fun assembleQueue(payload: JSONObject): JSONArray {
            val count = payload.getInt("chunkCount")
            require(count in 1..512)
            val bytes = ByteArrayOutputStream()
            val assembly = assemblyKey(payload)
            db.rawQuery("SELECT slot,data FROM linked_library_queue WHERE scope = ? AND revision = ? ORDER BY slot", arrayOf(scope, assembly)).use { rows ->
                var index = 0
                while (rows.moveToNext()) {
                    require(rows.getInt(0) == index++)
                    val chunk = Base64.decode(rows.getString(1), Base64.DEFAULT)
                    require(chunk.size <= CHUNK && bytes.size() + chunk.size <= MAX_QUEUE)
                    bytes.write(chunk)
                }
                require(index == count) { "Incomplete Up Next revision" }
            }
            require(sha(bytes.toByteArray()) == payload.getString("digest"))
            val queue = JSONArray(bytes.toString("UTF-8"))
            require(queue.length() == payload.getInt("itemCount"))
            db.delete("linked_library_queue", "scope = ? AND revision = ?", arrayOf(scope, assembly))
            return queue
        }

        fun pendingQueue(): PendingQueue? {
            val pending = item("queue", "pending") ?: return null
            val value = pending.value?.let(::JSONObject) ?: return null
            fun ids(key: String) = value.getJSONArray(key).let { List(it.length(), it::getString) }
            return PendingQueue(pending.winner, ids("expected"), ids("episodes"))
        }

        fun didApplyQueue(revision: String) {
            val pending = item("queue", "pending") ?: return
            if (pending.winner != revision) return
            val value = JSONObject(pending.value ?: return)
            if (value.optBoolean("delta")) {
                val ids = value.getJSONArray("episodes")
                val current = BrinkPlaybackStore(context).existingSnapshot()?.currentId
                val shared = List(ids.length(), ids::getString).filterNot { it == current }
                val currentKey = current?.let { localKey("queue-episode", it) }
                saveOrder("sent", order("server").filterNot { it == currentKey })
                saveOrder("local", shared)
            }
            db.delete("linked_library_items", "scope = ? AND kind = 'queue' AND id = 'pending' AND winner = ?", arrayOf(scope, revision))
            db.execSQL("UPDATE linked_library_state SET captured = -1 WHERE scope = ?", arrayOf(scope))
        }
    }

    private fun equivalent(left: Any?, right: Any?): Boolean = when {
        left is JSONObject && right is JSONObject -> left.length() == right.length() &&
            left.keys().asSequence().all { key -> equivalent(left.opt(key), right.opt(key)) }
        left is JSONArray && right is JSONArray -> left.length() == right.length() &&
            (0 until left.length()).all { equivalent(left.opt(it), right.opt(it)) }
        else -> left == right
    }

    internal fun feedKey(raw: String): String? =
        web(raw)?.takeIf(BrinkLinkedPrivacy::canShareFeed)?.trimEnd('/')?.lowercase(Locale.ROOT)

    private fun publicMedia(raw: String): String? = web(raw)?.takeIf(BrinkLinkedPrivacy::canShareMedia)

    private fun publicEpisode(wire: JSONObject): Boolean =
        feedKey(wire.optString("feedURL")) != null && publicMedia(wire.optString("audioURL")) != null

    /** A remote edit can reorder the shared queue but cannot remove identifiable device-only audio. */
    internal fun localOnlyEpisode(context: Context, id: String): Boolean =
        id.startsWith("file-") || BrinkCatalogStore.preview(context, id)?.let {
            !BrinkLinkedPrivacy.canShareFeed(it.feedUrl) || !BrinkLinkedPrivacy.canShareMedia(it.audio)
        } == true

    private fun web(value: String): String? = runCatching {
        val raw = value.trim()
        require(raw.length in 1..4096)
        val uri = URI(raw)
        require(!uri.host.isNullOrBlank() && uri.userInfo == null)
        when (uri.scheme.lowercase(Locale.ROOT)) {
            "https" -> raw.substringBefore('#')
            "http" -> "https:" + raw.substringAfter(':').substringBefore('#')
            else -> null
        }
    }.getOrNull()

    private fun bookmarkKey(audio: String, position: Long): String =
        "bookmark:" + sha("${audioKey(audio)}|$position".toByteArray())

    private fun audioKey(value: String): String = web(value) ?: value

    internal suspend fun remoteDescription(context: Context, local: String): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val episode = BrinkCatalogStore.preview(context, local) ?: return@withContext null
            val wire = queueEpisode(episode) ?: return@withContext null
            ("resume:" + sha(wire.getString("audioURL").toByteArray())) to episode.title.ifBlank { "Episode" }
        }

    internal suspend fun remoteEpisode(context: Context, key: String): String? {
        val session = withContext(Dispatchers.IO) { BrinkGoogleSyncSessionStore.read(context) } ?: return null
        val scope = BrinkGoogleSyncClient.linkedLibrary(session) ?: "google:${session.userId}"
        suspend fun lookup() = withContext(Dispatchers.IO) {
            BrinkStorage.linkedLibrary(context) { db ->
                db.rawQuery("SELECT local_id FROM linked_library_items WHERE scope=? AND kind='history' AND id=? AND value IS NOT NULL",
                    arrayOf(scope, key)).use { if (it.moveToFirst()) it.getString(0) else null }
            }
        }
        val id = lookup() ?: run {
            synchronize(context, queueOnly = true)
            lookup()
        } ?: return null
        return id.takeIf { remoteDescription(context, id)?.first == key }
    }

    private fun queueEpisode(episode: Episode): JSONObject? {
        if (episode.showId == "local-files") return null
        val audio = publicMedia(episode.audio) ?: return null
        val feed = web(episode.feedUrl)?.takeIf(BrinkLinkedPrivacy::canShareFeed) ?: return null
        val id = episode.guid.ifBlank { audioKey(audio) }.take(2048)
        return JSONObject().put("id", id).put("guid", episode.guid.take(2048)).put("title", episode.title.take(1000))
            .put("audioURL", audio).put("podcastTitle", episode.showTitle.take(1000)).put("feedURL", feed)
            .put("artworkURL", publicMedia(episode.artworkUrl)).put("duration", episode.durationSeconds.coerceIn(0, 2_678_400))
            .put("publishedAt", episode.publishedAt / 1000.0 - 978307200.0)
            .put("enclosureType", episode.mimeType.take(100))
    }

    private fun queueIdentity(rows: JSONArray): String = sha(JSONArray(List(rows.length()) {
        rows.getJSONObject(it).optString("audioURL").let(::audioKey)
    }).toString().toByteArray())

    private fun chunkKey(kind: String, revision: String, index: Int): String {
        val prefix = if (kind == "queue") "up-next-chunk:" else "linked-playlist-chunk:"
        return "$prefix${sha(revision.toByteArray())}:${index.toString().padStart(4, '0')}"
    }

    private fun playlistKey(id: String): String = "playlist:" + sha(id.toByteArray())

    private fun playlistIdentity(name: String, rows: JSONArray): String = "$name|" + queueIdentity(rows)

    private fun assemblyKey(payload: JSONObject): String =
        payload.getString("revision") + "|" + payload.optString("metadataRevision")

    private fun sha(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data)
        .joinToString("") { "%02x".format(it) }
}
