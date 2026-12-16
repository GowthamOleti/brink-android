package club.cred.brink.wear

import club.cred.brink.BrinkQueueDelta
import club.cred.brink.BrinkLinkedPrivacy
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

internal data class WatchPosition(val positionMs: Long = 0, val completed: Boolean = false) {
    val resumeMs get() = if (completed) 0L else positionMs
}

internal data class WatchContinue(val episode: WatchPodcastEpisode, val position: WatchPosition)
internal data class WatchSyncBatch(val cursor: Long, val mutations: JSONArray)

/** Library entities, pending edits and the cloud cursor commit together. Audio storage remains separate. */
internal class BrinkWatchCatalogStore(context: Context) : SQLiteOpenHelper(context, "watch-podcasts.db", null, 1) {
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    private val queueChanges = MutableStateFlow(0L)
    val queueRevision = queueChanges.asStateFlow()
    private val remoteChanges = MutableStateFlow(0L)
    val remoteHistory = remoteChanges.asStateFlow()

    fun remotePosition(id: String): WatchPosition? = entity(readableDatabase, "history", id)
        ?.takeIf { it.device.isNotEmpty() && !it.deleted }?.value?.let(::position)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE entities(kind TEXT NOT NULL, id TEXT NOT NULL, value TEXT NOT NULL, stamp INTEGER NOT NULL,
              winner TEXT NOT NULL, device TEXT NOT NULL, deleted INTEGER NOT NULL, PRIMARY KEY(kind,id))
        """.trimIndent())
        db.execSQL("CREATE INDEX entity_list ON entities(kind, deleted, stamp DESC, id)")
        db.execSQL("CREATE TABLE outbox(kind TEXT NOT NULL, id TEXT NOT NULL, mutation TEXT NOT NULL, body TEXT NOT NULL, PRIMARY KEY(kind,id))")
        db.execSQL("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("""
            CREATE TABLE episode_cache(id TEXT PRIMARY KEY, feed TEXT NOT NULL, rank INTEGER NOT NULL, value TEXT NOT NULL, touched INTEGER NOT NULL)
        """.trimIndent())
        db.execSQL("CREATE INDEX cached_feed ON episode_cache(feed, rank)")
        db.execSQL("CREATE TABLE episode_pins(id TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** The cover link a followed show was saved with, so its episodes can find the show's colours. */
    fun followedArtwork(key: String): String =
        entity(readableDatabase, "follow", key)?.takeIf { !it.deleted }?.let { podcast(it.value)?.artwork }.orEmpty()

    fun followed(podcast: WatchPodcast): Boolean = entity(readableDatabase, "follow", podcast.key)?.deleted == false

    fun follow(podcast: WatchPodcast, enabled: Boolean) = write(publish = true) {
        require(podcast.key.length <= 512)
        if ((entity(this, "follow", podcast.key)?.deleted == false) != enabled) {
            edit(this, "follow", podcast.key, podcast.wire(), deleted = !enabled, now = System.currentTimeMillis())
        }
    }

    fun follows(offset: Int): List<WatchPodcast> = readableDatabase.rawQuery(
        "SELECT value FROM entities WHERE kind='follow' AND deleted=0 ORDER BY stamp DESC,id LIMIT ? OFFSET ?",
        arrayOf((BrinkWatchCatalog.PAGE_SIZE + 1).toString(), offset.toString()),
    ).use { rows -> rows.read { podcast(JSONObject(getString(0))) } }

    fun rememberPage(page: WatchFeedPage, offset: Int) = write {
        val stamp = System.currentTimeMillis()
        // Remove only this refreshed window. Other pages and standalone progress survive.
        execSQL("DELETE FROM episode_cache WHERE feed=? AND rank>=? AND rank<?",
            arrayOf<Any>(page.podcast.key, offset, offset + BrinkWatchCatalog.PAGE_SIZE))
        page.episodes.forEachIndexed { index, episode -> cache(this, episode, offset + index, stamp) }
        trimCache(this)
    }

    fun cachedPage(podcast: WatchPodcast, offset: Int): List<WatchPodcastEpisode> = readableDatabase.rawQuery(
        "SELECT value FROM episode_cache WHERE feed=? AND rank>=? AND rank<? ORDER BY rank",
        arrayOf(podcast.key, offset.toString(), (offset + BrinkWatchCatalog.PAGE_SIZE).toString()),
    ).use { rows -> rows.read { WatchPodcastEpisode.fromWire(JSONObject(getString(0))) } }

    fun remember(episode: WatchPodcastEpisode) = write {
        cache(this, episode, -1, System.currentTimeMillis())
        trimCache(this)
    }

    fun pin(episode: WatchPodcastEpisode) = write {
        execSQL("INSERT OR REPLACE INTO episode_pins VALUES(?,?)", arrayOf(episode.id, episode.wire(0, false).toString()))
    }

    fun unpin(id: String) = write { delete("episode_pins", "id=?", arrayOf(id)) }

    fun episode(id: String): WatchPodcastEpisode? {
        val db = readableDatabase
        return entity(db, "queued", id.removePrefix("resume:"))?.let { WatchPodcastEpisode.fromWire(it.value) }
            ?: entity(db, "history", id)?.let { WatchPodcastEpisode.fromWire(it.value) } ?: db.rawQuery(
            "SELECT value FROM episode_pins WHERE id=? UNION ALL SELECT value FROM episode_cache WHERE id=? LIMIT 1", arrayOf(id, id),
        ).use { if (it.moveToFirst()) WatchPodcastEpisode.fromWire(JSONObject(it.getString(0))) else null }
    }

    fun position(id: String): WatchPosition = entity(readableDatabase, "history", id)?.value?.let(::position) ?: WatchPosition()

    fun listening(offset: Int): List<WatchContinue> = readableDatabase.rawQuery(
        "SELECT value FROM entities WHERE kind='history' AND deleted=0 ORDER BY stamp DESC,id LIMIT ? OFFSET ?",
        arrayOf((BrinkWatchCatalog.PAGE_SIZE + 1).toString(), offset.toString()),
    ).use { rows -> rows.read { val json = JSONObject(getString(0)); WatchPodcastEpisode.fromWire(json)?.let { WatchContinue(it, position(json)) } } }

    /** A single indexed history page bounds work on Home, including after a large sync. */
    fun recentUnfinished(currentId: String?): WatchContinue? = listening(0).firstOrNull {
        it.episode.id != currentId && it.position.resumeMs > 0 &&
            (it.episode.durationMs <= 0 || it.position.resumeMs < it.episode.durationMs)
    }

    fun record(id: String, positionMs: Long, completed: Boolean, now: Long) = write(publish = true) {
        val old = entity(this, "history", id)
        if (old != null && old.stamp >= now) return@write
        val episode = episode(id) ?: return@write
        val ms = (if (completed && positionMs == 0L) episode.durationMs else positionMs).coerceIn(0L, 31_536_000_000L)
        if (old != null && position(old.value) == WatchPosition(ms, completed)) return@write
        edit(this, "history", id, episode.wire(ms, completed), deleted = false, now = now)
    }

    private fun order(db: SQLiteDatabase, name: String): MutableList<String> {
        val ids = setting(db, name)?.let(::JSONArray) ?: return mutableListOf()
        return MutableList(ids.length(), ids::getString)
    }

    fun sharedQueue(offset: Int = 0): List<WatchPodcastEpisode> {
        val db = readableDatabase
        return order(db, "queue").asSequence().drop(offset).take(BrinkWatchCatalog.PAGE_SIZE + 1)
            .mapNotNull { entity(db, "queued", it)?.value?.let(WatchPodcastEpisode::fromWire) }.toList()
    }

    fun queued(id: String) = id.removePrefix("resume:") in order(readableDatabase, "queue")

    fun editQueue(episode: WatchPodcastEpisode, after: String): Boolean = write(publish = true) {
        require(after in setOf("first", "last", "remove"))
        if (!BrinkLinkedPrivacy.canShareFeed(episode.podcast.feed) || !BrinkLinkedPrivacy.canShareMedia(episode.audio))
            return@write false
        val key = BrinkQueueDelta.key(episode.audio)
        val ids = order(this, "queue")
        if (after == "remove" && key !in ids) return@write false
        val wire = episode.wire(0, false).apply { remove("kind"); remove("completed"); remove("positionMs") }
        val change = BrinkQueueDelta.edit(key, after, wire.takeUnless { key in ids })
        val previous = ids.toList()
        BrinkQueueDelta.apply(ids, change)
        if (ids == previous) return@write false
        val mutation = UUID.randomUUID().toString()
        val stamp = System.currentTimeMillis()
        put(this, "queued", key, wire, stamp, mutation, "", false)
        // Multiple edits of the same episode must keep their original order and retry identity.
        enqueue(this, "queue", "item:$key", change, false, stamp, mutation)
        setSetting(this, "queue", JSONArray(ids).toString())
        true
    }.also { if (it) queueChanges.update { version -> version + 1 } }

    private fun receiveQueue(db: SQLiteDatabase, rows: JSONArray) {
        var server: MutableList<String>? = null
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val edit = BrinkQueueDelta.read(row) ?: continue
            val key = edit.getString("key")
            val mutation = row.getString("mutationID")
            db.delete("outbox", "kind='queue' AND mutation=?", arrayOf(mutation))
            val episode = edit.optJSONObject("episode")
            if (episode != null) {
                if (WatchPodcastEpisode.fromWire(episode) == null) continue
                put(db, "queued", key, episode, 0, mutation, "", false)
            }
            val ids = server ?: order(db, "serverQueue").also { server = it }
            BrinkQueueDelta.apply(ids, edit)
        }
        val ids = server ?: return
        setSetting(db, "serverQueue", JSONArray(ids).toString())
        db.rawQuery("SELECT body FROM outbox WHERE kind='queue' ORDER BY rowid", null).use { pending ->
            while (pending.moveToNext()) BrinkQueueDelta.apply(ids, JSONObject(pending.getString(0)).getJSONObject("payload"))
        }
        val keep = ids.toHashSet()
        val touched = (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            if (row.optString("entityType") == "queue") row.optJSONObject("payload")?.optString("key") else null
        }
        (order(db, "queue") + touched).distinct().filterNot { it in keep }.forEach {
            db.delete("entities", "kind='queued' AND id=?", arrayOf(it))
        }
        setSetting(db, "queue", JSONArray(ids).toString())
    }

    fun bindAccount(id: String): Boolean = write {
        val owner = setting(this, "owner")
        if (owner != null && owner != id) false else {
            setSetting(this, "owner", id)
            true
        }
    }

    fun prepareScope(scope: String) = write {
        val old = setting(this, "scope")
        if (old == scope) return@write
        setSetting(this, "scope", scope)
        setSetting(this, "cursor", "0")
        if (old == null) return@write
        // A newly linked library gets live items, never another scope's deletions.
        delete("outbox", null, null)
        delete("entities", "kind='queued'", null)
        delete("settings", "key IN ('queue','serverQueue')", null)
        setSetting(this, "seed", "")
        queueChanges.update { it + 1 }
    }

    fun batch(): WatchSyncBatch = write {
        setting(this, "seed")?.let { after ->
            rawQuery("""SELECT kind,id,value,stamp FROM entities WHERE deleted=0 AND kind!='queued' AND (kind || ':' || id)>?
                ORDER BY kind,id LIMIT ?""", arrayOf(after, SEED_LIMIT.toString())).use { rows ->
                var last: String? = null
                while (rows.moveToNext()) {
                    val kind = rows.getString(0)
                    val id = rows.getString(1)
                    enqueue(this, kind, id, JSONObject(rows.getString(2)), false, rows.getLong(3), UUID.randomUUID().toString(), keepExisting = true)
                    last = "$kind:$id"
                }
                if (last == null) delete("settings", "key='seed'", null) else setSetting(this, "seed", last)
            }
        }
        val mutations = JSONArray()
        rawQuery("SELECT body FROM outbox ORDER BY rowid LIMIT ?", arrayOf(BATCH_SIZE.toString())).use {
            while (it.moveToNext()) mutations.put(JSONObject(it.getString(0)))
        }
        WatchSyncBatch(setting(this, "cursor")?.toLongOrNull() ?: 0L, mutations)
    }

    fun apply(scope: String, requested: WatchSyncBatch, reply: JSONObject) {
        val rows = reply.getJSONArray("changes")
        var historyChanged = false
        var queueChanged = false
        write(publish = rows.length() > 0) {
            check(setting(this, "scope") == scope)
            val cursor = reply.getLong("cursor")
            check(cursor >= requested.cursor && requested.cursor == (setting(this, "cursor")?.toLongOrNull() ?: 0L))
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                applyChange(this, row)
                if (row.optString("entityType") == "history") historyChanged = true
                if (row.optString("entityType") == "queue") queueChanged = true
            }
            receiveQueue(this, rows)
            for (index in 0 until requested.mutations.length()) {
                val mutation = requested.mutations.getJSONObject(index)
                if (mutation.getString("entityType") == "queue") continue // wait for the ordered echo
                // A concurrent local edit has a different UUID and remains queued.
                delete("outbox", "kind=? AND id=? AND mutation=?", arrayOf(mutation.getString("entityType"),
                    mutation.getString("entityID"), mutation.getString("id")))
            }
            setSetting(this, "cursor", cursor.toString())
        }
        if (queueChanged) queueChanges.update { it + 1 }
        if (historyChanged) remoteChanges.update { it + 1 }
    }

    fun pending(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM outbox LIMIT 1", null).use { it.moveToFirst() } ||
        setting(readableDatabase, "seed") != null

    private fun applyChange(db: SQLiteDatabase, change: JSONObject) {
        val kind = change.optString("entityType")
        val id = change.optString("entityID")
        val payload = change.optJSONObject("payload") ?: return
        val deleted = change.optString("operation") == "delete"
        val value = when {
            kind == "follow" && payload.optString("kind") == "follow" && podcast(payload)?.key == id -> payload
            kind == "history" && payload.optString("kind") == "linked-resume-v1" &&
                WatchPodcastEpisode.fromWire(payload)?.id == id && !deleted && payload.optLong("positionMs", -1) in 0..31_536_000_000L -> payload
            else -> return
        }
        val stamp = Instant.parse(change.getString("clientModifiedAt")).toEpochMilli()
        val winner = change.getString("mutationID")
        val device = change.getString("deviceID")
        val before = entity(db, kind, id)
        if (before != null && (before.winner == winner || compareValuesBy(
                Entity(value, stamp, winner, device, deleted), before, Entity::stamp, Entity::winner, Entity::device) <= 0)) return
        put(db, kind, id, value, stamp, winner, device, deleted)
    }

    private data class Entity(val value: JSONObject, val stamp: Long, val winner: String, val device: String, val deleted: Boolean)

    private fun entity(db: SQLiteDatabase, kind: String, id: String): Entity? = db.rawQuery(
        "SELECT value,stamp,winner,device,deleted FROM entities WHERE kind=? AND id=?", arrayOf(kind, id),
    ).use { if (it.moveToFirst()) Entity(JSONObject(it.getString(0)), it.getLong(1), it.getString(2), it.getString(3), it.getInt(4) != 0) else null }

    private fun edit(db: SQLiteDatabase, kind: String, id: String, value: JSONObject, deleted: Boolean, now: Long) {
        val mutation = UUID.randomUUID().toString()
        val stamp = maxOf(now, (entity(db, kind, id)?.stamp ?: 0) + 1)
        put(db, kind, id, value, stamp, mutation, "", deleted)
        enqueue(db, kind, id, value, deleted, stamp, mutation)
    }

    private fun put(db: SQLiteDatabase, kind: String, id: String, value: JSONObject, stamp: Long, winner: String, device: String, deleted: Boolean) {
        db.execSQL("INSERT OR REPLACE INTO entities VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any>(kind, id, value.toString(), stamp, winner, device, if (deleted) 1 else 0))
    }

    private fun enqueue(db: SQLiteDatabase, kind: String, id: String, value: JSONObject, deleted: Boolean, stamp: Long,
        mutation: String, keepExisting: Boolean = false) {
        val body = JSONObject().put("entityType", kind).put("entityID", id).put("id", mutation)
            .put("clientModifiedAt", Instant.ofEpochMilli(stamp).toString()).put("payload", value)
            .put("operation", if (deleted) "delete" else "upsert")
        val conflict = if (keepExisting) "IGNORE" else "REPLACE"
        db.execSQL("INSERT OR $conflict INTO outbox VALUES(?,?,?,?)", arrayOf(kind, if (kind == "queue") mutation else id, mutation, body.toString()))
    }

    private fun cache(db: SQLiteDatabase, episode: WatchPodcastEpisode, rank: Int, stamp: Long) {
        db.execSQL("""INSERT INTO episode_cache VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
            feed=excluded.feed, rank=CASE WHEN excluded.rank >= 0 THEN excluded.rank ELSE rank END,
            value=excluded.value, touched=excluded.touched""",
            arrayOf<Any>(episode.id, episode.podcast.key, rank, episode.wire(0, false).toString(), stamp))
    }

    private fun trimCache(db: SQLiteDatabase) {
        db.execSQL("""DELETE FROM episode_cache WHERE id IN
            (SELECT id FROM episode_cache ORDER BY touched DESC,id LIMIT -1 OFFSET 600)""")
    }

    private fun setting(db: SQLiteDatabase, key: String): String? =
        db.rawQuery("SELECT value FROM settings WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun setSetting(db: SQLiteDatabase, key: String, value: String) {
        db.execSQL("INSERT OR REPLACE INTO settings VALUES(?,?)", arrayOf(key, value))
    }

    private fun <T> write(publish: Boolean = false, action: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        val result = try { db.action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
        if (publish) changes.update { it + 1 }
        return result
    }

    private fun <T> Cursor.read(readRow: Cursor.() -> T?): List<T> = buildList {
        while (moveToNext()) readRow()?.let(::add)
    }

    private fun podcast(value: JSONObject): WatchPodcast? = watchHttps(value.optString("feedURL"))?.let { url ->
        WatchPodcast(url, value.optString("title").take(160).ifBlank { url }, value.optString("artistName").take(160),
            watchHttps(value.optString("artworkURL")).orEmpty())
    }

    private fun position(value: JSONObject) = WatchPosition(value.optLong("positionMs").coerceAtLeast(0), value.optBoolean("completed"))

    companion object {
        const val BATCH_SIZE = 12
        private const val SEED_LIMIT = 24
    }
}
