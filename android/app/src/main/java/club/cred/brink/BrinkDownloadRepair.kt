package club.cred.brink

import android.content.Context
import android.os.SystemClock
import androidx.work.*
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class BrinkDownloadRepairStatus { Running, Completed, Cancelled, Invalidated, Failed }
internal data class BrinkDownloadRepairSource(val owner: String, val catalog: String)
internal data class BrinkDownloadRepairCounts(val repaired: Int = 0, val available: Int = 0, val missing: Int = 0,
    val unverified: Int = 0, val skipped: Int = 0) {
    operator fun plus(other: BrinkDownloadRepairCounts) = BrinkDownloadRepairCounts(
        Math.addExact(repaired, other.repaired), Math.addExact(available, other.available), Math.addExact(missing, other.missing),
        Math.addExact(unverified, other.unverified), Math.addExact(skipped, other.skipped))
}
internal data class BrinkDownloadRepairState(val id: String, val source: BrinkDownloadRepairSource,
    val status: BrinkDownloadRepairStatus = BrinkDownloadRepairStatus.Running, val offset: Int = 0, val total: Int = 0,
    val counts: BrinkDownloadRepairCounts = BrinkDownloadRepairCounts())

/** A small durable cursor, never a graph of episode bodies or an in-memory OS download inventory. */
internal object BrinkDownloadRepair {
    private const val ROOT = "collections-v1/download-repair/session"
    private const val NONCE = "repair.session"
    private const val WORK = "brink-download-repair"
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private fun device(context: Context) = context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE)
    private fun nonce(context: Context) = device(context).getString(NONCE, null)
    internal fun source(context: Context): BrinkDownloadRepairSource {
        val owner = requireNotNull(BrinkDownloadCopyStore.deviceOwner(context)) { "Download ownership is unavailable" }
        val root = JSONObject(requireNotNull(BrinkStorage.read(context, "catalog-v3/root")))
        return BrinkDownloadRepairSource(owner, root.getString("generation"))
    }
    internal fun encode(state: BrinkDownloadRepairState): JSONObject = JSONObject().put("version", 1).put("id", state.id)
        .put("owner", state.source.owner).put("catalog", state.source.catalog).put("status", state.status.name)
        .put("offset", state.offset).put("total", state.total).put("repaired", state.counts.repaired)
        .put("available", state.counts.available).put("missing", state.counts.missing).put("unverified", state.counts.unverified).put("skipped", state.counts.skipped)
    internal fun decode(json: JSONObject): BrinkDownloadRepairState {
        require(json.opt("version") is Number && json.getDouble("version") == 1.0)
        fun text(key: String) = (json.get(key) as? String)?.takeIf { it.length in 1..100 } ?: error("Invalid repair $key")
        fun count(key: String): Int = (json.get(key) as? Number)?.let { it.toInt().takeIf { n -> n >= 0 && n.toDouble() == it.toDouble() } }
            ?: error("Invalid repair count")
        val offset = count("offset"); val total = count("total"); require(offset <= total)
        return BrinkDownloadRepairState(text("id"), BrinkDownloadRepairSource(text("owner"), text("catalog")),
            BrinkDownloadRepairStatus.valueOf(text("status")), offset, total,
            BrinkDownloadRepairCounts(count("repaired"), count("available"), count("missing"), count("unverified"), count("skipped")))
    }
    private fun raw(context: Context): BrinkDownloadRepairState? = BrinkStorage.read(context, ROOT)?.let {
        require(it.length <= 4096); decode(JSONObject(it))
    }
    fun state(context: Context): BrinkDownloadRepairState? = raw(context)?.let {
        if (nonce(context) == it.id) it else it.copy(status = if (it.status == BrinkDownloadRepairStatus.Cancelled) it.status else BrinkDownloadRepairStatus.Invalidated)
    }
    private fun save(context: Context, state: BrinkDownloadRepairState) = BrinkStorage.write(context, ROOT, encode(state).toString())
    private fun current(context: Context, id: String, expected: BrinkDownloadRepairSource, epoch: Long): Boolean =
        id !in cancelled && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && nonce(context) == id && source(context) == expected

    fun start(context: Context): CompletableFuture<BrinkDownloadRepairState> {
        val app = context.applicationContext
        return BrinkPersistenceExecutor.submit {
            check(!BrinkStorage.restoring)
            BrinkDownloads(app) // Establish this installation's ownership before capturing a source.
            val expected = source(app)
            val previous = runCatching { state(app) }.getOrNull()
            val next = if (previous?.status == BrinkDownloadRepairStatus.Running && previous.source == expected) previous
                else BrinkDownloadRepairState(UUID.randomUUID().toString(), expected)
            check(device(app).commitChanges { putString(NONCE, next.id) })
            BrinkStorage.transaction(app) { check(!BrinkStorage.restoring && source(app) == expected); save(app, next) }
            WorkManager.getInstance(app).enqueueUniqueWork(WORK, if (previous?.id == next.id) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<BrinkDownloadRepairWorker>().setInputData(workDataOf("session" to next.id))
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build())
            next
        }
    }
    fun cancel(context: Context, id: String): CompletableFuture<Unit> {
        cancelled.add(id) // Revoke a currently applying batch before waiting behind its ordered write.
        val app = context.applicationContext
        return BrinkPersistenceExecutor.submit {
            try {
                if (nonce(app) == id) {
                    check(device(app).commitChanges { putString(NONCE, UUID.randomUUID().toString()) })
                    BrinkStorage.transaction(app) { raw(app)?.takeIf { it.id == id }?.let { save(app, it.copy(status = BrinkDownloadRepairStatus.Cancelled)) } }
                    WorkManager.getInstance(app).cancelUniqueWork(WORK)
                }
            } finally { cancelled.remove(id) }
        }
    }
    /** Native tombstone is outside SQL recovery, so a recovered session cannot resume old work. */
    fun invalidateForReplacement(context: Context) {
        check(device(context).commitChanges { putString(NONCE, UUID.randomUUID().toString()) })
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }
    internal fun commitBatch(context: Context, captured: BrinkDownloadRepairState, epoch: Long,
        nextOffset: Int, total: Int, checkActive: () -> Unit, apply: () -> BrinkDownloadRepairCounts): BrinkDownloadRepairState? = BrinkStorage.transaction(context) {
        checkActive()
        val latest = raw(context)
        if (!current(context, captured.id, captured.source, epoch) || latest != captured || latest.status != BrinkDownloadRepairStatus.Running) return@transaction null
        require(nextOffset >= captured.offset && nextOffset <= total)
        val delta = apply()
        val next = captured.copy(offset = nextOffset, total = total, counts = captured.counts + delta,
            status = if (nextOffset == total) BrinkDownloadRepairStatus.Completed else BrinkDownloadRepairStatus.Running)
        save(context, next)
        checkActive(); check(current(context, captured.id, captured.source, epoch)) { "Repair owner changed" }
        next
    }
    private fun finish(context: Context, id: String, status: BrinkDownloadRepairStatus) = BrinkStorage.transaction(context) {
        raw(context)?.takeIf { it.id == id && nonce(context) == id }?.let { save(context, it.copy(status = status)) }
    }
    suspend fun run(context: Context, id: String, onBatchQueued: () -> Unit = {}): ListenableWorker.Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val task = currentCoroutineContext()
        val epoch = BrinkStorage.restoreEpoch()
        val initial = state(app)?.takeIf { it.id == id && it.status == BrinkDownloadRepairStatus.Running }
            ?: return@withContext ListenableWorker.Result.success()
        fun active() = task.isActive && runCatching { current(app, id, initial.source, epoch) }.getOrDefault(false)
        try {
            task.ensureActive()
            if (!active()) { finish(app, id, BrinkDownloadRepairStatus.Invalidated); return@withContext ListenableWorker.Result.success() }
            val downloads = BrinkDownloads(app)
            BrinkDownloadRepairInventory.loadOrBuild(app, id, initial.source.owner, initial.source.catalog, ::active).use { inventory ->
                val deadline = SystemClock.elapsedRealtime() + 20_000
                while (active()) {
                    task.ensureActive()
                    val captured = state(app)?.takeIf { it.id == id && it.status == BrinkDownloadRepairStatus.Running }
                        ?: return@withContext ListenableWorker.Result.success()
                    val page = BrinkCatalogStore.previewPage(app, captured.offset, 32)
                    val ownership = downloads.repairOwnership(page.episodes.map { it.id })
                    val paths = page.episodes.flatMap { episode -> BrinkDownloadCopyStore.expectedFiles(app, episode.id).map { it.absolutePath } }
                    val inventoryRows = paths.chunked(BrinkDownloadRepairInventory.CHUNK_SIZE).flatMap { inventory.lookup(it).entries }
                        .associate { it.key to it.value }
                    val fresh = (inventoryRows.values.map { it.id } + ownership.values.filterNotNull().filter { it > 0 }).distinct()
                        .chunked(32).flatMap { BrinkDownloadRepairInventory.queryFresh(app, it).entries }.associate { it.key to it.value }
                    val write = BrinkPersistenceExecutor.submit {
                        commitBatch(app, captured, epoch, page.nextOffset, page.total, { task.ensureActive() }) {
                            downloads.repairBatch(page.episodes, ownership, inventoryRows, fresh, initial.source.owner, epoch) {
                                task.ensureActive(); check(active()) { "Repair invalidated" }
                            }
                        }
                    }
                    onBatchQueued()
                    val result = write.get()
                    if (result == null) { finish(app, id, BrinkDownloadRepairStatus.Invalidated); return@withContext ListenableWorker.Result.success() }
                    if (result.status == BrinkDownloadRepairStatus.Completed) return@withContext ListenableWorker.Result.success()
                    if (SystemClock.elapsedRealtime() >= deadline) return@withContext ListenableWorker.Result.retry()
                    kotlinx.coroutines.yield()
                }
                task.ensureActive()
                finish(app, id, BrinkDownloadRepairStatus.Invalidated)
                ListenableWorker.Result.success()
            }
        } catch (cancelled: CancellationException) {
            if (!task.isActive) throw cancelled
            // Inventory cancellation can mean a source/nonce revocation, rather than an OS stop.
            finish(app, id, if (id in this@BrinkDownloadRepair.cancelled) BrinkDownloadRepairStatus.Cancelled else BrinkDownloadRepairStatus.Invalidated)
            ListenableWorker.Result.success()
        }
        catch (failure: Exception) {
            task.ensureActive()
            val cause = (failure as? java.util.concurrent.ExecutionException)?.cause
            if (cause is CancellationException) throw cause
            if (runCatching { source(app) != initial.source || BrinkStorage.restoring }.getOrDefault(true)) finish(app, id, BrinkDownloadRepairStatus.Invalidated)
            else finish(app, id, BrinkDownloadRepairStatus.Failed)
            ListenableWorker.Result.failure()
        }
    }
}
class BrinkDownloadRepairWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val session = inputData.getString("session") ?: return Result.failure()
        return BrinkDownloadRepair.run(applicationContext, session)
    }
}
