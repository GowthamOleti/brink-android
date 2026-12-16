package club.cred.brink

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal data class BrinkAutoQueueRunPlan(
    val epoch: Long, val generation: String, val rulesRevision: Long, val showIds: List<String>,
) {
    init { require(showIds.size <= 4 && showIds.distinct().size == showIds.size) }
}
internal data class BrinkAutoQueueRunResult(val attempted: Int = 0, val committed: Int = 0,
    val failed: Int = 0, val missing: Int = 0, val stale: Boolean = false)

/** Inject publisher IO and transaction boundaries, not playback or a notification-permission gate. */
internal class BrinkAutoQueueFeedRunner(private val host: Host) {
    interface Host {
        suspend fun plan(): BrinkAutoQueueRunPlan?
        suspend fun isCurrent(plan: BrinkAutoQueueRunPlan, showId: String): Boolean
        suspend fun loadShow(showId: String): Show?
        suspend fun refresh(show: Show): Show
        suspend fun commit(plan: BrinkAutoQueueRunPlan, fetched: Show): Boolean
    }
    suspend fun run(): BrinkAutoQueueRunResult {
        val plan = host.plan() ?: return BrinkAutoQueueRunResult()
        var attempted = 0; var committed = 0; var failed = 0; var missing = 0
        for (showId in plan.showIds) {
            currentCoroutineContext().ensureActive()
            if (!host.isCurrent(plan, showId)) return BrinkAutoQueueRunResult(attempted, committed, failed, missing, stale = true)
            try {
                val before = host.loadShow(showId)
                if (before == null) { missing++; continue }
                if (!host.isCurrent(plan, showId)) return BrinkAutoQueueRunResult(attempted, committed, failed, missing, stale = true)
                attempted++
                val fetched = host.refresh(before)
                currentCoroutineContext().ensureActive()
                if (fetched.id != showId) error("Publisher result belongs to a different podcast")
                if (!host.isCurrent(plan, showId) || !host.commit(plan, fetched))
                    return BrinkAutoQueueRunResult(attempted, committed, failed, missing, stale = true)
                committed++
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed++ } // One unavailable publisher must not starve other shows.
        }
        return BrinkAutoQueueRunResult(attempted, committed, failed, missing)
    }
}

internal object BrinkAutoQueueWorkPolicy {
    fun select(activeIds: Collection<String>, cursor: Int): Pair<List<String>, Int> {
        val ordered = activeIds.distinct().sorted()
        if (ordered.isEmpty()) return emptyList<String>() to 0
        val start = cursor.mod(ordered.size)
        val selected = List(minOf(4, ordered.size)) { ordered[(start + it) % ordered.size] }
        return selected to (start + selected.size) % ordered.size
    }
}

/** Metadata discovery only. The active service or paused cold restore owns mailbox draining. */
internal object BrinkAutoQueueAutomation {
    private const val PERIODIC = "brink-auto-queue-periodic"
    private const val IMMEDIATE = "brink-auto-queue-immediate"
    private const val SCHEDULER_FAMILY = "brink-auto-queue-scheduler"
    private val scheduling = AtomicBoolean(false)
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var restoreListener: (() -> Unit)? = null
    private var lastRequestedAt = Long.MIN_VALUE // Accessed only on the persistence worker.
    private fun scheduler(context: Context) = BrinkStorage.preferences(context, SCHEDULER_FAMILY)
    private fun followed(context: Context) = BrinkStorage.preferences(context, "brink-native")
        .getStringSet("followed", emptySet()).orEmpty()

