package club.cred.brink

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class BrinkLiveChannelTest {
    @Test fun subscriptionCatchesUpAndCoalescesSignalsWithoutPolling() = runBlocking {
        val sockets = Channel<WebSocket>(Channel.UNLIMITED)
        val received = Channel<Boolean>(Channel.UNLIMITED)
        MockWebServer().use { server ->
            repeat(2) {
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sockets.trySend(webSocket)
                    }
                }))
            }
            val request = Request.Builder().url(server.url("/v1/sync/live")).build()
            val owner = launch { BrinkLiveChannel.consume(request) { received.send(it); false } }
            try {
                withTimeout(10_000) {
                    val first = sockets.receive()
                    assertFalse(received.receive())
                    first.send("ignored")
                    delay(300)
                    assertTrue(received.tryReceive().isFailure)
                    first.send("changed")
                    first.send("joined")
                    first.send("changed")
                    assertTrue(received.receive())
                    delay(250)
                    assertTrue(received.tryReceive().isFailure)
                    first.close(1001, "reconnect")
                    sockets.receive()
                    assertFalse(received.receive())
                    assertEquals(2, server.requestCount)
                }
            } finally { owner.cancelAndJoin() }
        }
    }

    @Test fun retriesBackOffWithBoundedJitter() {
        for (n in 0..20) {
            val floor = 1000L shl n.coerceAtMost(8)
            assertTrue(BrinkLiveChannel.backoff(n) in floor until floor + floor / 4)
        }
    }
}
