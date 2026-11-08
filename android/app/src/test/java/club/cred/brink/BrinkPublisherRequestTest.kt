package club.cred.brink

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BrinkPublisherRequestTest {
    @Test fun cancellingAStalledShowRequestDisconnectsTheTransfer() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val connection = Connection()
        val request = launch {
            cancellablePublisherRequest { register ->
                register(connection)
                entered.complete(Unit)
                check(connection.disconnected.await(5, TimeUnit.SECONDS)) { "Transfer was not cancelled" }
            }
        }
        withTimeout(2000) { entered.await() }
        withTimeout(2000) { request.cancelAndJoin() }
        assertEquals(0, connection.disconnected.count.toInt())
    }

    @Test fun completedRequestReturnsItsValueAndReleasesItsConnection() = runBlocking {
        val connection = Connection()
        assertEquals("episodes", cancellablePublisherRequest { register -> register(connection); "episodes" })
        assertEquals(0, connection.disconnected.count.toInt())
    }

    private class Connection : HttpURLConnection(URL("https://example.invalid/feed")) {
        val disconnected = CountDownLatch(1)
        override fun disconnect() { disconnected.countDown() }
        override fun usingProxy() = false
        override fun connect() = Unit
    }
}
