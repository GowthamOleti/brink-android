package club.cred.brink

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One shared connection per process, shared by the visible UI, player and car host.
 * Playback commands are scoped to one socket and never enter the durable cursor exchange. */
internal object BrinkLiveChannel {
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).build() }
    private val generation = MutableStateFlow(0L)
    private var owners = 0
    private var job: Job? = null
    @Volatile private var events: Channel<Unit>? = null

    fun credentialsChanged() { generation.update { it + 1 } }
    fun edited() { events?.trySend(Unit) }

    suspend fun hold(context: Context, token: suspend () -> String?, exchange: suspend (Boolean) -> Boolean): Nothing =
        withContext(Dispatchers.Main.immediate) {
            val app = context.applicationContext
            if (++owners == 1) {
                job = CoroutineScope(Dispatchers.Main.immediate).launch {
                    generation.collectLatest {
                        val auth = withContext(Dispatchers.IO) { runCatching { token() }.getOrNull() } ?: return@collectLatest
                        network(app).distinctUntilChanged().collectLatest { route ->
                            if (route != null) listen(auth, exchange)
                        }
                    }
                }
            }
            try { awaitCancellation() }
            finally {
                if (--owners == 0) {
                    job?.cancel()
                    job = null
                }
            }
        }

    private fun network(context: Context) = callbackFlow<Network?> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(network.takeIf { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) })
            }
            override fun onLost(network: Network) { trySend(null) }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate()

    private suspend fun listen(auth: String, exchange: suspend (Boolean) -> Boolean) {
        val request = Request.Builder().url("wss://brink-sync.oletigowtham8803.workers.dev/v1/sync/live")
            .header("X-Brink-Remote", "1").header("Authorization", "Bearer $auth").build()
        consume(request, exchange)
    }

    internal suspend fun consume(request: Request, exchange: suspend (Boolean) -> Boolean) = coroutineScope {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val joined = AtomicBoolean()
        events = wake
        val worker = launch {
            var failures = 0
            for (event in wake) {
                delay(120) // collapse simultaneous queue, pause and completion callbacks
                wake.tryReceive()
                val retry = try { exchange(joined.getAndSet(false)) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { true }
                if (retry && failures < 4) {
                    delay(backoff(failures++))
                    wake.trySend(Unit)
                } else failures = 0
            }
        }
        try {
            var failures = 0
            while (isActive) {
                val end = CompletableDeferred<Int>()
                val started = System.nanoTime()
                val frames = Channel<String>(32)
                val socket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { wake.trySend(Unit) }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if ((text == "remote-v1" || text.startsWith("{")) && frames.trySend(text).isFailure) webSocket.cancel()
                        if (text == "joined") joined.set(true)
                        if (text == "changed" || text == "joined") wake.trySend(Unit)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        end.complete(code)
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        end.complete(response?.code ?: 0)
                    }
                })
                val remote = launch {
                    if (frames.receive() == "remote-v1") BrinkDevices.session(frames, request.header("Authorization")?.removePrefix("Bearer "), socket::send)
                }
                val code = try { end.await() } finally {
                    socket.cancel()
                    remote.cancelAndJoin()
                    frames.cancel()
                }
                if (code in setOf(401, 403, 404, 4000)) break
                if (System.nanoTime() - started > 60_000_000_000L) failures = 0
                delay(backoff(failures++))
            }
        } finally {
            if (events === wake) events = null
            worker.cancel()
            wake.close()
        }
    }

    internal fun backoff(attempt: Int): Long {
        val base = 1000L shl attempt.coerceIn(0, 8)
        return base + kotlin.random.Random.nextLong(base / 4)
    }
}
