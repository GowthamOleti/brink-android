package club.cred.brink

import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference

/** Cancellation closes the actual socket, including when a publisher is stalled in a blocking read. */
internal suspend fun <T> cancellablePublisherRequest(block: (register: (HttpURLConnection) -> Unit) -> T): T = coroutineScope {
    val connection = AtomicReference<HttpURLConnection?>()
    val requestContext = currentCoroutineContext()
    val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() }
        finally { runCatching { connection.get()?.disconnect() } }
    }
    try {
        withContext(Dispatchers.IO) {
            block { next ->
                connection.set(next)
                if (!requestContext.isActive) {
                    next.disconnect()
                    requestContext.ensureActive()
                }
            }
        }
    } finally { cancellation.cancel() }
}
