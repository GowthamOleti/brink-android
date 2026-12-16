package club.cred.brink

import android.content.Context
import android.os.Bundle
import androidx.media3.session.SessionCommand
import club.cred.brink.wear.protocol.*
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal object BrinkWearSyncCommands {
    const val ACTION = "club.cred.brink.wear.SYNC"
    val command = SessionCommand(ACTION, Bundle.EMPTY)
}

/** Transactional replay protection and merge authority for the five requested saved episodes. */
internal object BrinkWearSyncStore {
    private const val GENERATION = "wear-peer-generation"
    private const val LEDGER = "wear-peer-ledger"
    private var restoreListener: (() -> Unit)? = null
    internal fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    fun install(context: Context) {
        if (restoreListener == null) restoreListener = {
            BrinkPersistenceExecutor.submit { BrinkStorage.transaction(context) {
                BrinkStorage.write(context, GENERATION, UUID.randomUUID().toString())
                BrinkStorage.write(context, LEDGER, "{}")
            } }; Unit
        }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
    }
    private fun generation(context: Context): String {
        val library = BrinkStorage.read(context, GENERATION)
            ?: UUID.randomUUID().toString().also { BrinkStorage.write(context, GENERATION, it) }
        // Android system restore/device transfer can replace the database without
        // calling the in-app restore listener. A non-backed-up incarnation fences it too.
        val file = File(context.noBackupFilesDir, "wear-peer-installation")
        val installation = file.takeIf { it.isFile && it.length() in 1..64 }?.readText()?.takeIf {
            it.matches(Regex("[a-zA-Z0-9-]{1,64}"))
        } ?: UUID.randomUUID().toString().also { token ->
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.outputStream().use { it.write(token.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            check(temporary.renameTo(file)) { "Could not save paired-device identity" }
        }
        return hash("$library\n$installation")
    }
    private fun stamp(context: Context, id: String, snapshot: ListeningSnapshot): BrinkPeerStamp {
        val generation = generation(context)
        val entry = snapshot.resumes[id]
        val position = (entry?.positionMs ?: 0).coerceIn(0, BrinkWearPeerProtocol.MAX_TIME_MS)
        val completed = id in snapshot.completed && id !in BrinkProgress(context).replayingIds()
        return BrinkPeerStamp(generation, hash("$generation\n$id\n$position\n$completed\n${entry?.lastPlayedAt ?: 0}\n${entry?.listenedMs ?: 0}"), position, completed)
    }
    fun exchange(context: Context, node: String, request: BrinkPeerRequest.Sync, busy: Set<String>,
        checkCurrent: () -> Unit = {}): BrinkPeerResponse.Sync = BrinkStorage.transaction(context) {
        require(node.isNotBlank() && node.length <= 200)
        checkCurrent(); check(!BrinkStorage.restoring)
        val progress = BrinkProgress(context)
        val generation = generation(context)
        prepareLedger(context, generation)
        val entries = request.changes.map { change ->
            checkCurrent()
            val episode = BrinkCatalogStore.preview(context, change.id)
            if (episode == null) return@map BrinkPeerProgress(change.id, change.replica, change.sequence, BrinkPeerStatus.Missing)
            val remote = stamp(context, change.id, progress.snapshot())
            val key = hash("$node\n${change.replica}\n${change.id}")
            val prior = prior(context, key, generation)
            val duplicate = prior != null && prior.sequence >= change.sequence
            val status = if (duplicate) BrinkPeerStatus.Ok else BrinkPeerMerge.decide(change, remote, change.id in busy)
            if (status == BrinkPeerStatus.Ok && change.dirty && !duplicate) {
                val (position, complete) = BrinkPeerMerge.merged(change, remote)
                val duration = episode.durationSeconds.takeIf { it > 0 }?.coerceAtMost(BrinkWearPeerProtocol.MAX_TIME_MS / 1000)?.times(1000)
                val elapsed = (change.listenedMs - maxOf(change.baseListenedMs, prior?.listenedMs ?: 0)).coerceAtLeast(0)
                val target = duration?.let { position.coerceAtMost(it) } ?: position
                progress.applyPaired(change.id, target, elapsed, complete, System.currentTimeMillis())
                BrinkPlaybackStore(context).acceptHandoff(change.id, if (complete) 0 else target)
                acknowledge(context, key, generation, change.sequence, change.listenedMs)
            }
            BrinkPeerProgress(change.id, change.replica, change.sequence, status, stamp(context, change.id, progress.snapshot()), BrinkWearRemoteMapping.episode(episode))
        }
        checkCurrent(); check(!BrinkStorage.restoring)
        BrinkPeerResponse.Sync(entries)
    }

    private data class Acknowledgement(val sequence: Long, val listenedMs: Long)
    private fun prepareLedger(context: Context, generation: String) {
        BrinkStorage.wearPeerRows(context, write = false) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS wear_peer_ledger (peer_key TEXT PRIMARY KEY NOT NULL, generation TEXT NOT NULL, sequence INTEGER NOT NULL, listened INTEGER NOT NULL)")
        }
        // Migrate the earlier bounded prototype in the same transaction. Keep every
        // acknowledgement as a small row: evicting an old replica could count its replay twice.
        val legacy = BrinkStorage.read(context, LEDGER) ?: return
        if (legacy == "{}") return
        val document = JSONObject(legacy)
        document.keys().forEach { key ->
            val row = document.getJSONObject(key)
            val sequence = row.getLong("sequence"); val listened = row.getLong("listened")
            require(BrinkWearPeerProtocol.digest(key) && sequence >= 0 && listened >= 0)
            if (prior(context, key, generation) == null) acknowledge(context, key, generation, sequence, listened)
        }
        BrinkStorage.write(context, LEDGER, "{}")
    }
    private fun prior(context: Context, key: String, generation: String): Acknowledgement? =
        BrinkStorage.wearPeerRows(context, write = false) { db ->
            db.rawQuery("SELECT sequence, listened FROM wear_peer_ledger WHERE peer_key = ? AND generation = ?", arrayOf(key, generation)).use { rows ->
                if (rows.moveToFirst()) Acknowledgement(rows.getLong(0), rows.getLong(1)) else null
            }
        }
    private fun acknowledge(context: Context, key: String, generation: String, sequence: Long, listened: Long) {
        BrinkStorage.wearPeerRows(context, write = true) { db ->
            db.execSQL("INSERT OR REPLACE INTO wear_peer_ledger(peer_key, generation, sequence, listened) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(key, generation, sequence, listened))
        }
    }
}
