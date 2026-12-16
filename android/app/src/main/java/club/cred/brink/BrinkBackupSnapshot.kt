package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.ensureActive

/** One portable format for file exports and Google Drive recovery. Audio and credentials are excluded. */
internal object BrinkBackupSnapshot {
    private data class Snapshot(val metadata: JSONObject, val shows: List<String>, val catalog: Long, val epoch: Long,
        val downloaded: Set<String> = emptySet())
    private class CatalogChanged : BrinkUserFailure(R.string.brink_ui2_backup_library_changed)

    /**
     * Publisher text every feed serves again: about 70% of a large library's backup. Restore clears the feed validators,
     * so the first refresh afterwards re-reads each feed and puts this text back.
     */
    internal val refetchableFields = setOf("description", "notesHtml")

    private fun MutableSet<String>.ids(rows: JSONArray?) {
        if (rows != null) for (i in 0 until rows.length()) rows.optString(i).takeIf { it.isNotEmpty() }?.let(::add)
    }
    private fun MutableSet<String>.field(rows: JSONArray?, key: String, keep: (JSONObject) -> Boolean = { true }) {
        if (rows != null) for (i in 0 until rows.length()) rows.optJSONObject(i)?.takeIf(keep)?.optString(key)?.takeIf { it.isNotEmpty() }?.let(::add)
    }

    /** Episodes the listener acted on keep their notes in a backup, including ones a feed may no longer serve. */
    internal fun keptBodies(metadata: JSONObject): Set<String> = buildSet {
        ids(metadata.optJSONArray("liked"))
        ids(metadata.optJSONArray("queue"))
        field(metadata.optJSONArray("bookmarks"), "episode")
        metadata.optJSONArray("playlists")?.let { rows -> for (i in 0 until rows.length()) ids(rows.optJSONObject(i)?.optJSONArray("episodes")) }
        field(metadata.optJSONObject("progress")?.optJSONArray("resumes"), "id") { it.optLong("position") > 0 }
    }

    /**
     * Episode rows a trimmed backup keeps: every episode the listener's data points at, so restore validation passes and
     * played or saved episodes survive a feed that drops them. Every other row comes back from its feed on the refresh
     * after a restore. Feed back-catalogues are most of a large library, so this keeps backups far below the size limits.
     */
    internal fun keptEpisodes(metadata: JSONObject, downloaded: Set<String> = emptySet()): Set<String> = buildSet {
        addAll(keptBodies(metadata))
        metadata.optJSONObject("progress")?.let { progress ->
            field(progress.optJSONArray("history"), "id")
            field(progress.optJSONArray("resumes"), "id")
            ids(progress.optJSONArray("completed"))
        }
        field(metadata.optJSONObject("archive")?.optJSONArray("entries"), "id")
        metadata.optJSONObject("playback")?.let { playback -> if (!playback.isNull("current")) playback.optString("current").takeIf { it.isNotEmpty() }?.let(::add) }
        addAll(downloaded)
    }

    /**
     * Optional links restore accepts only as web URLs. Anything else can never load, such as the starter catalog's
     * `assets/…` artwork the APK does not ship, so a backup leaves it out instead of failing its own validation.
     */
    private val webOnlyShowFields = setOf("artworkUrl", "feedUrl")
    private val webOnlyEpisodeFields = setOf("artworkUrl", "feedUrl", "link", "chaptersUrl")

    /** The same rule as restore's validation: an HTTP(S) URI with a host and no user info. */
    internal fun webLink(value: String): Boolean = runCatching { java.net.URI(value) }.getOrNull()?.let { uri ->
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
    } == true

    private fun unloadable(key: String, value: Any?, fields: Set<String>) =
        key in fields && value is String && value.isNotBlank() && !webLink(value)

    private fun writeObject(writer: android.util.JsonWriter, value: JSONObject, skip: (String, Any?) -> Boolean) {
        writer.beginObject()
        value.keys().forEach { key -> val item = value.get(key); if (!skip(key, item)) { writer.name(key); BrinkBackupJson.writeValue(writer, item) } }
        writer.endObject()
    }

    internal fun writeEpisode(writer: android.util.JsonWriter, episode: JSONObject, kept: Set<String>) {
        val keepBody = episode.optString("id") in kept
        writeObject(writer, episode) { key, item -> (!keepBody && key in refetchableFields) || unloadable(key, item, webOnlyEpisodeFields) }
    }