    /** Called on the ordered startup worker, never from composition. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (listener != null) return
        listener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (preferences === BrinkStorage.preferences(app, BrinkAutoQueueStore.RULES_FAMILY) || key == "followed" || key == null)
                requestRun(app)
        }.also {
            BrinkStorage.preferences(app, BrinkAutoQueueStore.RULES_FAMILY).registerOnSharedPreferenceChangeListener(it)
            BrinkStorage.preferences(app, "brink-native").registerOnSharedPreferenceChangeListener(it)
        }
        restoreListener = { requestRun(app) }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        reconcile(app, immediate = false)
    }

    fun requestRun(context: Context) {
        if (!scheduling.compareAndSet(false, true)) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            try { reconcile(app, immediate = true) }
            catch (_: Exception) { android.util.Log.w("BrinkAutoQueue", "Automatic queue scheduling could not be updated") }
            finally { scheduling.set(false) }
        }
    }

    private fun reconcile(context: Context, immediate: Boolean) {
        if (BrinkStorage.restoring) return
        val epoch = BrinkStorage.restoreEpoch()
        val followed = followed(context)
        if (!BrinkAutoQueueStore.reconcileFollowed(context, followed, epoch)) return
        val state = BrinkAutoQueueStore.state(context)
        val active = state.modes.any { (id, mode) -> id in followed && mode != BrinkAutoQueueMode.Off }
        val work = WorkManager.getInstance(context)
        if (!active) {
            work.cancelUniqueWork(PERIODIC); work.cancelUniqueWork(IMMEDIATE)
            return
        }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BrinkAutoQueueWorker>(1, TimeUnit.HOURS).setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build())
        if (immediate) {
            val now = SystemClock.elapsedRealtime()
            val wait = if (lastRequestedAt == Long.MIN_VALUE) 0 else (60_000 - (now - lastRequestedAt)).coerceAtLeast(0)
            if (wait == 0L) lastRequestedAt = now
            work.enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<BrinkAutoQueueWorker>().setConstraints(constraints)
                    .setInitialDelay(wait, TimeUnit.MILLISECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build())
        }
    }

    /** [onlyShow]: the show page's "Check for new episodes" checks that one show and leaves the rotation as it was. */
    suspend fun run(context: Context,
        refreshPublisher: suspend (BrinkRepository, Show) -> Show = { repository, show -> repository.refreshSavedShow(show.id) },
        onlyShow: String? = null,
    ): BrinkAutoQueueRunResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val repository = BrinkRepository(app)
        BrinkAutoQueueFeedRunner(object : BrinkAutoQueueFeedRunner.Host {
            override suspend fun plan(): BrinkAutoQueueRunPlan? = ordered {
                if (BrinkStorage.restoring) return@ordered null
                val epoch = BrinkStorage.restoreEpoch()
                val followed = followed(app)
                if (!BrinkAutoQueueStore.reconcileFollowed(app, followed, epoch)) return@ordered null
                val state = BrinkAutoQueueStore.state(app)
                val active = state.modes.filter { (id, mode) -> id in followed && mode != BrinkAutoQueueMode.Off }.keys
                val selected = if (onlyShow != null) listOf(onlyShow).filter { it in active } else {
                    val (rotation, next) = BrinkAutoQueueWorkPolicy.select(active, scheduler(app).getInt("cursor", 0))
                    check(scheduler(app).commitChanges { putInt("cursor", next) })
                    rotation
                }
                if (selected.isEmpty()) null else BrinkAutoQueueRunPlan(epoch, state.generation, state.rulesRevision, selected)
            }
            override suspend fun isCurrent(plan: BrinkAutoQueueRunPlan, showId: String): Boolean = ordered { current(app, plan, showId) }
            override suspend fun loadShow(showId: String): Show? = ordered {
                if (!BrinkCatalogStore.containsShow(app, showId)) return@ordered null
                val header = BrinkCatalogStore.header(app, showId)
                // One preview page permits existing conditional requests for small feeds. Large
                // catalogues safely refetch their bounded publisher stream rather than loading
                // every saved preview solely to satisfy the old fingerprint validator contract.
                val previews = BrinkCatalogStore.showPreviewPage(app, showId, 0, 128).episodes
                BrinkCatalogCodec.show(header, previews)
            }
            // The default adapter indexes every saved identity while retaining only one
            // preview page; callers may inject publisher transport for isolated tests.
            override suspend fun refresh(show: Show): Show = refreshPublisher(repository, show)
            override suspend fun commit(plan: BrinkAutoQueueRunPlan, fetched: Show): Boolean {
                val task = currentCoroutineContext()
                return try { ordered {
                    BrinkStorage.transaction(app) {
                        if (!current(app, plan, fetched.id)) return@transaction false
                        BrinkCatalogStore.addReleases(app, fetched)
                        val available = fetched.episodes.mapTo(HashSet()) { it.id }
                        val eligibility = BrinkAutoQueueEligibility(followed(app), emptySet(), emptySet(), available)
                        // A null result after catalogue writes must roll back that transaction.
                        BrinkAutoQueueStore.baselineAndEnqueue(app, fetched.id, fetched.episodes, eligibility,
                            plan.epoch, plan.generation, plan.rulesRevision) ?: throw InvalidatedRun()
                        if (BrinkStorage.restoring || plan.epoch != BrinkStorage.restoreEpoch()) throw InvalidatedRun()
                        task.ensureActive()
                        true
                    }
                }
                } catch (_: InvalidatedRun) { false }
            }
        }).run()
    }

    private fun current(context: Context, plan: BrinkAutoQueueRunPlan, showId: String): Boolean {
        if (BrinkStorage.restoring || plan.epoch != BrinkStorage.restoreEpoch()) return false
        val state = BrinkAutoQueueStore.state(context)
        return state.generation == plan.generation && state.rulesRevision == plan.rulesRevision &&
            state.modes[showId]?.let { it != BrinkAutoQueueMode.Off } == true && showId in followed(context)
    }
    private class InvalidatedRun : IllegalStateException()
    private suspend fun <T> ordered(action: () -> T): T {
        val task = currentCoroutineContext()
        return BrinkPersistenceExecutor.submit { task.ensureActive(); action() }.awaitAutoQueue()
    }
    private suspend fun <T> CompletableFuture<T>.awaitAutoQueue(): T = suspendCancellableCoroutine { continuation ->
        whenComplete { value, failure -> continuation.resumeWith(if (failure == null) Result.success(value) else Result.failure(failure)) }
    }
}

class BrinkAutoQueueWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): ListenableWorker.Result = try {
        if (!BrinkRefreshPolicy.backgroundAllowed(applicationContext)) return ListenableWorker.Result.success()
        val result = BrinkAutoQueueAutomation.run(applicationContext)
        if ((result.stale || result.failed > 0 && result.committed == 0) && runAttemptCount < 3) ListenableWorker.Result.retry()
        else ListenableWorker.Result.success()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) {
        android.util.Log.w("BrinkAutoQueue", "Automatic queue maintenance did not complete")
        if (runAttemptCount < 3) ListenableWorker.Result.retry() else ListenableWorker.Result.failure()
    }
}
