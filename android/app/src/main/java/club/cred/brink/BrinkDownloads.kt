package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.security.MessageDigest

/** Downloads are owned by Android and continue after the activity is closed. */
data class OfflineDownload(
    val episodeId: String, val downloadId: Long, val status: Int,
    val progress: Float = 0f, val localUri: String? = null, val bytes: Long = 0,
    val reason: Int = 0, val totalBytes: Long = -1,
    val automatic: Boolean = false, val pendingSlot: Boolean = false, val recoveredFile: Boolean = false,
)

class BrinkDownloads(private val context: Context) {
    companion object {
        internal val operationLock = Any()
        internal val ACTIVE_PHASES = setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)
        private val OWNED_PHASES = setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_SUCCESSFUL)
    }
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = BrinkStorage.preferences(context, "brink-downloads")
    private val ownerToken: String
    private val copySnapshotLock = Any()
    private var copyCheckCursor = 0
    private var copySnapshotMarker: String? = null
    // Only IDs already in the download inventory are retained; no episode bodies or independent cache growth.
    private val copySnapshots = mutableMapOf<String, OfflineDownload>()
    private var drainingPending = false // Accessed only under the shared operation lock.

    init {
        // System backup transfers the library database, but DownloadManager IDs belong to one
        // installation. The owner token lives in the already-excluded device-only preferences.
        val device = context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE)
        val owner = device.getString("installation", null) ?: java.util.UUID.randomUUID().toString().also {
            check(device.edit().putString("installation", it).commit()) { "Download ownership could not be saved" }
        }
        ownerToken = owner
        BrinkStorage.transaction(context) {
            val previous = BrinkStorage.read(context, "download-owner")
            if (previous != null && previous != owner) {
                check(prefs.edit().remove("ids").remove("automatic").remove("pending").remove("sources").commit())
                BrinkDownloadCopyStore.clearForOwnerChange(context)
            }
            BrinkStorage.write(context, "download-owner", owner)
        }
    }

    private fun ids(): Map<String, Long> = runCatching {
        val json = JSONObject(prefs.getString("ids", "{}")!!)
        json.keys().asSequence().associateWith { json.getLong(it) }
    }.getOrDefault(emptyMap())

    fun snapshot(): Map<String, OfflineDownload> {
        val automatic = automaticIds()
        val owned = snapshot(ids(), strict = false).mapValues { (id, value) -> value.copy(automatic = id in automatic) }
        val pending = pendingRecords()
        return owned + pending.keys().asSequence().associateWith { id ->
            OfflineDownload(id, -1L, DownloadManager.STATUS_PENDING, automatic = pending.getJSONObject(id).optBoolean("automatic"), pendingSlot = true)
        }
    }
    internal fun hasPending(): Boolean = pendingRecords().length() > 0
    private fun pendingRecords() = JSONObject(prefs.getString("pending", "{}")!!)
    private fun sources() = JSONObject(prefs.getString("sources", "{}")!!)
    private fun source(episode: Episode, automatic: Boolean, unmeteredOnly: Boolean, expectedBytes: Long): JSONObject = JSONObject()
        .put("id", episode.id).put("showId", episode.showId).put("title", episode.title.take(512))
        .put("showTitle", episode.showTitle.take(512)).put("audio", episode.audio).put("automatic", automatic)
        .put("unmeteredOnly", unmeteredOnly).put("expectedBytes", expectedBytes).put("requestedAt", System.currentTimeMillis())
    private fun episode(value: JSONObject) = Episode(value.getString("id"), value.getString("showId"), value.getString("title"),
        value.getString("showTitle"), "", value.getString("audio"), 0, "", 0)
    internal fun activeCount(): Int {
        val owned = ids().filterValues { it >= 0 }
        if (owned.isEmpty()) return 0
        return manager.query(DownloadManager.Query().setFilterById(*owned.values.toLongArray())
            .setFilterByStatus(DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED))?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                var active = 0
                while (cursor.moveToNext()) if (cursor.getInt(column) in ACTIVE_PHASES) active++
                active
            } ?: 0
    }
    private fun capacity() = club.cred.brink.thirdparty.PocketCastsDownloadAdmission.concurrentTransfers(BrinkDeviceProfile.from(context).constrained)


    /** Playback needs one current copy, not a status/file scan of the entire download library. */
    fun lookup(episodeId: String): OfflineDownload? {
        val id = ids()[episodeId] ?: return pendingRecords().optJSONObject(episodeId)?.let {
            OfflineDownload(episodeId, -1L, DownloadManager.STATUS_PENDING, automatic = it.optBoolean("automatic"), pendingSlot = true)
        }
        return snapshot(mapOf(episodeId to id))[episodeId]
    }

    private fun snapshot(requested: Map<String, Long>, strict: Boolean = true): Map<String, OfflineDownload> {
        if (requested.isEmpty()) {
            if (!strict) synchronized(copySnapshotLock) { copySnapshots.clear() }
            return emptyMap()
        }
        val marker = if (strict) null else BrinkDownloadCopyStore.sourceMarker(context, ownerToken) + ":" + BrinkStorage.restoreEpoch()
        val strictIds = if (strict) requested.keys else synchronized(copySnapshotLock) {
            if (marker != copySnapshotMarker) { copySnapshots.clear(); copySnapshotMarker = marker }
            copySnapshots.keys.retainAll(requested.keys)
            val page = BrinkDownloadManagementPolicy.rotating(requested.keys, copyCheckCursor, 32).toSet()
            copyCheckCursor = (copyCheckCursor + page.size).mod(requested.size)
            page
        }
        val fallback = HashSet<String>()
        val found = mutableMapOf<Long, OfflineDownload>()
        val osRows = requested.filterValues { it >= 0 }
        val episodeById = osRows.entries.associate { it.value to it.key }
        // One DownloadManager query per poll, not one query for every queued item.
        if (osRows.isNotEmpty()) manager.query(DownloadManager.Query().setFilterById(*osRows.values.toLongArray()))?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                val episode = episodeById[id] ?: continue
                var status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                var reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                var uri = if (status == DownloadManager.STATUS_SUCCESSFUL) manager.getUriForDownloadedFile(id)?.toString() else null
                val localColumn = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                // Only successful rows have a meaningful completed-file location. getString
                // already returns null for SQL NULL; no separate cursor null probe is needed.
                val localPath = if (status == DownloadManager.STATUS_SUCCESSFUL && localColumn >= 0) cursor.getString(localColumn) else null
                val local = localPath?.takeIf { it.isNotBlank() }?.let(Uri::parse)
                val missingFile = episode in strictIds && local?.scheme == "file" && local.path?.let { !java.io.File(it).isFile } == true
                if (status == DownloadManager.STATUS_SUCCESSFUL && (uri == null || missingFile)) {
                    // Retain the record so the user can explicitly retry or remove it.
                    fallback.add(episode)
                    status = DownloadManager.STATUS_FAILED; reason = DownloadManager.ERROR_FILE_ERROR; uri = null
                }
                found[id] = OfflineDownload(episode, id, status,
                    if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f, uri, done, reason, total)
            }
        }
        return requested.mapValues { (episode, id) ->
            val os = found[id]
            val cachedCopy = if (!strict && episode !in strictIds) synchronized(copySnapshotLock) {
                copySnapshots[episode]?.takeIf { it.downloadId == id && copySnapshotMarker == marker }
            } else null
            if (os != null && episode !in fallback) os
            else if (cachedCopy != null) cachedCopy
            else {
                val copy = if (episode in strictIds) BrinkDownloadCopyStore.lookup(context, episode, ownerToken)
                    else BrinkDownloadCopyStore.metadata(context, episode, ownerToken)
                val result = copy?.let { OfflineDownload(episode, id, DownloadManager.STATUS_SUCCESSFUL, 1f, it.fileUri, it.bytes,
                    totalBytes = it.bytes, recoveredFile = true) }
                    ?: os ?: OfflineDownload(episode, id, DownloadManager.STATUS_FAILED, reason = DownloadManager.ERROR_UNKNOWN)
                if (!strict) synchronized(copySnapshotLock) { if (copySnapshotMarker == marker) copySnapshots[episode] = result }
                result
            }
        }
    }

    /** Broadcasts can capture only this installation's known completed transfer. */
    internal fun captureCompleted(downloadId: Long) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        val id = ids().entries.firstOrNull { it.value == downloadId && downloadId > 0 }?.key ?: return@synchronized
        val row = BrinkDownloadRepairInventory.queryFresh(context, listOf(downloadId))[downloadId] ?: return@synchronized
        val file = BrinkDownloadCopyStore.evidence(context, id) ?: return@synchronized
        val proof = BrinkDownloadReconciliationPolicy.Row(row.id, row.status, row.localUri, row.done, row.total)
        if (BrinkDownloadReconciliationPolicy.decide(id, file.fileUri, proof, null, file) is BrinkDownloadReconciliationPolicy.Decision.Healthy)
            checkNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, downloadId, file, ownerToken))
    } }
    internal fun repairOwnership(episodeIds: List<String>): Map<String, Long?> = BrinkStorage.transaction(context) {
        require(episodeIds.size <= 32)
        val current = ids(); episodeIds.associateWith { current[it] }
    }
    /** No download/network/delete actions. Caller owns the repair cursor in this same transaction. */
    internal fun repairBatch(episodes: List<Episode>, expectedOwnership: Map<String, Long?>,
        inventory: Map<String, BrinkDownloadRepairInventory.Row>, fresh: Map<Long, BrinkDownloadRepairInventory.Row>,
        owner: String, epoch: Long, checkActive: () -> Unit): BrinkDownloadRepairCounts = BrinkStorage.transaction(context) { synchronized(operationLock) {
        require(episodes.size <= 32 && episodes.all { !it.detailsLoaded })
        checkActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && owner == ownerToken && owner == BrinkDownloadCopyStore.deviceOwner(context))
        val current = ids().toMutableMap(); val pending = pendingRecords(); val automatic = automaticRecords()
        val durableProtected = protectedDownloads()
        var result = BrinkDownloadRepairCounts(); var changed = false; var ownershipChanged = false
        for (episode in episodes) {
            checkActive()
            val id = episode.id
            val expectedFile = BrinkDownloadCopyStore.expectedFile(context, id)
            val indexed = expectedFile?.absolutePath?.let(inventory::get)
            val ownedRow = current[id]?.let(fresh::get)
            val row = ownedRow ?: indexed?.let { fresh[it.id] }?.takeIf { it.localUri == indexed.localUri }
            if (current[id] != expectedOwnership[id] || pending.has(id) || id in durableProtected || id in BrinkDownloadPlaybackProtection.snapshot() || indexed?.hasActive == true ||
                ownedRow?.status == DownloadManager.STATUS_FAILED || row?.status in ACTIVE_PHASES || current[id] == 0L) { result += BrinkDownloadRepairCounts(skipped = 1); continue }
            val file = BrinkDownloadCopyStore.evidence(context, id)
            val receipt = BrinkDownloadCopyStore.lookup(context, id, owner)
            val proof = row?.let { BrinkDownloadReconciliationPolicy.Row(it.id, it.status, it.localUri, it.done, it.total) }
            val expectedUri = expectedFile?.let { Uri.fromFile(it).toString() }.orEmpty()
            when (val decision = BrinkDownloadReconciliationPolicy.decide(id, expectedUri, proof, receipt, file)) {
                is BrinkDownloadReconciliationPolicy.Decision.Healthy -> {
                    checkNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, requireNotNull(row).id, decision.file, owner))
                    if (current[id] == row.id) result += BrinkDownloadRepairCounts(available = 1)
                    else {
                        current[id] = row.id; changed = true
                        automatic.optJSONObject(id)?.put("downloadId", row.id)?.also { ownershipChanged = true }
                        result += BrinkDownloadRepairCounts(repaired = 1)
                    }
                }
                is BrinkDownloadReconciliationPolicy.Decision.Recovered -> {
                    if (current[id] == -2L) result += BrinkDownloadRepairCounts(available = 1)
                    else {
                        current[id] = -2L; changed = true
                        automatic.optJSONObject(id)?.put("downloadId", -2L)?.also { ownershipChanged = true }
                        result += BrinkDownloadRepairCounts(repaired = 1)
                    }
                }
                BrinkDownloadReconciliationPolicy.Decision.Missing -> {
                    if (expectedFile != null && java.nio.file.Files.exists(expectedFile.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        result += BrinkDownloadRepairCounts(unverified = 1)
                    else if (current[id] != null) result += BrinkDownloadRepairCounts(missing = 1)
                }
                BrinkDownloadReconciliationPolicy.Decision.Unverified -> result += BrinkDownloadRepairCounts(unverified = 1)
                BrinkDownloadReconciliationPolicy.Decision.Skipped -> result += BrinkDownloadRepairCounts(skipped = 1)
            }
        }
        if (changed || ownershipChanged) check(prefs.edit().putString("ids", JSONObject(current).toString()).putString("automatic", automatic.toString()).commit())
        checkActive(); check(epoch == BrinkStorage.restoreEpoch() && owner == BrinkDownloadCopyStore.deviceOwner(context))
        result
    } }

    fun request(episode: Episode, automatic: Boolean = false, unmeteredOnly: Boolean = false, expectedBytes: Long = 0, meteredOverride: Boolean = false) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        require(Uri.parse(episode.audio).let { it.scheme.equals("https", true) && !it.host.isNullOrBlank() && it.userInfo == null }) { "Only HTTPS publisher audio can be downloaded." }
        val ownedId = ids()[episode.id]
        val existing = ownedId?.let { snapshot(mapOf(episode.id to it))[episode.id] }
        if (existing != null && existing.status != DownloadManager.STATUS_FAILED) {
            if (!automatic) { promoteManual(episode.id); BrinkArchiveStore(context).unarchive(listOf(episode.id)) }
            return@synchronized
        }
        if (automatic && (isAutoSuppressed(episode.id) || BrinkArchiveStore(context).isArchived(episode.id))) return@synchronized
        val pending = pendingRecords()
        if (pending.has(episode.id)) {
            if (!automatic) { pending.getJSONObject(episode.id).put("automatic", false); check(prefs.edit().putString("pending", pending.toString()).commit()); BrinkArchiveStore(context).unarchive(listOf(episode.id)) }
            return@synchronized
        }
        // Automatic admission is retried by maintenance; only explicit manual intent waits in our queue.
        if (automatic && activeCount() >= capacity()) return@synchronized
        val source = source(episode, automatic, unmeteredOnly, expectedBytes).put("meteredOverride", meteredOverride)
        val savedSources = sources()
        // Keep retry metadata tiny: completed rows can always be reconstituted from catalog on demand.
        if (savedSources.length() >= 1000) snapshot(ids()).filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys.forEach(savedSources::remove)
        savedSources.put(episode.id, source)
        require(savedSources.length() <= 1000 && savedSources.toString().toByteArray().size <= 1024 * 1024) { "The download queue is full. Remove finished or failed items before adding more." }
        check(prefs.edit().putString("sources", savedSources.toString()).commit())
        if (activeCount() >= capacity() || (!automatic && !drainingPending && !meteredOverride && pending.length() > 0)) {
            existing?.takeIf { it.downloadId >= 0 }?.let { manager.remove(it.downloadId) }
            pending.put(episode.id, source)
            check(prefs.edit().putString("pending", pending.toString()).putString("ids", JSONObject(ids() - episode.id).toString()).commit())
            if (!automatic) BrinkArchiveStore(context).unarchive(listOf(episode.id))
            BrinkDownloadAutomation.requestRun(context)
            BrinkPersistenceExecutor.submit { BrinkDownloadAutomation.scheduleQueueDrain(context.applicationContext) }
            return@synchronized
        }
        existing?.takeIf { it.downloadId >= 0 }?.let { manager.remove(it.downloadId) }
        BrinkDownloadCopyStore.forget(context, episode.id, ownerToken)
        val filename = BrinkDownloadCopyStore.filename(episode.id)
        val removable = if (prefs.getString("location", BrinkDownloadLocation.PRIMARY) == BrinkDownloadLocation.REMOVABLE) BrinkDownloadLocation.removableDir(context) else null
        val id = manager.enqueue(DownloadManager.Request(Uri.parse(episode.audio))
            .setTitle(episode.title).setDescription(episode.showTitle)
            .setAllowedOverMetered(if (automatic) !unmeteredOnly else meteredOverride || prefs.getBoolean("metered", true)).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            // SD card copies live in Brink's own app folder on that card; DownloadManager allows app-specific dirs on any volume.
            .apply { if (removable != null) setDestinationUri(Uri.fromFile(java.io.File(removable, filename)))
                else setDestinationInExternalFilesDir(context, Environment.DIRECTORY_PODCASTS, filename) })
        val ownership = automaticRecords()
        if (automatic) ownership.put(episode.id, JSONObject().put("downloadId", id).put("showId", episode.showId).put("expectedBytes", expectedBytes.coerceAtLeast(0)).put("requestedAt", System.currentTimeMillis()))
        else ownership.remove(episode.id)
        try {
            check(prefs.edit().putString("ids", JSONObject(ids() + (episode.id to id)).toString())
                .putString("automatic", ownership.toString()).commit())
        } catch (failure: Throwable) { manager.remove(id); throw failure }
        if (!automatic) BrinkArchiveStore(context).unarchive(listOf(episode.id))
        BrinkArchiveStore(context).touchDownload(episode.id)
        BrinkDownloadAutomation.requestRun(context)
    } }

    fun remove(episodeId: String) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (lookup(episodeId)?.status == DownloadManager.STATUS_SUCCESSFUL && episodeId in protectedDownloads()) return@synchronized
        // A deliberate removal must not be undone by the next automatic queue scan.
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
    } }
    private fun removeOwned(episodeId: String) {
        val existing = lookup(episodeId)
        if (existing?.recoveredFile == true || ids()[episodeId] == -2L) {
            check(BrinkDownloadCopyStore.removeFile(context, episodeId, ownerToken)) { "This local file changed and was kept for review" }
        } else BrinkDownloadCopyStore.forget(context, episodeId, ownerToken)
        val pending = pendingRecords().apply { remove(episodeId) }
        val sources = sources().apply { remove(episodeId) }
        check(prefs.edit().putString("pending", pending.toString()).putString("sources", sources.toString()).commit())
        ids()[episodeId]?.takeIf { it >= 0 }?.let { manager.remove(it) }
        val automatic = automaticRecords().apply { remove(episodeId) }
        check(prefs.edit().putString("ids", JSONObject(ids() - episodeId).toString())
            .putString("automatic", automatic.toString()).commit())
    }
    internal fun automaticRecords(): JSONObject = JSONObject(prefs.getString("automatic", "{}")!!)
    internal fun automaticIds(): Set<String> {
        val ids = ids()
        val records = automaticRecords()
        return records.keys().asSequence().filter { records.getJSONObject(it).optLong("downloadId") == ids[it] }.toSet()
    }
    internal fun automaticCount(showId: String, snapshot: Map<String, OfflineDownload> = snapshot()): Int {
        val records = automaticRecords()
        return automaticIds().count { records.getJSONObject(it).optString("showId") == showId &&
            snapshot[it]?.status in OWNED_PHASES }
    }
    internal fun automaticReservedBytes(snapshot: Map<String, OfflineDownload>): Long {
        val records = automaticRecords()
        return automaticIds().fold(0L) { total, id ->
            if (snapshot[id]?.status !in OWNED_PHASES) return@fold total
            val size = maxOf(snapshot[id]?.bytes ?: 0, records.getJSONObject(id).optLong("expectedBytes", 0))
            if (size > Long.MAX_VALUE - total) Long.MAX_VALUE else total + size
        }
    }
    internal fun removeAutomatic(episodeId: String, protected: () -> Boolean): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (episodeId !in automaticIds() || protected()) return@synchronized false
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
        true
    } }
    internal fun resetAutomaticOwnership() = BrinkStorage.transaction(context) { synchronized(operationLock) {
        check(prefs.edit().remove("automatic").remove("pending").remove("sources").putString("autoGeneration", java.util.UUID.randomUUID().toString()).commit())
    } }
    private fun promoteManual(episodeId: String) {
        val records = automaticRecords().apply { remove(episodeId) }
        val source = sources(); source.optJSONObject(episodeId)?.put("automatic", false)
        check(prefs.edit().putString("automatic", records.toString()).putString("sources", source.toString()).commit())
    }
    private fun suppressionKey(episodeId: String): String = "download-auto-suppressed/" +
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).getString("installation", "") + "/" +
        prefs.getString("autoGeneration", "initial") + "/" + MessageDigest.getInstance("SHA-256")
        .digest(episodeId.toByteArray()).joinToString("") { "%02x".format(it) }
    internal fun isAutoSuppressed(episodeId: String): Boolean = BrinkStorage.read(context, suppressionKey(episodeId)) != null
    private fun suppressAutomatic(episodeId: String) { BrinkStorage.write(context, suppressionKey(episodeId), "1") }
    private fun protectedDownloads(): Set<String> {
        val durable = BrinkStorage.read(context, "playback")?.let { PlaybackSnapshot.decode(JSONObject(it)) }
        val ids = if (durable != null) durable.queue.toSet() + listOfNotNull(durable.currentId)
            else org.json.JSONArray(BrinkStorage.preferences(context, "brink-native").getString("queue", "[]")).let { rows ->
                (0 until rows.length()).mapTo(HashSet()) { rows.getString(it) }
            }
        return ids + BrinkDownloadPlaybackProtection.snapshot()
    }
    /** Drain only free OS transfer slots. Metadata never retains descriptions, chapters or bodies. */
    internal fun drainPending(epoch: Long): Int = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@synchronized 0
        var slots = (capacity() - activeCount()).coerceAtLeast(0)
        if (slots == 0) return@synchronized 0
        val queued = pendingRecords()
        var admitted = 0
        val config = BrinkDownloadAutomation.settings(context)
        queued.keys().asSequence().toList().sortedWith(compareBy<String> { queued.getJSONObject(it).optLong("requestedAt") }.thenBy { it }).forEach { id ->
            if (slots == 0) return@forEach
            val value = queued.getJSONObject(id)
            if (value.optBoolean("automatic") && (!config.enabled || !BrinkDownloadConstraints.chargingAllowed(context, config.onlyWhenCharging))) return@forEach
            if (value.optBoolean("automatic") && (isAutoSuppressed(id) || BrinkArchiveStore(context).isArchived(id))) {
                queued.remove(id); return@forEach
            }
            // Remove the logical queue marker before request; outer SQL transaction rolls back on failure.
            queued.remove(id); check(prefs.edit().putString("pending", queued.toString()).commit())
            drainingPending = true
            try { request(episode(value), value.optBoolean("automatic"), value.optBoolean("unmeteredOnly"), value.optLong("expectedBytes"), value.optBoolean("meteredOverride")) }
            finally { drainingPending = false }
            admitted++; slots--
        }
        check(prefs.edit().putString("pending", queued.toString()).commit())
        admitted
    } }

    /** Explicit Wi-Fi override is a fresh manual request; Android still enforces Data Saver. */
    fun downloadNow(episode: Episode): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        val existing = lookup(episode.id) ?: return@synchronized false
        if (existing.pendingSlot || existing.status != DownloadManager.STATUS_PAUSED || existing.reason != DownloadManager.PAUSED_QUEUED_FOR_WIFI) return@synchronized false
        if (BrinkDownloadConstraints.dataSaverBlocks(context)) return@synchronized false
        removeOwned(episode.id)
        request(episode, meteredOverride = true)
        true
    } }

    /** Each invocation scans a fair bounded page, including protected/nonmatching rows. */
    fun manage(action: BrinkDownloadManagementAction, limit: Int = 32, epoch: Long = BrinkStorage.restoreEpoch(), keepLiked: Boolean = false): BrinkDownloadManagementResult =
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@synchronized BrinkDownloadManagementResult(0, 0)
            val all = snapshot()
            val ordered = all.keys.sorted()
            val cursorKey = "management:" + action.name
            val after = prefs.getString(cursorKey, "").orEmpty()

            val completed = BrinkStorage.preferences(context, "brink-progress").getStringSet("completed", emptySet()).orEmpty()
            val inProgress = if (action == BrinkDownloadManagementAction.DeleteUnplayed || action == BrinkDownloadManagementAction.DeleteInProgress)
                BrinkProgress(context).snapshot().resumes.filterValues { it.positionMs > 0 }.keys else emptySet()
            val liked = if (keepLiked) BrinkStorage.preferences(context, "brink-native").getStringSet("liked", emptySet()).orEmpty() else emptySet()
            fun eligibleFor(id: String, item: OfflineDownload) = BrinkDownloadManagementPolicy.matches(action, item.status, item.pendingSlot,
                id in completed, id in inProgress, id in liked, keepLiked)
            val protected = protectedDownloads()
            val eligible = ordered.filter { id ->
                eligibleFor(id, all.getValue(id)) && !(action in BrinkDownloadManagementPolicy.deletions && id in protected)
            }
            val candidates = BrinkDownloadManagementPolicy.page(eligible, after, limit)
            var processed = 0; var skipped = 0
            candidates.forEach { id ->
                val item = all.getValue(id)
                if (!eligibleFor(id, item)) return@forEach
                if (action in BrinkDownloadManagementPolicy.deletions &&
                    (id in protected || id in BrinkDownloadPlaybackProtection.snapshot())) { skipped++; return@forEach }
                if (action == BrinkDownloadManagementAction.RetryFailed) {
                    val value = sources().optJSONObject(id)
                    val retry = value?.let(::episode) ?: BrinkCatalogStore.preview(context, id)
                    if (retry == null) { skipped++; return@forEach }
                    request(retry) // An explicit retry promotes ownership; failures never auto-loop.
                } else { suppressAutomatic(id); removeOwned(id) }
                processed++
            }
            val last = candidates.lastOrNull().orEmpty()
            val remaining = eligible.count { it > last }
            check(prefs.edit().putString(cursorKey, if (remaining == 0) "" else last).commit())
            BrinkDownloadAutomation.requestRun(context)
            BrinkDownloadManagementResult(processed, skipped, remaining)
        } }
    /**
     * Moves saved downloads to the chosen location (Pocket Casts "move downloads to SD card"). Android's DownloadManager
     * owns each saved file's path, so a move downloads the episode again into the new folder; the old copy is released
     * as the new transfer is queued. Bounded pages; Up Next and the current episode are never interrupted.
     */
    fun relocate(limit: Int = 16, epoch: Long = BrinkStorage.restoreEpoch()): BrinkDownloadManagementResult =
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@synchronized BrinkDownloadManagementResult(0, 0)
            val target = (if (location() == BrinkDownloadLocation.REMOVABLE) BrinkDownloadLocation.removableDir(context)
                else context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)) ?: return@synchronized BrinkDownloadManagementResult(0, 0)
            val all = snapshot(); val owned = ids(); val automatic = automaticIds()
            val protected = protectedDownloads() + BrinkDownloadPlaybackProtection.snapshot()
            val cursorKey = "management:relocate"
            val eligible = all.filter { (id, item) -> item.status == DownloadManager.STATUS_SUCCESSFUL && (owned[id] ?: -1L) >= 0 &&
                BrinkDownloadLocation.needsMove(item.localUri, target) }.keys
            val candidates = BrinkDownloadManagementPolicy.page(eligible, prefs.getString(cursorKey, "").orEmpty(), limit)
            var processed = 0; var skipped = 0
            candidates.forEach { id ->
                if (id in protected) { skipped++; return@forEach }
                val episode = sources().optJSONObject(id)?.let(::episode) ?: BrinkCatalogStore.preview(context, id)
                if (episode == null || runCatching { request(episode, automatic = id in automatic) }.isFailure) { skipped++; return@forEach }
                processed++
            }
            val last = candidates.lastOrNull().orEmpty()
            val remaining = eligible.count { it > last }
            check(prefs.edit().putString(cursorKey, if (remaining == 0) "" else last).commit())
            BrinkDownloadAutomation.requestRun(context)
            BrinkDownloadManagementResult(processed, skipped, remaining)
        } }
    fun setMetered(enabled: Boolean) { prefs.edit().putBoolean("metered", enabled).apply() }
    fun location(): String = prefs.getString("location", BrinkDownloadLocation.PRIMARY) ?: BrinkDownloadLocation.PRIMARY
    fun setLocation(value: String) { require(value in BrinkDownloadLocation.values); check(prefs.edit().putString("location", value).commit()) }
    fun metered(): Boolean = prefs.getBoolean("metered", true)
}

/** Download destination for new downloads. Existing copies move only through [BrinkDownloads.relocate]. */
internal object BrinkDownloadLocation {
    const val PRIMARY = "primary"
    const val REMOVABLE = "removable"
    val values = setOf(PRIMARY, REMOVABLE)
    /** A saved file needs moving when its path is not inside the target folder. Unknown paths are left alone. */
    fun needsMove(localUri: String?, target: java.io.File): Boolean {
        val uri = localUri?.let { runCatching { java.net.URI(it) }.getOrNull() } ?: return false
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        val root = target.absolutePath.trimEnd('/') + "/"
        return !path.startsWith(root)
    }
    fun removableDir(context: android.content.Context): java.io.File? = runCatching {
        context.getExternalFilesDirs(Environment.DIRECTORY_PODCASTS).drop(1).firstOrNull { dir ->
            dir != null && Environment.isExternalStorageRemovable(dir) && Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED
        }
    }.getOrNull()
}
