package club.cred.brink

import android.content.Context
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Feed requests in flight at once during a refresh or an import. Both are bound by network latency (each feed is a
 * round trip, and tracking redirects add more), not CPU: one at a time, 500 followed shows took many minutes to
 * refresh. Low-RAM phones keep fewer feeds parsing at the same time.
 */
internal fun brinkFeedParallelism(context: Context, restoringBackup: Boolean = false): Int =
    brinkFeedParallelism(BrinkDeviceProfile.from(context), restoringBackup)

internal fun brinkFeedParallelism(device: BrinkDeviceProfile, restoringBackup: Boolean): Int = when {
    // A trimmed backup forces full feed reads, including parsing and storing back-catalogues.
    restoringBackup && device.constrained -> 1
    restoringBackup -> 2
    device.constrained -> 3
    else -> 6
}

/** Runs [block] for every item, at most [parallel] at a time, in the caller's dispatcher. */
internal suspend fun <T> forEachBounded(items: Iterable<T>, parallel: Int, block: suspend (T) -> Unit) = coroutineScope {
    require(parallel >= 1)
    val gate = Semaphore(parallel)
    for (item in items) {
        gate.acquire()
        launch { try { block(item) } finally { gate.release() } }
    }
}

/**
 * Maps every item with at most [parallel] running and hands each result to [consume] in input order, one at a
 * time. A slow item holds back only the consumption of later ones, not their work, up to twice [parallel] ahead.
 */
internal suspend fun <T, R> forEachOrderedBounded(items: Iterable<T>, parallel: Int, map: suspend (T) -> R,
    consume: suspend (R) -> Unit) = coroutineScope {
    require(parallel >= 1)
    val gate = Semaphore(parallel)
    val window = ArrayDeque<Deferred<R>>()
    for (item in items) {
        window.addLast(async { gate.withPermit { map(item) } })
        if (window.size >= parallel * 2) consume(window.removeFirst().await())
    }
    while (window.isNotEmpty()) consume(window.removeFirst().await())
}

/** What one feed in an imported subscription list came to. */
internal sealed interface BrinkFeedImport {
    data class Fetched(val showId: String) : BrinkFeedImport
    data object AlreadyFollowed : BrinkFeedImport
    data object Duplicate : BrinkFeedImport
    data object Unavailable : BrinkFeedImport
}

/** Shortest gap between two reloads of every show header while a burst of catalogue commits arrives. */
internal const val CATALOG_RELOAD_SPACING_MS = 1_000L
