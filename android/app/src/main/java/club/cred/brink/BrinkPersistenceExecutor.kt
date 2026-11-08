package club.cred.brink

import android.content.Context
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One process-wide queue orders UI mutations with service checkpoints. It outlives either owner. */
internal object BrinkPersistenceExecutor {
    val executor: ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, "BrinkPersistence") }

    fun <T> submit(action: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        executor.execute {
            try { result.complete(action()) }
            catch (failure: Throwable) { result.completeExceptionally(failure) }
        }
        return result
    }

    /** A barrier is submit { Unit }; never wait on its future from the main thread. */
    fun <T> mutate(context: Context, epoch: Long, action: () -> T): CompletableFuture<T?> = submit {
        BrinkStorage.transaction(context) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) null else action()
        }
    }
}
