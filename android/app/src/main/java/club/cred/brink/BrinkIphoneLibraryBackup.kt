package club.cred.brink

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.net.URI
import java.util.Locale
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException
import org.json.JSONArray
import org.json.JSONObject

/** Stages the Apple backup's library snapshot before any Android library rows change. */
internal class BrinkIphoneLibraryBackup private constructor(
    private val file: File,
    private val staged: SQLiteDatabase,
    val preview: RestorePreview,
    private val playbackPreferences: JSONObject,
    private val listenedTotal: Long,
) : Closeable {
    override fun close() {
        staged.close()
        file.delete()
    }

    /** Runs inside the same transaction and restore fence as an Android backup. */
    fun merge(context: Context) {
        mergeCatalog(context)
        mergeCollections(context)
        mergeListening(context)
    }

    private fun mergeCatalog(context: Context) {
        val repository = BrinkRepository(context)
        val savedShows = BrinkCatalogStore.showIds(context)
        val feedOwners = linkedMapOf<String, String>()
        for (id in savedShows) {
            val feed = BrinkCatalogStore.header(context, id).optString("feedUrl")
            feedKey(feed)?.let { feedOwners.putIfAbsent(it, id) }
        }
        staged.beginTransaction()
        try {
            staged.rawQuery("SELECT key, feed FROM shows ORDER BY followed DESC, rowid", null).use { rows ->
                while (rows.moveToNext()) {
                    val key = rows.getString(0)
                    val feed = rows.getString(1)
                    val target = feedOwners[feed] ?: if (feed.isEmpty()) key
                        else "feed-" + BrinkFeedParser.stableId(repository.normalizedFeedUrl(feed))
                    staged.execSQL("UPDATE shows SET target = ? WHERE key = ?", arrayOf(target, key))
                }
            }
            BrinkCatalogStore.replace(context) { writer ->
                for (id in savedShows) {
                    val header = BrinkCatalogStore.header(context, id)
                    val additions = staged.rawQuery("SELECT 1 FROM episodes JOIN shows ON shows.key = episodes.show_key WHERE shows.target = ? LIMIT 1", arrayOf(id))
                        .use { it.moveToFirst() }
                    if (additions) {
                        // Match by enclosure within the same feed. Keep the Android ID, metadata
                        // and episode order so local likes, downloads and resume records survive.
                        for (episode in BrinkCatalogStore.browseKeys(context, id)) {
                            val audio = mediaKey(episode.audio) ?: continue
                            staged.execSQL("""UPDATE episodes SET target = ?, matched = 1
                                WHERE audio_key = ? AND matched = 0 AND show_key IN (SELECT key FROM shows WHERE target = ?)""",
                                arrayOf(episode.id, audio, id))
                        }
                        val missing = staged.rawQuery("""SELECT 1 FROM episodes JOIN shows ON shows.key = episodes.show_key
                            WHERE shows.target = ? AND episodes.matched = 0 LIMIT 1""", arrayOf(id)).use { it.moveToFirst() }
                        if (missing) {
                            val target = writer.continueShow(id)
                            BrinkCatalogStore.episodeIds(context, id).forEach(target::keepEpisode)
                            appendEpisodes(target, id, header.optString("feedUrl"), header.getString("title"))
                            target.finish(header)
                        } else writer.keepShow(id)
                    } else writer.keepShow(id)
                }
                val saved = savedShows.toHashSet()
                staged.rawQuery("SELECT target, feed, title, publisher, artwork, genres FROM shows ORDER BY followed DESC, rowid", null).use { rows ->
                    while (rows.moveToNext()) {
                        val id = rows.getString(0)
                        if (!saved.add(id)) continue
                        val feed = rows.getString(1)
                        val title = rows.getString(2)
                        val genres = BrinkShowGenres.fromJson(JSONArray(rows.getString(5)))
                        val header = Show(id, title, rows.getString(3), genres.firstOrNull() ?: "Podcast",
                            "", BrinkArtworkFallback.forShow(id), emptyList(), feed, rows.getString(4), genres = genres)
                        val target = writer.beginShow()
                        appendEpisodes(target, id, feed, title)
                        target.finish(BrinkCatalogCodec.header(header))
                    }
                }
            }
            staged.setTransactionSuccessful()
        } finally {
            staged.endTransaction()
        }
    }

    private fun appendEpisodes(show: BrinkCatalogStore.ShowWriter, showId: String, feed: String, title: String) {
        staged.rawQuery("""SELECT episodes.target, audio, episodes.artwork, episodes.title, duration, published
            FROM episodes JOIN shows ON shows.key = episodes.show_key
            WHERE shows.target = ? AND episodes.matched = 0 ORDER BY published DESC, episodes.rowid""", arrayOf(showId)).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val published = rows.getLong(5)
                val date = if (published > 0) episodeDate.format(Instant.ofEpochMilli(published).atZone(ZoneId.systemDefault())) else ""
                val episode = Episode(id, showId, rows.getString(3), title, "", rows.getString(1), rows.getLong(4),
                    date, BrinkArtworkFallback.forShow(showId), artworkUrl = rows.getString(2), feedUrl = feed,
                    publishedAt = published)
                show.episode(BrinkCatalogCodec.episode(episode))
            }
        }
    }

    private fun mergeCollections(context: Context) {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        val followed = prefs.getStringSet("followed", emptySet()).orEmpty().toMutableSet()
        staged.rawQuery("SELECT target FROM shows WHERE followed = 1 ORDER BY rowid", null).use { rows ->
            while (rows.moveToNext()) followed += rows.getString(0)
        }
        val liked = prefs.getStringSet("liked", emptySet()).orEmpty() + episodeIds("starred")
        val savedBookmarks = prefs.getString("bookmarks", "[]").orEmpty()
        val collectionsBudget = BrinkBackupJson.Budget(BrinkBackupJson.MAX_METADATA_CHARS)
        collectionsBudget.take(savedBookmarks.length)
        val bookmarks = JSONArray(savedBookmarks)
        val bookmarksByPosition = (0 until bookmarks.length()).associateTo(HashMap()) {
            val row = bookmarks.getJSONObject(it)
            (row.getString("episode") to row.getLong("position")) to row
        }
        items("bookmarks") { rows ->
            val episode = rows.getString(0)
            val position = rows.getLong(2)
            val note = rows.getString(4)
            val key = episode to position
            val existing = bookmarksByPosition[key]
            if (existing == null) {
                require(note.length <= MAX_BOOKMARK_NOTE_CHARS) { "An iPhone bookmark note is too long. Shorten it on iPhone and export again." }
                collectionsBudget.take(episode.length + note.length + 60)
                val bookmark = JSONObject().put("episode", episode).put("position", position).put("note", note)
                bookmarks.put(bookmark)
                bookmarksByPosition[key] = bookmark
            } else if (note.isNotBlank()) {
                // Sync uses the episode and position as the bookmark's identity. Keep both notes in that bookmark.
                val previous = existing.optString("note")
                if ("\n\n$note\n\n" !in "\n\n$previous\n\n") {
                    val merged = if (previous.isBlank()) note else "$previous\n\n$note"
                    require(merged.length <= MAX_BOOKMARK_NOTE_CHARS) { "Notes for an iPhone bookmark are too long to combine. Shorten them on iPhone and export again." }
                    collectionsBudget.take(merged.length - previous.length)
                    existing.put("note", merged)
                }
            }
        }

        val savedPlaylists = prefs.getString("playlists", "[]").orEmpty()
        collectionsBudget.take(savedPlaylists.length)
        val playlists = JSONArray(savedPlaylists)
        val knownPlaylists = (0 until playlists.length()).mapTo(HashSet()) { playlists.getJSONObject(it).getString("id") }
        staged.rawQuery("SELECT rowid, label, ref FROM items WHERE kind = 'playlist' ORDER BY rowid", null).use { rows ->
            while (rows.moveToNext()) {
                val id = "iphone-" + BrinkFeedParser.stableId(rows.getString(2).lowercase(Locale.ROOT))
                if (!knownPlaylists.add(id)) continue
                val name = rows.getString(1)
                collectionsBudget.take(id.length + name.length + 50)
                val ids = episodeIds("playlist-member", rows.getString(0)) { collectionsBudget.take(it.length + 4) }
                playlists.put(JSONObject().put("id", id).put("name", name).put("episodes", JSONArray(ids)))
            }
        }

        val collections = BrinkCollectionsStore(context)
        val current = collections.snapshot()
        val folders = current.folders.toMutableList()
        val folderIds = folders.mapTo(HashSet(), BrinkFolder::id)
        val assigned = folders.flatMapTo(HashSet(), BrinkFolder::showIds)
        staged.rawQuery("SELECT rowid, label, ref FROM items WHERE kind = 'folder' ORDER BY rowid", null).use { rows ->
            while (rows.moveToNext()) {
                val id = "iphone-" + BrinkFeedParser.stableId(rows.getString(2).lowercase(Locale.ROOT))
                if (!folderIds.add(id)) continue
                val members = staged.rawQuery("""SELECT shows.target FROM items JOIN shows ON shows.key = items.ref
                    WHERE items.kind = 'folder-member' AND items.owner = ? ORDER BY items.rowid""", arrayOf(rows.getString(0))).use { members ->
                    buildList { while (members.moveToNext()) if (assigned.add(members.getString(0))) add(members.getString(0)) }
                }
                folders += BrinkFolder(id, rows.getString(1), members)
            }
        }
        collections.save(current.copy(folders = folders))

        val editor = prefs.edit().putStringSet("followed", followed).putStringSet("liked", liked)
            .putString("bookmarks", bookmarks.toString()).putString("playlists", playlists.toString())
        val rate = playbackPreferences.optDouble("playbackRate").toFloat()
        if (!prefs.contains("speed") && rate in .5f..5f) editor.putFloat("speed", rate)
        for (key in listOf("skipBackSeconds", "skipForwardSeconds")) {
            val seconds = playbackPreferences.optInt(key)
            if (!prefs.contains(key) && seconds in 5..120) editor.putInt(key, seconds)
        }
        check(editor.commit()) { "Brink could not save the imported library" }

        val player = BrinkPlaybackStore(context)
        val playback = player.snapshot()
        val queue = (playback.queue + episodeIds("upNext").filter { it != playback.currentId }).distinct()
        if (queue != playback.queue) player.save(playback.copy(queue = queue))
    }

    private fun mergeListening(context: Context) {
        BrinkProgress(context).fillFromIphone { current ->
            val resumes = current.resumes.toMutableMap()
            val completed = current.completed.toMutableSet()
            val history = current.history.associateBy(ListeningEntry::episodeId).toMutableMap()
            items("history", "ORDER BY items.at DESC LIMIT 500") { rows ->
                val id = rows.getString(0)
                history.putIfAbsent(id, ListeningEntry(id, current.resumes[id]?.positionMs ?: 0, 0, rows.getLong(1)))
            }
            items("inProgress", "ORDER BY items.at DESC") { rows ->
                val id = rows.getString(0)
                if (id !in completed) {
                    val entry = ListeningEntry(id, rows.getLong(2), 0, rows.getLong(1))
                    resumes.putIfAbsent(id, entry)
                }
            }
            items("inProgress", "ORDER BY items.at DESC LIMIT 500") { rows ->
                val id = rows.getString(0)
                val entry = resumes[id]
                if (entry != null && entry.lastPlayedAt > (history[id]?.lastPlayedAt ?: 0L)) history[id] = entry
            }
            items("history", "AND items.completed = 1") { rows ->
                val id = rows.getString(0)
                if ((resumes[id]?.lastPlayedAt ?: Long.MIN_VALUE) < rows.getLong(1) && id !in current.resumes) {
                    completed += id
                    resumes.remove(id)
                }
            }
            current.copy(history = history.values.sortedByDescending(ListeningEntry::lastPlayedAt).take(BrinkProgressPolicy.HISTORY_LIMIT),
                resumes = resumes, completed = completed, totalMs = maxOf(current.totalMs, listenedTotal))
        }
    }

    private fun items(kind: String, suffix: String = "", visit: (Cursor) -> Unit) {
        staged.rawQuery("""SELECT episodes.target, items.at, items.position, items.completed, items.label
            FROM items JOIN episodes ON episodes.key = items.ref WHERE items.kind = ? $suffix""", arrayOf(kind)).use {
            while (it.moveToNext()) visit(it)
        }
    }

    private fun episodeIds(kind: String, owner: String = "", accept: (String) -> Unit = {}): List<String> =
        staged.rawQuery("""SELECT episodes.target FROM items JOIN episodes ON episodes.key = items.ref
            WHERE items.kind = ? AND items.owner = ? ORDER BY items.rowid""", arrayOf(kind, owner)).use { rows ->
            buildSet {
                while (rows.moveToNext()) {
                    val id = rows.getString(0)
                    if (add(id)) accept(id)
                }
            }.toList()
        }

    private class Parser(private val db: SQLiteDatabase, private val checkActive: () -> Unit) {
        var date = 0L
        var preferences = JSONObject()
        var total = 0L

        fun parse(reader: JsonReader) {
            var foundLibrary = false
            var version = 0
            fields(reader) { field ->
                when (field) {
                    "schemaVersion" -> {
                        version = reader.nextInt()
                        require(version == 1) { "This iPhone backup version isn’t supported" }
                    }
                    "generatedAt" -> date = date(reader.nextDouble())
                    "library" -> {
                        foundLibrary = true
                        library(reader)
                    }
                    else -> reader.skipValue()
                }
            }
            require(version == 1 && foundLibrary && reader.peek() == JsonToken.END_DOCUMENT) {
                "This iPhone backup version isn’t supported"
            }
        }

        private fun library(reader: JsonReader) {
            var version = 0
            var foundPodcasts = false
            fields(reader) { field ->
                when (field) {
                    "schemaVersion" -> version = reader.nextInt()
                    "podcasts" -> {
                        foundPodcasts = true
                        array(reader) { podcast(record(reader)) }
                    }
                    "upNext", "starred" -> array(reader) { episode(record(reader))?.let { item(field, it) } }
                    "inProgress", "history", "bookmarks" -> array(reader) { detail(field, record(reader)) }
                    "folders" -> array(reader) { folder(record(reader)) }
                    "playlists" -> array(reader) { playlist(reader) }
                    "preferences" -> preferences = record(reader)
                    "listeningStats" -> if (reader.peek() == JsonToken.NULL) reader.nextNull()
                        else total = milliseconds(record(reader).optDouble("totalSeconds", 0.0))
                    else -> reader.skipValue()
                }
            }
            require(version == 1 && foundPodcasts) { "This iPhone backup library isn’t supported" }
        }

        private fun podcast(row: JSONObject) {
            val feed = feedKey(row.getString("feedURL")) ?: return
            val name = row.getString("name").take(500).ifBlank { "Podcast" }
            val artist = row.getString("artistName").take(500)
            val artwork = media(row.getString("artworkURL")).orEmpty()
            val genres = BrinkShowGenres.fromJson(row.optJSONArray("genres"))
            show(feed, feed, name, artwork)
            db.execSQL("""UPDATE shows SET title = ?, publisher = ?, artwork = ?, genres = ?, followed = 1
                WHERE key = ?""", arrayOf(name, artist, artwork, JSONArray(genres).toString(), feed))
        }

        private fun show(key: String, feed: String, name: String, artwork: String) {
            db.execSQL("INSERT OR IGNORE INTO shows(key, feed, title, artwork) VALUES (?, ?, ?, ?)",
                arrayOf(key, feed, name, artwork))
        }

        private fun episode(row: JSONObject): String? {
            val audio = httpsMedia(row.getString("audioURL")) ?: return null
            val canonicalAudio = mediaKey(audio) ?: return null
            val name = row.getString("podcastTitle").take(500).ifBlank { "Podcast" }
            val feed = feedKey(row.optString("feedURL")).orEmpty()
            val showKey = feed.ifBlank { "iphone-show-" + BrinkFeedParser.stableId(name.lowercase(Locale.ROOT)) }
            val id = BrinkFeedParser.stableId("$showKey|$canonicalAudio")
            val artwork = media(row.optString("artworkURL")).orEmpty()
            show(showKey, feed, name, artwork)
            db.execSQL("""INSERT OR IGNORE INTO episodes(key, show_key, audio_key, audio, artwork, title, duration, published, target)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", arrayOf<Any>(id, showKey, canonicalAudio, audio, artwork,
                row.getString("title").take(1000).ifBlank { "Episode" }, milliseconds(row.getDouble("duration")) / 1000,
                date(row.optDouble("publishedAt")), BrinkFeedParser.stableId("iphone-episode:$id")))
            return id
        }

        private fun detail(kind: String, row: JSONObject) {
            val id = episode(row.getJSONObject("episode")) ?: return
            when (kind) {
                "inProgress" -> item(kind, id, at = date(row.getDouble("lastPlayed")), position = milliseconds(row.getDouble("currentTime")))
                "history" -> item(kind, id, at = date(row.getDouble("completedAt")), completed = row.optBoolean("isCompleted", true))
                "bookmarks" -> {
                    val note = row.getString("note")
                    val title = row.optString("title").takeUnless { it.isBlank() || row.isNull("title") }
                    val text = listOfNotNull(title, note.takeIf(String::isNotBlank)).joinToString("\n")
                    item(kind, id, label = text, position = milliseconds(row.getDouble("timestampSeconds")))
                }
            }
        }

        private fun folder(row: JSONObject) {
            val owner = item("folder", row.getString("id"), label = row.getString("name").trim().take(80).ifBlank { "Folder" })
            val feeds = row.getJSONArray("podcastFeedURLs")
            for (index in 0 until feeds.length()) {
                val feed = feedKey(feeds.getString(index)) ?: continue
                item("folder-member", feed, owner)
            }
        }

        private fun playlist(reader: JsonReader) {
            // The source JSON encoder can put the ID after the episodes. Give
            // the playlist a staging row first so members can be written as read.
            val owner = item("playlist", "")
            var id = ""
            var name = ""
            fields(reader) { field ->
                when (field) {
                    "id" -> id = reader.nextString()
                    "name" -> name = reader.nextString().trim().take(120)
                    "episodes" -> array(reader) { episode(record(reader))?.let { item("playlist-member", it, owner) } }
                    else -> reader.skipValue()
                }
            }
            require(id.isNotBlank() && id.length <= 4096) { "Invalid iPhone playlist identifier" }
            db.execSQL("UPDATE items SET ref = ?, label = ? WHERE rowid = ?", arrayOf(id, name.ifBlank { "Playlist" }, owner))
        }

        private fun item(kind: String, ref: String, owner: String = "", label: String = "", at: Long = 0,
            position: Long = 0, completed: Boolean = false): String =
            db.compileStatement("INSERT INTO items(kind, ref, owner, label, at, position, completed) VALUES (?, ?, ?, ?, ?, ?, ?)").use {
                it.bindAllArgsAsStrings(arrayOf(kind, ref, owner, label, at.toString(), position.toString(), if (completed) "1" else "0"))
                it.executeInsert().toString()
            }

        private fun fields(reader: JsonReader, visit: (String) -> Unit) {
            val seen = HashSet<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                checkActive()
                val field = reader.nextName()
                require(field.length <= 128 && seen.size < 128 && seen.add(field)) { "Invalid iPhone backup fields" }
                visit(field)
            }
            reader.endObject()
        }

        private fun array(reader: JsonReader, visit: () -> Unit) {
            var count = 0
            reader.beginArray()
            while (reader.hasNext()) {
                checkActive()
                require(++count <= 500_000) { "The iPhone backup has too many records" }
                visit()
            }
            reader.endArray()
        }

        private fun record(reader: JsonReader) = BrinkBackupJson.readValue(reader) as? JSONObject
            ?: error("Invalid record in iPhone backup")
    }

    companion object {
        internal const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private const val MAX_BOOKMARK_NOTE_CHARS = 20_000
        private const val MAX_EXPANDED_BYTES = 128L * 1024 * 1024
        private val episodeDate = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
        private val magic = byteArrayOf(0x42, 0x52, 0x4B, 0x42)

        fun prepare(context: Context, input: InputStream, checkActive: () -> Unit): BrinkIphoneLibraryBackup {
            val cachePrefix = "brink-iphone-backup-"
            val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(1)
            context.cacheDir.listFiles().orEmpty().asSequence()
                .filter { it.name.startsWith(cachePrefix) && it.lastModified() in 1 until cutoff }.take(8)
                .forEach(File::delete)
            val file = File.createTempFile(cachePrefix, ".db", context.cacheDir)
            var opened: SQLiteDatabase? = null
            try {
                val db = SQLiteDatabase.openOrCreateDatabase(file, null)
                opened = db
                db.setMaximumSize(192L * 1024 * 1024)
                db.execSQL("CREATE TABLE shows (key TEXT PRIMARY KEY, feed TEXT NOT NULL, title TEXT NOT NULL, publisher TEXT NOT NULL DEFAULT '', artwork TEXT NOT NULL, genres TEXT NOT NULL DEFAULT '[]', followed INTEGER NOT NULL DEFAULT 0, target TEXT)")
                db.execSQL("CREATE INDEX show_target ON shows(target)")
                db.execSQL("CREATE TABLE episodes (key TEXT PRIMARY KEY, show_key TEXT NOT NULL, audio_key TEXT NOT NULL, audio TEXT NOT NULL, artwork TEXT NOT NULL, title TEXT NOT NULL, duration INTEGER NOT NULL, published INTEGER NOT NULL, target TEXT NOT NULL, matched INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE INDEX episode_identity ON episodes(show_key, audio_key)")
                db.execSQL("CREATE TABLE items (kind TEXT NOT NULL, ref TEXT NOT NULL, owner TEXT NOT NULL, label TEXT NOT NULL, at INTEGER NOT NULL, position INTEGER NOT NULL, completed INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX item_source ON items(kind, owner)")
                val parser = Parser(db, checkActive)
                db.beginTransaction()
                try {
                    expand(input, checkActive) { parser.parse(it) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                fun count(query: String) = db.rawQuery(query, null).use { it.moveToFirst(); it.getInt(0) }
                return BrinkIphoneLibraryBackup(file, db,
                    RestorePreview(count("SELECT count(*) FROM shows"), count("SELECT count(*) FROM episodes"),
                        count("SELECT count(*) FROM items WHERE kind = 'bookmarks'"),
                        count("SELECT count(*) FROM items WHERE kind = 'playlist'"), parser.date, fromIphone = true),
                    parser.preferences, parser.total)
            } catch (failure: Throwable) {
                opened?.close()
                file.delete()
                throw failure
            }
        }

        internal fun expand(input: InputStream, checkActive: () -> Unit, parse: (JsonReader) -> Unit) {
            val compressed = LimitedInput(input, MAX_FILE_BYTES, checkActive).buffered()
            require(magic.all { compressed.read() == it.toInt() }) { "Choose a .brinkbackup file exported from Brink on iPhone" }
            // Foundation NSData CompressionAlgorithm.zlib uses RFC 1951 raw DEFLATE.
            val inflater = Inflater(true)
            try {
                val stream = InflaterInputStream(compressed, inflater, 16 * 1024)
                BrinkBackupJson.reader(LimitedInput(stream, MAX_EXPANDED_BYTES, checkActive)).use {
                    parse(it)
                    require(inflater.finished() && inflater.remaining == 0 && compressed.read() == -1) { "The iPhone backup is incomplete or contains trailing data" }
                }
            } catch (failure: IOException) {
                if (failure is EOFException || failure is ZipException || failure is MalformedJsonException) {
                    throw IllegalArgumentException("This iPhone backup is damaged or incomplete. Export a new copy from Brink on iPhone and try again.", failure)
                }
                throw failure
            } finally {
                inflater.end()
            }
        }

        private fun media(raw: String): String? {
            if (raw.isBlank() || raw.length > 20_000) return null
            val uri = runCatching { URI(raw) }.getOrNull() ?: return null
            return raw.takeIf { uri.userInfo == null && !uri.host.isNullOrBlank() &&
                (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) }
        }

        private fun httpsMedia(raw: String): String? = media(raw)?.let {
            if (it.startsWith("http://", ignoreCase = true)) "https://" + it.substring(7) else it
        }

        private fun mediaKey(raw: String): String? = httpsMedia(raw)?.let(BrinkFeedParser::stableId)
        private fun feedKey(raw: String): String? = media(raw)?.let {
            val url = URI(it)
            URI("https://" + url.host.lowercase(Locale.ROOT) + (if (url.port in listOf(-1, 80, 443)) "" else ":${url.port}") +
                url.rawPath.ifBlank { "/" } + (url.rawQuery?.let { query -> "?$query" } ?: "")).toASCIIString()
        }

        /** Swift Codable dates are seconds since 2001-01-01. */
        private fun date(seconds: Double): Long =
            if (seconds.isFinite()) (seconds * 1000).toLong()
                .coerceIn(-978_307_200_000L, 253_402_300_799_000L) + 978_307_200_000L else 0L
        private fun milliseconds(seconds: Double): Long = requireNotNull(seconds.takeIf { it.isFinite() })
            .coerceIn(0.0, 253_402_300_799.0).times(1000).toLong()
    }

    private class LimitedInput(input: InputStream, private val maximum: Long, private val checkActive: () -> Unit) :
        FilterInputStream(input) {
        private var bytes = 0L
        override fun read(): Int {
            checkActive()
            return super.read().also { if (it != -1) consume(1) }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            checkActive()
            return super.read(buffer, offset, length).also { if (it > 0) consume(it) }
        }
        private fun consume(count: Int) {
            bytes += count
            require(bytes <= maximum) { "The iPhone backup exceeds the safe import size" }
        }
    }
}
