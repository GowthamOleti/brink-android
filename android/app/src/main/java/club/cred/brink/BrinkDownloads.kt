package club.cred.brink

import androidx.core.content.edit

import androidx.core.net.toUri

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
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
        /** Source flag: the redirect worker could not resolve the chain or never got a slot. */
        internal const val REDIRECT_ABANDONED = "redirectAbandoned"
        internal val ACTIVE_PHASES = setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)
        private val LEFTOVER_NAME = Regex("[0-9a-f]{64}\\.audio")
        private const val LEFTOVER_AGE_MS = 24L * 60 * 60 * 1000
        private val OWNED_PHASES = setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_SUCCESSFUL)
        private data class VerifiedOwner(val gen: Long, val epoch: Long, val writes: Long, val owner: String)
        private var verifiedOwner: VerifiedOwner? = null
    }
    private val manager = context.applicationContext.getSystemService(DownloadManager::class.java)
    private val prefs = BrinkStorage.preferences(context, "brink-downloads")
    private val enqueuePrefs = context.getSharedPreferences("brink-download-enqueue", Context.MODE_PRIVATE)
    private val journal = BrinkDownloadEnqueueJournal(enqueuePrefs, manager)
    private val ownerToken: String
    private val legacy: BrinkLegacyDownloadRecovery
    @Volatile private var lookupIndex: Pair<String, JSONObject>? = null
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
        val owner = synchronized(operationLock) {
            device.getString("installation", null) ?: java.util.UUID.randomUUID().toString().also {
                brinkCheck(device.commitChanges { putString("installation", it) }, R.string.brink_ui2_download_owner_unsaved)
            }
        }
        ownerToken = owner
        legacy = BrinkLegacyDownloadRecovery(context, enqueuePrefs, manager, owner)
        val gen = BrinkStorage.databaseGeneration
        val epoch = BrinkStorage.restoreEpoch()
        val ownerWrites = BrinkStorage.downloadOwnerWriteCount
        val verified = synchronized(operationLock) {
            verifiedOwner?.let { it.gen == gen && it.epoch == epoch && it.writes == ownerWrites && it.owner == owner } == true
        }
        if (!verified) {
            BrinkStorage.transaction(context) {
                val previous = BrinkStorage.read(context, "download-owner")
                if (previous != null && previous != owner) {
                    check(prefs.commitChanges { remove("ids").remove("automatic").remove("pending").remove("sources") })
                    BrinkDownloadCopyStore.clearForOwnerChange(context)
                }
                if (previous != owner) BrinkStorage.write(context, "download-owner", owner)
            }
            synchronized(operationLock) {
                verifiedOwner = VerifiedOwner(BrinkStorage.databaseGeneration, BrinkStorage.restoreEpoch(), BrinkStorage.downloadOwnerWriteCount, owner)
            }
        }
    }

    @Volatile private var ownedIds: Pair<String, Map<String, Long>>? = null
    private fun ids(): Map<String, Long> {
        val raw = prefs.getString("ids", "{}").orEmpty()
        ownedIds?.takeIf { it.first === raw }?.let { return it.second }
        return runCatching {
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { json.getLong(it) }
        }.getOrDefault(emptyMap()).also { ownedIds = raw to it }
    }

    internal fun recentForAdDetection(): List<String> {
        val recent = java.util.PriorityQueue<Map.Entry<String, Long>>(compareBy { it.value })
        for (entry in ids().entries) {
            recent.add(entry)
            if (recent.size > 24) recent.poll()
        }
        return recent.sortedByDescending { it.value }.map { it.key }
    }

    fun snapshot(): Map<String, OfflineDownload> {
        val automatic = automaticIds()
        val owned = snapshot(ids(), strict = false, display = true).mapValues { (id, value) -> value.copy(automatic = id in automatic) }
        val pending = pendingRecords()
        return owned + pending.keys().asSequence().associateWith { id ->
            OfflineDownload(id, -1L, DownloadManager.STATUS_PENDING, automatic = pending.getJSONObject(id).optBoolean("automatic"), pendingSlot = true)
        }
    }

    /** Only the already-known, live platform transfers need periodic progress reads. */
    fun activeUpdates(active: Map<String, OfflineDownload>): Map<String, OfflineDownload> {
        val owned = ids()
        val requested = active.mapNotNull { (id, download) ->
            owned[id]?.takeIf { it == download.downloadId }?.let { id to it }
        }.toMap()
        return snapshot(requested, display = true).mapValues { (id, value) -> value.copy(automatic = active.getValue(id).automatic) }
    }
    /** Car browse badges for one returned page: a single platform query over at most that page's owned transfers. */
    internal fun pageStatuses(episodeIds: Collection<String>): Map<String, Int> {
        if (episodeIds.isEmpty()) return emptyMap()
        val owned = ids()
        val requested = episodeIds.asSequence().mapNotNull { id -> owned[id]?.takeIf { it >= 0 }?.let { id to it } }.toMap()
        val pending = pendingRecords()
        val result = HashMap<String, Int>()
        episodeIds.forEach { if (pending.has(it)) result[it] = DownloadManager.STATUS_PENDING }
        snapshot(requested).forEach { (id, row) -> result[id] = row.status }
        return result
    }
    internal fun hasPending(): Boolean = pendingRecords().length() > 0
    internal fun hasInterruptedTransfer(): Boolean = journal.hasEntries()
    private fun pendingRecords() = JSONObject(prefs.getString("pending", "{}")!!)
    private fun sources() = JSONObject(prefs.getString("sources", "{}")!!)
    private fun source(episode: Episode, automatic: Boolean, unmeteredOnly: Boolean, expectedBytes: Long): JSONObject = JSONObject()
        .put("id", episode.id).put("showId", episode.showId).put("title", episode.title.take(512))
        .put("showTitle", episode.showTitle.take(512)).put("audio", episode.audio).put("mimeType", episode.mimeType).put("automatic", automatic)
        .put("unmeteredOnly", unmeteredOnly).put("expectedBytes", expectedBytes).put("requestedAt", System.currentTimeMillis())
    private fun episode(value: JSONObject) = Episode(value.getString("id"), value.getString("showId"), value.getString("title"),
        value.getString("showTitle"), "", value.getString("audio"), 0, "", 0, mimeType = value.optString("mimeType"))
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
        return lookupOwned(episodeId) ?: pendingRecords().optJSONObject(episodeId)?.let {
            OfflineDownload(episodeId, -1L, DownloadManager.STATUS_PENDING, automatic = it.optBoolean("automatic"), pendingSlot = true)
        }
    }
    internal fun completedCopy(episodeId: String): OfflineDownload? =
        lookupOwned(episodeId)?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }

    private fun lookupOwned(episodeId: String): OfflineDownload? {
        val raw = prefs.getString("ids", "{}").orEmpty()
        val rows = lookupIndex?.takeIf { it.first === raw }?.second ?: runCatching { JSONObject(raw) }.getOrNull()
            ?.also { lookupIndex = raw to it } ?: return null
        if (!rows.has(episodeId)) return null
        val id = rows.optLong(episodeId, Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE } ?: return null
        return snapshot(mapOf(episodeId to id))[episodeId]
    }

    /** [display] rows are for the UI; download logic (redirect plans, re-requests) needs the platform status. */
    private fun snapshot(requested: Map<String, Long>, strict: Boolean = true, display: Boolean = false): Map<String, OfflineDownload> {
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
        var redirectSources: JSONObject? = null
        fun awaitingRedirect(episodeId: String): Boolean {
            val source = (redirectSources ?: sources().also { redirectSources = it }).optJSONObject(episodeId) ?: return false
            return !source.optBoolean("redirectRecovered") && !source.optBoolean(REDIRECT_ABANDONED)
        }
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
                val mediaColumn = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE)
                if (status == DownloadManager.STATUS_SUCCESSFUL && mediaColumn >= 0 &&
                    BrinkDownloadRedirects.isErrorPage(cursor.getString(mediaColumn))) {
                    found[id] = OfflineDownload(episode, id, DownloadManager.STATUS_FAILED,
                        reason = DownloadManager.ERROR_UNHANDLED_HTTP_CODE)
                    continue
                }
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
                // Android's download manager stops after 5 redirects and a third of podcast feeds use more.
                // BrinkDownloadRedirectWorker resolves the chain and starts the transfer again; until it does
                // or gives up, the episode is still downloading, not failed.
                if (display && status == DownloadManager.STATUS_FAILED && reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS &&
                    awaitingRedirect(episode)) status = DownloadManager.STATUS_RUNNING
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
        captureCompleted(id, downloadId)
    } }

    private fun captureCompleted(id: String, downloadId: Long) {
        val row = BrinkDownloadRepairInventory.queryFresh(context, listOf(downloadId))[downloadId] ?: return
        val proof = downloadProof(id, row)
        val path = BrinkDownloadCopyStore.fileForUri(context, id, proof.localUri) ?: return
        val file = BrinkDownloadCopyStore.evidence(context, id, path) ?: return
        if (BrinkDownloadReconciliationPolicy.decide(id, file.fileUri, proof, null, file) is BrinkDownloadReconciliationPolicy.Decision.Healthy)
            checkNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, downloadId, file, ownerToken))
    }

    /** Returns false when Android cannot prove whether an earlier request was accepted. */
    internal fun recoverInterruptedTransfers(): Boolean {
        if (!journal.hasEntries()) return true
        return BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (BrinkStorage.restoring) return@synchronized false
            val interrupted = try { journal.interrupted() } catch (_: RuntimeException) { null } ?: return@synchronized false
            if (interrupted.isEmpty()) return@synchronized true
            val owned = ids()
            val replacements = interrupted.filter { (attempt, transfer) ->
                transfer != null && owned[attempt.source.getString("id")] != transfer.id
            }
            if (replacements.any { (attempt, transfer) ->
                val episodeId = attempt.source.getString("id")
                owned.any { (id, downloadId) -> id != episodeId && downloadId == transfer?.id } ||
                    lookupOwned(episodeId)?.status in OWNED_PHASES
            }) return@synchronized false
            for ((attempt, transfer) in interrupted) {
                if (transfer == null) continue
                val source = attempt.source
                val episodeId = source.getString("id")
                if (owned[episodeId] != transfer.id) {
                    val savedSources = sources().apply { put(episodeId, source) }
                    val pending = pendingRecords().apply { remove(episodeId) }
                    recordTransfer(source, transfer.id, savedSources, pending)
                }
                if (transfer.status == DownloadManager.STATUS_SUCCESSFUL) captureCompleted(episodeId, transfer.id)
                if (transfer.status == DownloadManager.STATUS_FAILED) {
                    redirectPlan(transfer.id)?.let { plan -> BrinkStorage.onCommit {
                        BrinkPersistenceExecutor.submit { BrinkDownloadRedirectWorker.schedule(context.applicationContext, plan) }
                    } }
                }
            }
            journal.settle(interrupted.map { it.attempt })
            true
        } }
    }

    private fun requireRecoveredTransfers() {
        brinkCheck(recoverInterruptedTransfers(), R.string.brink_ui2_download_still_checking)
    }

    internal fun hasUnscannedLegacyTransfers(): Boolean = legacy.hasUnscannedTransfers()

    internal fun recoverLegacyCompletion(downloadId: Long) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (downloadId <= 0 || BrinkStorage.restoring || !legacy.mayOwn(downloadId) || downloadId in ids().values) return@synchronized
        val row = BrinkDownloadRepairInventory.queryFresh(context, listOf(downloadId))[downloadId] ?: return@synchronized
        if (row.status == DownloadManager.STATUS_SUCCESSFUL) legacy.resolve(row)?.let { adoptLegacy(it, row, respectRemoval = true) }
    } }

    /** Discovery runs on the worker. Claim each verified transfer in a short ownership transaction. */
    internal fun recoverLegacyBatch(epoch: Long) {
        if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !legacy.hasUnscannedTransfers()) return
        requireRecoveredTransfers()
        val claimed = ids().values.toHashSet()
        val page = legacy.nextPage(claimed) ?: return
        val generation = BrinkStorage.playbackRevision().library
        val resolved = page.rows.mapNotNull { row -> legacy.resolve(row)?.let { row.id to it } }.toMap()
        val episodes = resolved.values.distinctBy { it.id }
        val matches = legacy.matches(episodes, claimed, page.scan.ceiling)
        val candidates = page.rows.mapNotNull { row ->
            val episode = resolved[row.id] ?: return@mapNotNull null
            val match = matches[episode.id]
            (episode to row).takeIf { match?.ambiguous == false && match.row.id == row.id }
        }
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !recoverInterruptedTransfers() ||
                generation != BrinkStorage.playbackRevision().library) return@synchronized
            val adopted = claimLegacy(candidates, respectRemoval = true)
            val unresolved = page.rows.mapTo(mutableSetOf()) { it.id }.apply { removeAll(adopted) }
            BrinkStorage.onCommit { legacy.commit(page, unresolved) }
        } }
    }

    private fun adoptLegacy(episode: Episode, row: BrinkDownloadRepairInventory.Row, respectRemoval: Boolean = false): Boolean =
        legacy.identifies(episode, row) && row.id in claimLegacy(listOf(episode to row), respectRemoval)

    /** The caller has matched the candidates. Re-read Android and commit changed ownership together. */
    private fun claimLegacy(candidates: List<Pair<Episode, BrinkDownloadRepairInventory.Row>>, respectRemoval: Boolean): Set<Long> {
        if (candidates.isEmpty()) return emptySet()
        val current = ids().toMutableMap()
        val claimed = current.values.toHashSet()
        val fresh = BrinkDownloadRepairInventory.queryFresh(context, candidates.map { (_, row) -> row.id })
        val pending = pendingRecords()
        val automatic = automaticRecords()
        val settled = mutableSetOf<Long>()
        var changed = false
        for ((episode, candidate) in candidates) {
            val episodeId = episode.id
            if (current[episodeId] == candidate.id) { settled += candidate.id; continue }
            if (candidate.id in claimed || episodeId in current && lookupOwned(episodeId)?.status in OWNED_PHASES) continue
            if (respectRemoval && isAutoSuppressed(episodeId)) continue
            val row = fresh[candidate.id] ?: continue
            if (row.status !in OWNED_PHASES || !legacy.stillIdentifies(episodeId, candidate, row)) continue
            if (row.status == DownloadManager.STATUS_SUCCESSFUL && !verifyLegacyCopy(episodeId, row)) continue
            current[episodeId] = row.id
            claimed += row.id
            pending.remove(episodeId)
            // Older requests lack reliable attribution, so keep recovered media out of automatic cleanup.
            automatic.remove(episodeId)
            BrinkArchiveStore(context).touchDownload(episodeId)
            settled += row.id
            changed = true
        }
        if (changed) check(prefs.commitChanges { putString("ids", JSONObject(current).toString()).putString("pending", pending.toString())
            .putString("automatic", automatic.toString()) })
        if (settled.isNotEmpty()) BrinkStorage.onCommit { legacy.settled(settled) }
        return settled
    }

    private fun verifyLegacyCopy(episodeId: String, row: BrinkDownloadRepairInventory.Row): Boolean {
        val file = legacy.trustedFile(episodeId, row) ?: return false
        val evidence = BrinkDownloadCopyStore.evidence(context, episodeId, file)
        if (evidence != null) {
            val proof = downloadProof(episodeId, row)
            if (BrinkDownloadReconciliationPolicy.decide(episodeId, evidence.fileUri, proof, null, evidence)
                !is BrinkDownloadReconciliationPolicy.Decision.Healthy) return false
            return BrinkDownloadCopyStore.recordCompleted(context, episodeId, row.id, evidence, ownerToken) != null
        }
        // Android may add a numeric suffix to an explicit name. Keep the platform ID for these
        // copies, with the same size and regular-file checks used for exact destination proofs.
        if (file.name == BrinkDownloadCopyStore.filename(episodeId)) return false
        return try {
            val attributes = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            attributes.isRegularFile && file.canRead() && attributes.size() > 0 && attributes.size() == row.done &&
                (row.total <= 0 || row.total == row.done)
        } catch (_: IOException) { false } catch (_: SecurityException) { false }
    }

    private fun downloadProof(id: String, row: BrinkDownloadRepairInventory.Row): BrinkDownloadReconciliationPolicy.Row {
        val uri = BrinkDownloadCopyStore.fileForUri(context, id, row.localUri)?.let { Uri.fromFile(it).toString() } ?: row.localUri
        return BrinkDownloadReconciliationPolicy.Row(row.id, row.status, uri, row.done, row.total)
    }

    internal fun redirectPlan(downloadId: Long): BrinkDownloadRedirectPlan? =
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (downloadId <= 0 || BrinkStorage.restoring) return@synchronized null
            val episodeId = ids().entries.firstOrNull { it.value == downloadId }?.key ?: return@synchronized null
            val row = snapshot(mapOf(episodeId to downloadId))[episodeId]
            if (row?.status != DownloadManager.STATUS_FAILED || row.reason != DownloadManager.ERROR_TOO_MANY_REDIRECTS) return@synchronized null
            val source = sources().optJSONObject(episodeId) ?: return@synchronized null
            if (source.optBoolean("redirectRecovered") || source.optBoolean(REDIRECT_ABANDONED)) return@synchronized null
            val episode = episode(source)
            if (!BrinkPublisherVideo.canDownload(episode)) return@synchronized null
            val automatic = source.optBoolean("automatic")
            val settings = if (automatic) BrinkDownloadAutomation.settings(context) else null
            if (settings != null && (!settings.enabled || isAutoSuppressed(episodeId) || BrinkArchiveStore(context).isArchived(episodeId))) {
                return@synchronized null
            }
            val unmeteredOnly = source.optBoolean("unmeteredOnly") || settings?.wifiOnly == true
            val meteredOverride = source.optBoolean("meteredOverride")
            BrinkDownloadRedirectPlan(downloadId, episode, automatic, unmeteredOnly,
                source.optLong("expectedBytes"), meteredOverride, settings?.onlyWhenCharging == true,
                allowedOverMetered = if (automatic) !unmeteredOnly else meteredOverride || metered())
        } }

    /** The redirect worker gave up: show the row as a real failure the listener can retry. */
    internal fun abandonRedirect(downloadId: Long): Unit = BrinkStorage.transaction(context) { synchronized(operationLock) {
        val episodeId = ids().entries.firstOrNull { it.value == downloadId }?.key ?: return@synchronized
        val updated = sources()
        val source = updated.optJSONObject(episodeId) ?: return@synchronized
        if (source.optBoolean("redirectRecovered") || source.optBoolean(REDIRECT_ABANDONED)) return@synchronized
        source.put(REDIRECT_ABANDONED, true)
        check(prefs.commitChanges { putString("sources", updated.toString()) })
    } }

    /** Returns false only when the worker should wait for another transfer slot. */
    internal fun recoverRedirect(plan: BrinkDownloadRedirectPlan, destination: URI): Boolean =
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (!recoverInterruptedTransfers()) return@synchronized false
            if (redirectPlan(plan.downloadId) != plan) return@synchronized true
            val earlier = legacyMatch(plan.episode)
            if (earlier != null) return@synchronized !earlier.ambiguous && adoptLegacy(plan.episode, earlier.row)
            if (activeCount() >= capacity()) return@synchronized false
            val uri = BrinkDownloadRedirects.secureUri(destination.toASCIIString()) ?: return@synchronized true
            val updatedSources = sources()
            updatedSources.getJSONObject(plan.episode.id).put("redirectRecovered", true)
            enqueueTransfer(updatedSources.getJSONObject(plan.episode.id), uri.toASCIIString().toUri(), plan.downloadId,
                plan.allowedOverMetered, updatedSources)
            true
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
            val paths = BrinkDownloadCopyStore.expectedFiles(context, id)
            val indexed = paths.mapNotNull { inventory[it.absolutePath] }
            val ownedRow = current[id]?.let(fresh::get)
            if (current[id] != expectedOwnership[id] || pending.has(id) || id in durableProtected || id in BrinkDownloadPlaybackProtection.snapshot() || indexed.any { it.hasActive } ||
                ownedRow?.status == DownloadManager.STATUS_FAILED || ownedRow?.status in ACTIVE_PHASES || current[id] == 0L) { result += BrinkDownloadRepairCounts(skipped = 1); continue }
            val receipt = BrinkDownloadCopyStore.lookup(context, id, owner)
            val freshRows = indexed.mapNotNull { indexedRow -> fresh[indexedRow.id]?.takeIf { it.localUri == indexedRow.localUri } }.distinctBy { it.id }
            val row = ownedRow ?: freshRows.singleOrNull().takeIf { receipt == null }
            val proof = row?.let { downloadProof(id, it) }
            val expectedFile = BrinkDownloadCopyStore.fileForUri(context, id, proof?.localUri ?: receipt?.fileUri)
            val file = BrinkDownloadCopyStore.evidence(context, id, expectedFile)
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
                    if (paths.any { java.nio.file.Files.exists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) })
                        result += BrinkDownloadRepairCounts(unverified = 1)
                    else if (current[id] != null) result += BrinkDownloadRepairCounts(missing = 1)
                }
                BrinkDownloadReconciliationPolicy.Decision.Unverified -> result += BrinkDownloadRepairCounts(unverified = 1)
                BrinkDownloadReconciliationPolicy.Decision.Skipped -> result += BrinkDownloadRepairCounts(skipped = 1)
            }
        }
        if (changed || ownershipChanged) check(prefs.commitChanges { putString("ids", JSONObject(current).toString()).putString("automatic", automatic.toString()) })
        checkActive(); check(epoch == BrinkStorage.restoreEpoch() && owner == BrinkDownloadCopyStore.deviceOwner(context))
        result
    } }

    fun request(episode: Episode, automatic: Boolean = false, unmeteredOnly: Boolean = false, expectedBytes: Long = 0, meteredOverride: Boolean = false) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        brinkRequire(BrinkPublisherVideo.canDownload(episode), R.string.brink_ui2_stream_only)
        brinkRequire(episode.audio.toUri().let { it.scheme.equals("https", true) && !it.host.isNullOrBlank() && it.userInfo == null }, R.string.brink_ui2_download_https_only)
        requireRecoveredTransfers()
        val ownedId = ids()[episode.id]
        val existing = ownedId?.let { snapshot(mapOf(episode.id to it))[episode.id] }
        if (existing != null && existing.status != DownloadManager.STATUS_FAILED) {
            if (!automatic) { promoteManual(episode.id); BrinkArchiveStore(context).unarchive(listOf(episode.id)) }
            return@synchronized
        }
        if (automatic && (isAutoSuppressed(episode.id) || BrinkArchiveStore(context).isArchived(episode.id))) return@synchronized
        val earlier = legacyMatch(episode)
        if (earlier != null) {
            brinkCheck(!earlier.ambiguous && adoptLegacy(episode, earlier.row), R.string.brink_ui2_download_earlier_unverified)
            if (!automatic) BrinkArchiveStore(context).unarchive(listOf(episode.id))
            return@synchronized
        }
        val pending = pendingRecords()
        if (pending.has(episode.id)) {
            if (!automatic) { pending.getJSONObject(episode.id).put("automatic", false); check(prefs.commitChanges { putString("pending", pending.toString()) }); BrinkArchiveStore(context).unarchive(listOf(episode.id)) }
            return@synchronized
        }
        // Automatic admission is retried by maintenance; only explicit manual intent waits in our queue.
        if (automatic && activeCount() >= capacity()) return@synchronized
        val source = source(episode, automatic, unmeteredOnly, expectedBytes).put("meteredOverride", meteredOverride)
        val savedSources = sources()
        // Keep retry metadata tiny: completed rows can always be reconstituted from catalog on demand.
        if (savedSources.length() >= 1000) snapshot(ids()).filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys.forEach(savedSources::remove)
        savedSources.put(episode.id, source)
        brinkRequire(savedSources.length() <= 1000 && savedSources.toString().toByteArray().size <= 1024 * 1024, R.string.brink_ui2_download_queue_full)
        check(prefs.commitChanges { putString("sources", savedSources.toString()) })
        if (activeCount() >= capacity() || (!automatic && !drainingPending && !meteredOverride && pending.length() > 0)) {
            existing?.takeIf { it.downloadId >= 0 }?.let { manager.remove(it.downloadId) }
            pending.put(episode.id, source)
            check(prefs.commitChanges { putString("pending", pending.toString()).putString("ids", JSONObject(ids() - episode.id).toString()) })
            if (!automatic) BrinkArchiveStore(context).unarchive(listOf(episode.id))
            BrinkDownloadAutomation.requestRun(context)
            BrinkPersistenceExecutor.submit { BrinkDownloadAutomation.scheduleQueueDrain(context.applicationContext) }
            return@synchronized
        }
        val allowMetered = if (automatic) !unmeteredOnly else meteredOverride || metered()
        enqueueTransfer(source, episode.audio.toUri(), existing?.downloadId, allowMetered)
    } }

    private fun legacyMatch(episode: Episode): BrinkLegacyDownloadRecovery.Match? =
        if (legacy.needsAdmissionCheck()) legacy.matches(listOf(episode), ids().values.toHashSet())[episode.id] else null

    private fun enqueueTransfer(source: JSONObject, transferUri: Uri, previousId: Long?,
        allowMetered: Boolean, updatedSources: JSONObject? = null) {
        val episodeId = source.getString("id")
        val filename = BrinkDownloadCopyStore.filename(episodeId)
        val removable = if (prefs.getString("location", BrinkDownloadLocation.PRIMARY) == BrinkDownloadLocation.REMOVABLE) BrinkDownloadLocation.removableDir(context) else null
        val directory = removable ?: (context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS) ?: brinkFail(R.string.brink_ui2_download_storage_missing))
        val request = DownloadManager.Request(transferUri)
            .setTitle(source.getString("title")).setDescription(source.getString("showTitle"))
            .addRequestHeader("User-Agent", BrinkDownloadRedirects.USER_AGENT)
            .apply { BrinkFeedCredentials.authorization(context, transferUri.toString())?.let { addRequestHeader("Authorization", it) } }
            .setAllowedOverMetered(allowMetered).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            // SD card copies live in Brink's own app folder on that card; DownloadManager allows app-specific dirs on any volume.
            .apply { if (removable != null) setDestinationUri(Uri.fromFile(java.io.File(removable, filename)))
                else setDestinationInExternalFilesDir(context, Environment.DIRECTORY_PODCASTS, filename) }
        previousId?.takeIf { it >= 0 }?.let { manager.remove(it) }
        BrinkDownloadCopyStore.forget(context, episodeId, ownerToken)
        val attempt = journal.begin(source, transferUri.toString(), File(directory, filename).absolutePath)
        val id = manager.enqueue(request)
        brinkCheck(id >= 0, R.string.brink_ui2_download_enroll_failed)
        journal.accepted(attempt, id) { manager.remove(id) }
        recordTransfer(source, id, updatedSources)
        BrinkDownloadAutomation.requestRun(context)
    }

    private fun recordTransfer(source: JSONObject, id: Long, updatedSources: JSONObject?, pending: JSONObject? = null) {
        val episodeId = source.getString("id")
        val automatic = source.optBoolean("automatic")
        val ownership = automaticRecords()
        if (automatic) ownership.put(episodeId, JSONObject().put("downloadId", id).put("showId", source.getString("showId"))
            .put("expectedBytes", source.optLong("expectedBytes").coerceAtLeast(0)).put("requestedAt", source.optLong("requestedAt")))
        else ownership.remove(episodeId)
        check(prefs.commitChanges {
            putString("ids", JSONObject(ids() + (episodeId to id)).toString())
            putString("automatic", ownership.toString())
            if (updatedSources != null) putString("sources", updatedSources.toString())
            if (pending != null) putString("pending", pending.toString())
        })
        if (!automatic) BrinkArchiveStore(context).unarchive(listOf(episodeId))
        BrinkArchiveStore(context).touchDownload(episodeId)
    }

    fun remove(episodeId: String): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        requireRecoveredTransfers()
        if (lookup(episodeId)?.status == DownloadManager.STATUS_SUCCESSFUL && episodeId in protectedDownloads()) return@synchronized false
        // A deliberate removal must not be undone by the next automatic queue scan.
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
        true
    } }
    private fun removeOwned(episodeId: String) {
        val currentIds = ids()
        val downloadId = currentIds[episodeId]
        val existing = lookup(episodeId)
        if (existing?.recoveredFile == true || downloadId == -2L) {
            brinkCheck(BrinkDownloadCopyStore.removeFile(context, episodeId, ownerToken), R.string.brink_ui2_download_file_changed)
        } else BrinkDownloadCopyStore.forget(context, episodeId, ownerToken)
        val pending = pendingRecords()
        val sources = sources()
        val pendingChanged = pending.remove(episodeId) != null
        val sourcesChanged = sources.remove(episodeId) != null
        if (pendingChanged || sourcesChanged) {
            check(prefs.commitChanges {
                if (pendingChanged) putString("pending", pending.toString())
                if (sourcesChanged) putString("sources", sources.toString())
            })
        }
        downloadId?.takeIf { it >= 0 }?.let { manager.remove(it) }
        val automatic = automaticRecords()
        val idChanged = episodeId in currentIds
        val automaticChanged = automatic.remove(episodeId) != null
        if (idChanged || automaticChanged) {
            check(prefs.commitChanges {
                if (idChanged) putString("ids", JSONObject(currentIds - episodeId).toString())
                if (automaticChanged) putString("automatic", automatic.toString())
            })
        }
    }
    internal fun automaticRecords(): JSONObject = JSONObject(prefs.getString("automatic", "{}")!!)
    internal fun automaticIds(): Set<String> {
        val ids = ids()
        val records = automaticRecords()
        return records.keys().asSequence().filter { records.getJSONObject(it).optLong("downloadId") == ids[it] }.toSet()
    }
    /** Automatic copies of [showId] that [counts] toward its limit (by default all owned ones). */
    internal fun automaticCount(showId: String, snapshot: Map<String, OfflineDownload> = snapshot(),
        counts: (String) -> Boolean = { true }): Int {
        val records = automaticRecords()
        return automaticIds().count { records.getJSONObject(it).optString("showId") == showId &&
            snapshot[it]?.status in OWNED_PHASES && counts(it) }
    }
    internal fun automaticReservedBytes(snapshot: Map<String, OfflineDownload>): Long {
        val records = automaticRecords()
        return automaticIds().fold(0L) { total, id ->
            if (snapshot[id]?.status !in OWNED_PHASES) return@fold total
            val size = maxOf(snapshot[id]?.bytes ?: 0, records.getJSONObject(id).optLong("expectedBytes", 0))
            if (size > Long.MAX_VALUE - total) Long.MAX_VALUE else total + size
        }
    }
    /** Unfollowing a show stops its automatic transfers that haven't finished; finished copies stay. */
    internal fun cancelAutomatic(showId: String, keep: Set<String>): Int = BrinkStorage.transaction(context) { synchronized(operationLock) {
        val records = automaticRecords()
        // Check only this show's currently owned rows. The display snapshot can
        // represent failed redirects as running and does unrelated file recovery.
        val candidates = ids().filter { (id, downloadId) ->
            id !in keep && records.optJSONObject(id)?.let { it.optString("showId") == showId &&
                it.optLong("downloadId", Long.MIN_VALUE) == downloadId } == true
        }
        val running = snapshot(candidates).filterValues { it.status in ACTIVE_PHASES }.keys
        running.forEach(::removeOwned)
        running.size
    } }
    internal fun removeAutomatic(episodeId: String, protected: () -> Boolean): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (episodeId !in automaticIds() || protected()) return@synchronized false
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
        true
    } }
    internal fun resetAutomaticOwnership() = BrinkStorage.transaction(context) { synchronized(operationLock) {
        check(prefs.commitChanges { remove("automatic").remove("pending").remove("sources").putString("autoGeneration", java.util.UUID.randomUUID().toString()) })
        BrinkStorage.onCommit(legacy::invalidate)
    } }
    private fun promoteManual(episodeId: String) {
        val records = automaticRecords().apply { remove(episodeId) }
        val source = sources(); source.optJSONObject(episodeId)?.put("automatic", false)
        check(prefs.commitChanges { putString("automatic", records.toString()).putString("sources", source.toString()) })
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
    internal fun drainPending(epoch: Long): Int {
        if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return 0
        requireRecoveredTransfers()
        val ordered = pendingRecords().let { queued ->
            queued.keys().asSequence().sortedWith(compareBy<String> { queued.getJSONObject(it).optLong("requestedAt") }.thenBy { it }).toList()
        }
        if (ordered.isEmpty()) return 0
        val maximum = capacity()
        // Newly enqueued transfers may not immediately appear in Android's active query.
        val availableAtStart = maximum - activeCount()
        var admitted = 0
        for (id in ordered) {
            if (admitted >= availableAtStart) break
            val enqueued = BrinkStorage.transaction(context) { synchronized(operationLock) {
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || activeCount() >= maximum) return@synchronized null
                val queued = pendingRecords()
                val value = queued.optJSONObject(id) ?: return@synchronized false
                val automatic = value.optBoolean("automatic")
                val config = BrinkDownloadAutomation.settings(context)
                if (automatic && (!config.enabled || !BrinkDownloadConstraints.chargingAllowed(context, config.onlyWhenCharging))) return@synchronized false
                val transfer = episode(value)
                val suppressed = automatic && (isAutoSuppressed(id) || BrinkArchiveStore(context).isArchived(id))
                // A legacy queued manifest is not an offline copy of the media tracks.
                val cannotDownload = !BrinkPublisherVideo.canDownload(transfer) || !value.has("mimeType") &&
                    BrinkCatalogStore.preview(context, id)?.let { !BrinkPublisherVideo.canDownload(it) } == true
                queued.remove(id)
                check(prefs.commitChanges { putString("pending", queued.toString()) })
                if (suppressed || cannotDownload) return@synchronized false
                drainingPending = true
                try {
                    request(transfer, automatic, value.optBoolean("unmeteredOnly"), value.optLong("expectedBytes"), value.optBoolean("meteredOverride"))
                } finally { drainingPending = false }
                true
            } } ?: break
            if (enqueued) admitted++
        }
        return admitted
    }

    /** Explicit Wi-Fi override is a fresh manual request; Android still enforces Data Saver. */
    fun downloadNow(episode: Episode): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        requireRecoveredTransfers()
        if (!BrinkPublisherVideo.canDownload(episode)) return@synchronized false
        val existing = lookup(episode.id) ?: return@synchronized false
        if (existing.pendingSlot || existing.status != DownloadManager.STATUS_PAUSED || existing.reason != DownloadManager.PAUSED_QUEUED_FOR_WIFI) return@synchronized false
        if (BrinkDownloadConstraints.dataSaverBlocks(context)) return@synchronized false
        brinkCheck(legacyMatch(episode) == null, R.string.brink_ui2_download_earlier_unverified)
        removeOwned(episode.id)
        request(episode, meteredOverride = true)
        true
    } }

    /** Each invocation scans a fair bounded page, including protected/nonmatching rows. */
    fun manage(action: BrinkDownloadManagementAction, limit: Int = 32, epoch: Long = BrinkStorage.restoreEpoch(), keepLiked: Boolean = false): BrinkDownloadManagementResult =
        BrinkStorage.transaction(context) { synchronized(operationLock) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@synchronized BrinkDownloadManagementResult(0, 0)
            requireRecoveredTransfers()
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
            check(prefs.commitChanges { putString(cursorKey, if (remaining == 0) "" else last) })
            BrinkDownloadAutomation.requestRun(context)
            BrinkDownloadManagementResult(processed, skipped, remaining)
        } }
    private data class MoveSource(val receiptId: Long, val platformId: Long?, val evidence: BrinkDownloadFileEvidence)

    private fun completedMoveSource(id: String, row: BrinkDownloadRepairInventory.Row?): MoveSource? {
        if (row != null) {
            val proof = downloadProof(id, row)
            val path = BrinkDownloadCopyStore.fileForUri(context, id, proof.localUri) ?: return null
            val file = BrinkDownloadCopyStore.evidence(context, id, path) ?: return null
            return if (BrinkDownloadReconciliationPolicy.decide(id, file.fileUri, proof, null, file)
                is BrinkDownloadReconciliationPolicy.Decision.Healthy) MoveSource(row.id, row.id, file) else null
        }
        val receipt = BrinkDownloadCopyStore.lookup(context, id, ownerToken) ?: return null
        val path = BrinkDownloadCopyStore.fileForUri(context, id, receipt.fileUri) ?: return null
        val file = BrinkDownloadCopyStore.evidence(context, id, path) ?: return null
        return MoveSource(receipt.downloadId, null, file)
    }

    /** Move only batches of owned copies. Read and copy audio outside the library transaction. */
    fun relocate(limit: Int = 16, epoch: Long = BrinkStorage.restoreEpoch(), checkActive: () -> Unit = {}): BrinkDownloadManagementResult {
        require(limit in 1..BrinkDownloadRepairInventory.CHUNK_SIZE)
        if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) return BrinkDownloadManagementResult(0, 0)
        val selected = location()
        val target = (BrinkDownloadLocation.directory(context, selected) ?: brinkFail(R.string.brink_ui2_download_location_missing)).canonicalFile
        val owned = ids()
        val cursorKey = "management:relocate"
        val candidates = BrinkDownloadManagementPolicy.page(owned.keys, prefs.getString(cursorKey, "").orEmpty(), limit)
        val rows = BrinkDownloadRepairInventory.queryFresh(context, candidates.mapNotNull { owned[it]?.takeIf { id -> id > 0 } })
        var processed = 0
        var skipped = 0
        for (id in candidates) {
            checkActive()
            if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) break
            val owner = owned.getValue(id)
            val row = rows[owner]
            val source = completedMoveSource(id, row)
            if (source == null) {
                if (row?.status == DownloadManager.STATUS_SUCCESSFUL || owner == -2L) skipped++
                continue
            }
            val destination = File(target, BrinkDownloadCopyStore.filename(id))
            if (source.evidence.canonicalPath == destination.path) continue
            if (id in protectedDownloads() || !moveCopy(id, owner, source, destination, selected, epoch, checkActive)) skipped++
            else processed++
        }
        val last = candidates.lastOrNull().orEmpty()
        val remaining = owned.keys.count { it > last }
        BrinkStorage.transaction(context) {
            if (!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                check(prefs.commitChanges { putString(cursorKey, if (remaining == 0) "" else last) })
        }
        return BrinkDownloadManagementResult(processed, skipped, remaining)
    }

    private fun moveCopy(id: String, owner: Long, source: MoveSource, destination: File, location: String, epoch: Long,
        checkActive: () -> Unit): Boolean {
        val oldFile = File(source.evidence.canonicalPath)
        val staged = try { File.createTempFile(".brink-move-", ".part", destination.parentFile) }
        catch (_: IOException) { return false }
        catch (_: SecurityException) { return false }
        try {
            Files.newInputStream(oldFile.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
                staged.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (staged.length() != source.evidence.bytes) return false
            val committed = BrinkStorage.transaction(context) { synchronized(operationLock) {
                checkActive()
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || ids()[id] != owner || location != location() ||
                    id in protectedDownloads() || BrinkDownloadLocation.directory(context, location)?.canonicalFile != destination.parentFile) return@synchronized false
                val current = if (owner > 0) BrinkDownloadRepairInventory.queryFresh(context, listOf(owner))[owner] else null
                if (completedMoveSource(id, current) != source) return@synchronized false
                Files.move(staged.toPath(), destination.toPath())
                BrinkStorage.onRollback { Files.deleteIfExists(destination.toPath()) }
                val copied = checkNotNull(BrinkDownloadCopyStore.evidence(context, id, destination))
                checkNotNull(BrinkDownloadCopyStore.recordCompleted(context, id, source.receiptId, copied, ownerToken))
                val automatic = automaticRecords()
                automatic.optJSONObject(id)?.takeIf { it.optLong("downloadId") == owner }?.put("downloadId", -2L)
                check(prefs.commitChanges { putString("ids", JSONObject(ids() + (id to -2L)).toString())
                    .putString("automatic", automatic.toString()) })
                true
            } }
            if (!committed) return false
            synchronized(copySnapshotLock) { copySnapshots.remove(id) }
            // The destination is already usable if Android cannot clean up the old copy.
            runCatching {
                BrinkStorage.transaction(context) { synchronized(operationLock) {
                    val receipt = BrinkDownloadCopyStore.metadata(context, id, ownerToken)
                    if (ids()[id] == -2L && receipt?.fileUri == Uri.fromFile(destination).toString() &&
                        BrinkDownloadCopyStore.evidence(context, id, oldFile) == source.evidence) {
                        if (source.platformId != null) manager.remove(source.platformId)
                        else oldFile.delete()
                    }
                } }
            }
            return true
        } catch (_: IOException) { return false }
        catch (_: SecurityException) { return false }
        finally { staged.delete() }
    }
    /** Episode IDs with any download record (finished, running, failed or waiting for a slot), without a platform query. */
    internal fun recordedIds(): Set<String> = ids().keys + pendingRecords().keys().asSequence().toSet()

    /** What [repoint] would do for one episode, decided before the merge writes anything. */
    internal enum class Repoint { None, Rekey, MoveFile, KeepBoth, Busy }

    private class RepointSource(val owned: Long?, val move: MoveSource?)

    /**
     * Classifies the download of [from] for [BrinkDuplicateFollowMerge]: nothing to do, a record without a file to
     * re-key, a finished copy to move, a copy to leave because [to] has its own download, or Busy when a transfer is
     * still running or the copy cannot be verified. Busy leaves the whole feed for a later launch.
     */
    internal fun repointPlan(from: String, to: String): Repoint = BrinkStorage.transaction(context) { synchronized(operationLock) {
        classify(from, to).first
    } }

    private fun classify(from: String, to: String): Pair<Repoint, RepointSource?> {
        val owned = ids()[from]
        val waiting = pendingRecords().has(from)
        if (owned == null && !waiting) return Repoint.None to null
        // A download of the kept episode already exists: both stay, the dropped copy's file under its own episode.
        if (ids()[to] != null || pendingRecords().has(to)) return Repoint.KeepBoth to null
        if (journal.hasEntries() || from in BrinkDownloadPlaybackProtection.snapshot()) return Repoint.Busy to null
        if (owned == null) return Repoint.Rekey to RepointSource(null, null)
        if (owned > 0) {
            val row = BrinkDownloadRepairInventory.queryFresh(context, listOf(owned))[owned]
                ?: return Repoint.Rekey to RepointSource(owned, null)
            return when (row.status) {
                in ACTIVE_PHASES -> Repoint.Busy to null
                DownloadManager.STATUS_FAILED -> Repoint.Rekey to RepointSource(owned, null)
                DownloadManager.STATUS_SUCCESSFUL -> movable(owned, to, completedMoveSource(from, row) ?: halfMoved(from, to, row))
                else -> Repoint.Busy to null
            }
        }
        if (owned == -2L) return movable(owned, to, completedMoveSource(from, null) ?: halfMoved(from, to, null))
        return Repoint.Busy to null
    }

    /** A verified copy can move unless some other file already holds [to]'s name in that folder. */
    private fun movable(owned: Long, to: String, source: MoveSource?): Pair<Repoint, RepointSource?> {
        source ?: return Repoint.Busy to null
        val destination = File(File(source.evidence.canonicalPath).parentFile, BrinkDownloadCopyStore.filename(to))
        if (source.evidence.canonicalPath != destination.path && destination.exists()) return Repoint.Busy to null
        return Repoint.MoveFile to RepointSource(owned, source)
    }

    /**
     * A finished copy already renamed to [to]'s file name by a merge whose transaction then rolled back (the process
     * died between the rename and the commit, so the rollback could not rename it back). The old name is gone and the
     * new one holds a file of the recorded size: finish the move rather than report the download missing.
     */
    private fun halfMoved(from: String, to: String, row: BrinkDownloadRepairInventory.Row?): MoveSource? {
        val receipt = if (row == null) BrinkDownloadCopyStore.metadata(context, from, ownerToken) ?: return null else null
        val old = BrinkDownloadCopyStore.fileForUri(context, from, row?.localUri ?: receipt?.fileUri) ?: return null
        if (old.exists()) return null
        val renamed = BrinkDownloadCopyStore.evidence(context, to, File(old.parentFile, BrinkDownloadCopyStore.filename(to))) ?: return null
        val expected = row?.total?.takeIf { it > 0 } ?: receipt?.bytes ?: return null
        if (renamed.bytes != expected) return null
        return MoveSource(row?.id ?: receipt!!.downloadId, row?.id, renamed)
    }

    /**
     * Moves the download record of [from] to [to] (see [repointPlan]); must run inside the merge's transaction. A
     * finished file is renamed to [to]'s name in its own folder, since every download check binds the file name to
     * the episode ID; nothing is copied or downloaded again. If the transaction rolls back the file is renamed back.
     */
    internal fun repoint(from: String, to: String, toShowId: String): Repoint = BrinkStorage.transaction(context) { synchronized(operationLock) {
        val (decision, source) = classify(from, to)
        if (decision != Repoint.Rekey && decision != Repoint.MoveFile) return@synchronized decision
        val owned = source?.owned
        val automatic = automaticRecords()
        val pending = pendingRecords()
        val sources = sources()
        var target = owned
        val move = source?.move
        if (decision == Repoint.MoveFile && move != null) {
            val destination = File(File(move.evidence.canonicalPath).parentFile, BrinkDownloadCopyStore.filename(to))
            if (move.evidence.canonicalPath != destination.path) {
                val old = File(move.evidence.canonicalPath)
                check(!destination.exists()) { "Another file already uses this download name" }
                Files.move(old.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                BrinkStorage.onRollback { runCatching { Files.move(destination.toPath(), old.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE) } }
            }
            val evidence = checkNotNull(BrinkDownloadCopyStore.evidence(context, to, destination)) { "The moved download could not be read" }
            checkNotNull(BrinkDownloadCopyStore.recordCompleted(context, to, move.receiptId, evidence, ownerToken))
            BrinkDownloadCopyStore.forget(context, from, ownerToken)
            target = -2L
            move.platformId?.let { platform -> BrinkStorage.onCommit { runCatching { manager.remove(platform) } } }
        }
        automatic.optJSONObject(from)?.let { record ->
            automatic.remove(from)
            if (owned == null || record.optLong("downloadId") == owned)
                automatic.put(to, JSONObject(record.toString()).put("showId", toShowId).apply { if (target != null) put("downloadId", target) })
        }
        pending.optJSONObject(from)?.let { pending.remove(from); pending.put(to, it) }
        sources.optJSONObject(from)?.let { row ->
            sources.remove(from)
            sources.put(to, JSONObject(row.toString()).put("id", to).put("showId", toShowId))
        }
        val owners = ids() - from + (if (target != null) mapOf(to to target) else emptyMap())
        check(prefs.commitChanges { putString("ids", JSONObject(owners).toString()).putString("automatic", automatic.toString())
            .putString("pending", pending.toString()).putString("sources", sources.toString()) })
        synchronized(copySnapshotLock) { copySnapshots.remove(from); copySnapshots.remove(to) }
        decision
    } }

    /** A deliberate removal of the dropped copy's download must not be undone by automation fetching the kept copy. */
    internal fun moveSuppression(from: String, to: String) {
        if (isAutoSuppressed(from) && !isAutoSuppressed(to)) suppressAutomatic(to)
    }

    /**
     * iPhone "Remove leftover audio files": Brink's own download files that no download, queued request or transfer
     * refers to. Only `<sha256>.audio` names in Brink's app folders count, only when older than a day, and never while
     * an interrupted request or an unscanned legacy transfer could still claim one. Null when it isn't safe to say.
     */
    internal fun leftoverFiles(now: Long = System.currentTimeMillis()): List<File>? = synchronized(operationLock) {
        if (BrinkStorage.restoring || journal.hasEntries() || legacy.hasUnscannedTransfers()) return@synchronized null
        val known = HashSet<String>()
        fun claim(id: String) { runCatching { known += BrinkDownloadCopyStore.filename(id) } }
        ids().keys.forEach(::claim)
        pendingRecords().keys().forEach(::claim)
        sources().keys().forEach(::claim)
        automaticRecords().keys().forEach(::claim)
        // Any row Android still keeps for Brink, finished or not, owns its destination.
        runCatching {
            manager.query(DownloadManager.Query())?.use { cursor ->
                val column = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                while (column >= 0 && cursor.moveToNext()) {
                    cursor.getString(column)?.let { it.toUri().lastPathSegment }?.let(known::add)
                }
            }
        }.getOrElse { return@synchronized null }
        BrinkDownloadLocation.roots(context).flatMap { root ->
            root.listFiles()?.filter { file ->
                file.isFile && LEFTOVER_NAME.matches(file.name) && file.name !in known && now - file.lastModified() >= LEFTOVER_AGE_MS
            }.orEmpty()
        }.distinctBy { it.absolutePath }
    }

    /** Deletes the [files] that are still leftovers now; returns how many were removed. */
    internal fun removeLeftovers(files: List<File>): Int = synchronized(operationLock) {
        val current = leftoverFiles()?.mapTo(HashSet()) { it.absolutePath } ?: return@synchronized 0
        files.count { it.absolutePath in current && it.delete() }
    }

    fun setMetered(enabled: Boolean) { prefs.edit { putBoolean("metered", enabled) } }
    fun location(): String = prefs.getString("location", BrinkDownloadLocation.PRIMARY) ?: BrinkDownloadLocation.PRIMARY
    fun setLocation(value: String) { require(value in BrinkDownloadLocation.values); check(prefs.commitChanges { putString("location", value) }) }
    fun metered(): Boolean = prefs.getBoolean("metered", true)
}

/** Download destination for new downloads. Existing copies move only through [BrinkDownloads.relocate]. */
internal object BrinkDownloadLocation {
    const val PRIMARY = "primary"
    const val REMOVABLE = "removable"
    val values = setOf(PRIMARY, REMOVABLE)
    fun roots(context: Context): List<java.io.File> = buildList {
        context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)?.let(::add)
        addAll(removableDirs(context))
    }.distinct()
    fun directory(context: Context, location: String): File? =
        if (location == REMOVABLE) removableDir(context) else context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)
    fun removableDir(context: Context): java.io.File? = removableDirs(context).firstOrNull()
    internal fun removableDirs(context: Context): List<java.io.File> = runCatching {
        context.getExternalFilesDirs(Environment.DIRECTORY_PODCASTS).drop(1).filterNotNull().filter { dir ->
            Environment.isExternalStorageRemovable(dir) && Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED
        }
    }.getOrDefault(emptyList())
}