    /**
     * Snapshot is queued after accepted UI/service mutations; no caller blocks main.
     *
     * [trimCatalog] keeps only [keptEpisodes]. Use it only for copies that leave the phone (Drive backups, file exports):
     * Google sync applies its merged document back to this library, so it must see every row.
     */
    suspend fun afterPendingWrites(context: Context, audio: Map<String, BrinkCloudAudio.Reference> = emptyMap(),
        trimCatalog: Boolean = false): BrinkPreparedBackup {
        var prepared: BrinkPreparedBackup? = null
        val coroutine = kotlinx.coroutines.currentCoroutineContext()
        try {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val checkActive = { coroutine.ensureActive() }
                prepare(context, checkActive, audio, trimCatalog) {
                    BrinkPersistenceExecutor.submit { capture(context, checkActive, audio, trimCatalog) }.get()
                }.also { prepared = it }
            }
        } catch (failure: Throwable) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.NonCancellable) { prepared?.close() }
            throw failure
        }
    }

    fun persisted(context: Context, checkActive: () -> Unit = {}): BrinkPreparedBackup =
        prepare(context, checkActive) { capture(context, checkActive) }

    private fun prepare(context: Context, checkActive: () -> Unit, audio: Map<String, BrinkCloudAudio.Reference> = emptyMap(),
        trimCatalog: Boolean = false, capture: () -> Snapshot): BrinkPreparedBackup {
        var attemptsLeft = 3
        while (true) {
            try {
                return BrinkPreparedBackup.create(context, checkActive, cloudAudio = audio.isNotEmpty()) { output ->
                    writeSnapshot(context, output, capture(), checkActive, audio, trimCatalog)
                }
            } catch (changed: CatalogChanged) {
                if (--attemptsLeft == 0) throw changed
            }
        }
    }

    private fun capture(context: Context, checkActive: () -> Unit, audio: Map<String, BrinkCloudAudio.Reference> = emptyMap(),
        trimCatalog: Boolean = false): Snapshot {
        checkActive()
        // Ensure migration/initial seeding has completed without rebuilding a full JSON tree.
        BrinkRepository(context).cachedHeaders()
        // DownloadManager is a system service query: read it before taking the storage lock.
        val downloaded = if (trimCatalog) BrinkDownloads(context).snapshot().keys else emptySet()
        return BrinkStorage.transaction(context) {
            brinkCheck(!BrinkStorage.restoring, R.string.brink_ui2_backup_wait_for_restore)
            Snapshot(metadata(context, audio.keys), BrinkCatalogStore.showIds(context).filter { it != "local-files" || audio.isNotEmpty() },
                BrinkStorage.playbackRevision().library, BrinkStorage.restoreEpoch(), downloaded)
        }
    }

    private fun writeSnapshot(context: Context, output: java.io.OutputStream, snapshot: Snapshot, checkActive: () -> Unit,
        audio: Map<String, BrinkCloudAudio.Reference>, trimCatalog: Boolean = false) {
        fun checkCurrent() {
            checkActive()
            if (snapshot.catalog != BrinkStorage.playbackRevision().library || snapshot.epoch != BrinkStorage.restoreEpoch()) throw CatalogChanged()
        }
        val fields = snapshot.metadata
        val kept = keptBodies(fields)
        val episodes = if (trimCatalog) keptEpisodes(fields, snapshot.downloaded) else null
        // Buffered: JsonWriter writes token by token, and an unbuffered OutputStreamWriter makes one native UTF-8 encode
        // call per token, copying its 8 KB buffer each time. That was most of a Google sync's CPU on a large library.
        android.util.JsonWriter(output.writer(Charsets.UTF_8).buffered()).use { writer ->
            writer.beginObject()
            fields.keys().forEach { key -> writer.name(key); BrinkBackupJson.writeValue(writer, fields.get(key)) }
            writer.name("catalog").beginArray()
            snapshot.shows.forEach { id ->
                checkCurrent()
                val header = try { BrinkCatalogStore.header(context, id) }
                catch (failure: IllegalStateException) { checkCurrent(); throw failure }
                writer.beginObject()
                header.keys().forEach { key ->
                    val item = header.get(key)
                    if (!unloadable(key, item, webOnlyShowFields)) { writer.name(key); BrinkBackupJson.writeValue(writer, item) }
                }
                writer.name("episodes").beginArray()
                try {
                    BrinkCatalogStore.forEachOwnedEpisode(context, id) { episode ->
                        checkCurrent()
                        if (id != "local-files") { if (episodes == null || episode.optString("id") in episodes) writeEpisode(writer, episode, kept) }
                        else audio[episode.getString("id")]?.let { reference ->
                            BrinkBackupJson.writeValue(writer, reference.portable(episode))
                        }
                    }
                } catch (failure: IllegalStateException) { checkCurrent(); throw failure }
                writer.endArray().endObject()
            }
            writer.endArray().endObject()
        }
        checkCurrent()
    }

    private fun metadata(context: Context, audioIds: Set<String>): JSONObject {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        fun portableShow(id: String) = id != "local-files" && BrinkCatalogStore.containsShow(context, id)
        val collections = BrinkCollectionsStore.encode(BrinkCollectionsStore.portable(BrinkCollectionsStore(context).snapshot(), ::portableShow))
        val playbackSettings = BrinkPlaybackSettingsBackupCodec.encode(BrinkPlaybackSettingsStore(context).snapshot())
        val showDisplay = BrinkShowDisplayStore.export(context)
        val autoQueue = BrinkAutoQueueStore.portableRules(context).let { rules ->
            val decoded = BrinkAutoQueueStore.decodeRules(rules)
            BrinkAutoQueueStore.encodeRules(decoded.copy(
                modes = decoded.modes.filterKeys(::portableShow),
                showLimits = decoded.showLimits.filterKeys(::portableShow),
            ))
        }
        fun portable(id: String) = BrinkCatalogStore.containsEpisode(context, id, excludeLocalFiles = id !in audioIds)
        val archive = BrinkArchiveStore(context).export(
            ::portable,
            ::portableShow)
        val validLists = boundedArray(prefs.getString("playlists", "[]")).let { rows ->
            (0 until rows.length()).map { "manual:${rows.getJSONObject(it).getString("id")}" }.toSet()
        } + (0 until collections.getJSONArray("smartPlaylists").length()).map { "smart:${collections.getJSONArray("smartPlaylists").getJSONObject(it).getString("id")}" }
        val librarySettings = BrinkLibrarySettingsStore(context).snapshot().let { value ->
            BrinkLibrarySettingsCodec.encode(value.copy(customOrder = value.customOrder.filter(::portableShow),
                followedAt = value.followedAt.filterKeys(::portableShow),
                playlistFolderColors = value.playlistFolderColors.filterKeys { it in validLists }))
        }
        val automation = BrinkDownloadAutomation.settings(context).let { BrinkDownloadAutomationCodec.encode(it.copy(playlistIds = it.playlistIds.intersect(validLists))) }
        // History and resume points live in progress tables; export them through the store.
        val progress = BrinkProgress(context).export()
        val historyText = progress.getJSONArray("history").toString()
        val resumesText = progress.getJSONArray("resumes").toString()
        BrinkBackupJson.requireFits(historyText.length <= BrinkBackupJson.MAX_ENTITY_CHARS && resumesText.length <= BrinkBackupJson.MAX_ENTITY_CHARS,
            R.string.brink_ui2_backup_metadata_record_limit)
        val extrasSize = BrinkStorage.preferences(context, "brink-extras")
        val rawSize = listOf(prefs.getString("bookmarks", "[]"), prefs.getString("playlists", "[]"),
            historyText, resumesText, extrasSize.getString("savedArticles", "[]"), extrasSize.getString(BrinkProfilePhoto.KEY, null))
            .sumOf { it.orEmpty().length.toLong() } + collections.toString().length + playbackSettings.toString().length + archive.toString().length + automation.toString().length + showDisplay.toString().length + autoQueue.toString().length
        BrinkBackupJson.requireFits(rawSize <= BrinkBackupJson.MAX_METADATA_CHARS, R.string.brink_ui2_backup_metadata_budget)
        fun array(key: String): JSONArray = boundedArray(prefs.getString(key, "[]"))
        val queue = BrinkPlaybackStore(context).snapshot().queue.filter(::portable)
        val folderStore = BrinkBookmarkFolderStore(context)
        val bookmarkFolders = folderStore.folders()
        val folderIds = bookmarkFolders.mapTo(HashSet()) { it.id }
        val bookmarks = array("bookmarks").let { rows -> JSONArray().apply {
            for (index in 0 until rows.length()) rows.getJSONObject(index).takeIf { portable(it.getString("episode")) }
                ?.let { put(folderStore.exportMembership(it, folderIds)) }
        } }
        val playlists = array("playlists").let { rows -> JSONArray().apply {
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val ids = row.getJSONArray("episodes")
                row.put("episodes", JSONArray().apply { for (entry in 0 until ids.length()) ids.getString(entry).takeIf(::portable)?.let(::put) })
                put(row)
            }
        } }
        val extraPrefs = BrinkStorage.preferences(context, "brink-extras")
        BrinkBackupJson.requireFits(extraPrefs.getString("savedArticles", "[]").orEmpty().length <= BrinkBackupJson.MAX_ENTITY_CHARS, R.string.brink_ui2_backup_articles_record_limit)
        val saved = BrinkPlaybackStore(context).snapshot()
        val current = saved.currentId?.takeIf(::portable)
        return JSONObject().put("format", "brink-android").put("version", 1).put("createdAt", System.currentTimeMillis())
            .put("liked", JSONArray(prefs.getStringSet("liked", emptySet()).orEmpty().filter(::portable)))
            .put("followed", JSONArray(prefs.getStringSet("followed", emptySet()).orEmpty().filter(::portableShow)))
            .put("queue", JSONArray(queue)).put(BrinkKeptPlayed.FIELD, BrinkKeptPlayed.export(context, ::portable)).put("bookmarks", bookmarks).put("playlists", playlists).put("progress", progress)
            .put(BrinkBookmarkFolderStore.DOCUMENT_FIELD, BrinkBookmarkFolderStore.encodeFolders(bookmarkFolders))
            .put("playback", PlaybackSnapshot(current, queue.filter { it != current }, if (current != null) saved.positionMs else 0).json())
            .put("haptics", prefs.getBoolean("haptics", true)).put("dynamicColor", prefs.getBoolean("dynamicColor", false))
            .put("skipSilence", prefs.getBoolean("skipSilence", false)).put("volumeBoost", prefs.getBoolean("volumeBoost", false))
            .put("speed", prefs.getFloat("speed", 1f)).put("meteredDownloads", BrinkDownloads(context).metered())
            .put("archive", archive).put("downloadAutomation", automation)
            .put("playbackSettings", playbackSettings).put("showDisplay", showDisplay).put("autoQueue", autoQueue)
            .put("librarySettings", librarySettings)
            .put("showPreferences", BrinkShowPreferencesStore.encodeMap(BrinkShowPreferencesStore(context).snapshot().filterKeys(::portableShow)))
            .put("folders", collections.getJSONArray("folders")).put("smartPlaylists", collections.getJSONArray("smartPlaylists"))
            .put("extras", BrinkExtrasBackup.export(context))
            .put("sleepSettings", BrinkSleepStore.encodeSettings(BrinkSleepStore.settings(context)))
            .put("listeningStats", BrinkListeningStatsCodec.encode(BrinkListeningStatsStore.read(context)))
            .put(BrinkSyncEditTimes.FIELD, BrinkStorage.syncEditTimes(context))
            .also(::requireRestorable)
    }

    /**
     * Runs restore's per-field and total budgets over the fields about to be written. Before this, a heavy listener's
     * progress could be written and then refused on restore, because restore budgets the whole field, not its parts.
     */
    internal fun requireRestorable(metadata: JSONObject) {
        var total = BrinkBackupJson.MAX_METADATA_CHARS
        try {
            metadata.keys().forEach { key ->
                total -= key.length
                require(total >= 0)
                val budget = BrinkBackupJson.Budget(minOf(BrinkBackupJson.MAX_ENTITY_CHARS, total))
                val before = budget.remaining
                BrinkBackupJson.measure(metadata.get(key), budget)
                total -= before - budget.remaining
                require(total >= 0)
            }
        } catch (failure: IllegalArgumentException) {
            if (failure is BrinkBackupJson.TooLarge) throw failure
            throw BrinkBackupJson.TooLarge(R.string.brink_ui2_backup_history_too_large, failure)
        }
    }
    private fun boundedArray(raw: String?): JSONArray {
        val value = raw ?: "[]"
        BrinkBackupJson.requireFits(value.length <= BrinkBackupJson.MAX_ENTITY_CHARS, R.string.brink_ui2_backup_metadata_record_limit)
        return JSONArray(value)
    }

    /** In-memory compatibility helper for small host fixtures; production exports use persisted(). */
    fun create(s: BrinkState, progress: JSONObject, extras: JSONObject, playback: PlaybackSnapshot? = null,
        showDisplay: JSONObject = BrinkShowDisplayStore.emptyPortable()): JSONObject {
        val shows = s.shows.filter { it.id != "local-files" }
        // Older host fixtures populate only the legacy fields; explicit new settings win when supplied.
        val globalPlayback = if (s.playbackSettings == BrinkPlaybackSettings()) BrinkPlaybackSettings(
            speed = s.speed, trimMode = if (s.skipSilence) BrinkTrimMode.Mild else BrinkTrimMode.Off, volumeBoost = s.volumeBoost)
            else s.playbackSettings
        val episodeIds = shows.flatMap { it.episodes }.map { it.id }.toSet()
        val showIds = shows.map { it.id }.toSet()
        val collections = BrinkCollectionsStore.encode(BrinkCollectionsStore.portable(BrinkCollections(s.folders, s.smartPlaylists), showIds::contains))
        val archive = JSONObject().put("version", 1).put("settings", JSONObject()
            .put("played", s.retentionSettings.played.name).put("inactive", s.retentionSettings.inactive.name).put("includeLiked", s.retentionSettings.includeLiked))
            .put("shows", JSONObject().apply { s.showRetention.filterKeys { it in showIds }.forEach { (id, value) ->
                put(id, JSONObject().put("played", value.played?.name ?: JSONObject.NULL).put("inactive", value.inactive?.name ?: JSONObject.NULL).put("episodeLimit", value.episodeLimit))
            } }).put("entries", JSONArray().apply { s.archived.filter { it in episodeIds }.forEach { put(JSONObject().put("id", it).put("archived", true).put("excludeLimit", false)) } })
        val bookmarks = JSONArray().apply { s.bookmarks.filter { it.episodeId in episodeIds }.forEach { put(JSONObject().put("episode", it.episodeId).put("position", it.positionMs).put("note", it.note)
            .apply { if (it.excerpt.isNotEmpty()) put("excerpt", it.excerpt) }) } }
        val playlists = JSONArray().apply { s.playlists.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("episodes", JSONArray(it.episodeIds.filter { id -> id in episodeIds }))) } }
        return JSONObject().put("format", "brink-android").put("version", 1).put("createdAt", System.currentTimeMillis())
            .put("catalog", JSONArray().apply { shows.forEach { put(BrinkRepository.writeShow(it)) } }).put("liked", JSONArray(s.liked.filter { it in episodeIds })).put("followed", JSONArray(s.followed.filter { it in showIds }))
            .put("queue", JSONArray(s.queue.filter { it in episodeIds })).put("bookmarks", bookmarks)
            .put("playlists", playlists).put("progress", progress)
            .apply {
                playback?.let { saved ->
                    val current = saved.currentId?.takeIf { it in episodeIds }
                    put("playback", PlaybackSnapshot(current, s.queue.filter { it in episodeIds && it != current },
                        if (current != null) saved.positionMs else 0).json())
                }
            }
            .put("haptics", s.haptics).put("dynamicColor", s.dynamicColor).put("skipSilence", s.skipSilence).put("volumeBoost", s.volumeBoost)
            .put("speed", s.speed).put("meteredDownloads", s.meteredDownloads)
            .put("archive", archive).put("downloadAutomation", BrinkDownloadAutomationCodec.encode(s.downloadAutomation.copy(
                playlistIds = s.downloadAutomation.playlistIds.intersect(s.playlists.map { "manual:${it.id}" }.toSet() +
                    (0 until collections.getJSONArray("smartPlaylists").length()).map { "smart:${collections.getJSONArray("smartPlaylists").getJSONObject(it).getString("id")}" }))))
            .put("playbackSettings", BrinkPlaybackSettingsBackupCodec.encode(globalPlayback)).put("showDisplay", showDisplay)
            .put("librarySettings", BrinkLibrarySettingsCodec.encode(s.librarySettings.copy(customOrder = s.librarySettings.customOrder.filter { it in showIds },
                followedAt = s.librarySettings.followedAt.filterKeys { it in showIds })))
            .put("showPreferences", BrinkShowPreferencesStore.encodeMap(s.showPreferences.filterKeys { it in showIds }))
            .put("folders", collections.getJSONArray("folders")).put("smartPlaylists", collections.getJSONArray("smartPlaylists"))
            .put("extras", extras)
    }
}
