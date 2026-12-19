@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.Image
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.Closeable
import java.net.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

internal interface BrinkRoom : Closeable {
    val invitation: String
    fun update(state: String)
}

internal fun brinkRoomEligible(feed: String, episode: Episode): Boolean {
    fun public(url: String): Boolean {
        if (!BrinkLinkedPrivacy.canShareFeed(url)) return false
        val uri = URI(url.trim())
        val host = uri.host.lowercase().trimEnd('.')
        return uri.fragment == null && '.' in host && !host.endsWith(".local") && !host.endsWith(".localhost") &&
            !host.endsWith(".internal") && host.last().isLetter() && ':' !in host
    }
    return episode.showId != "local-files" && public(feed) && (episode.feedUrl.isBlank() || public(episode.feedUrl)) &&
        episode.audio.startsWith("https://") && public(episode.audio) && BrinkLinkedPrivacy.canShareMedia(episode.audio) &&
        !BrinkYouTubeFeedUrl.isWatch(episode) && !BrinkPublisherVideo.isHls(episode.audio, episode.mimeType)
}

private class RoomError(val label: Int) : Exception()

@Suppress("DEPRECATION")
private fun wifiAddress(app: Context): Inet4Address {
    if (!BrinkLocalNetworkPermission.allowed(app)) throw RoomError(R.string.brink_room_permission)
    val cm = app.getSystemService(ConnectivityManager::class.java)
    // Android may route internet traffic over a VPN or cellular while Wi-Fi is connected.
    val networks = listOfNotNull(cm.activeNetwork) + cm.allNetworks
    for (network in networks.distinct()) {
        val caps = cm.getNetworkCapabilities(network) ?: continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
        cm.getLinkProperties(network)?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress }?.let { return it }
    }
    throw RoomError(R.string.brink_room_no_wifi)
}

internal class BrinkLocalRoom(address: Inet4Address, private val page: ByteArray) : BrinkRoom {
    private val path = "/${UUID.randomUUID()}/"
    private val server = ServerSocket(0, 8, address)
    override val invitation = "http://${address.hostAddress}:${server.localPort}$path"
    @Volatile private var snapshot: Pair<Long, String>? = null
    override fun update(state: String) { snapshot = System.nanoTime() to state }
    override fun close() { snapshot = null; server.close() }

    init {
        thread(isDaemon = true, name = "Brink listening room") {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: java.io.IOException) { break }
                try { client.use { serve(it) } } catch (_: java.io.IOException) { /* guest left */ }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 1200
        val input = socket.getInputStream().buffered()
        val header = StringBuilder()
        val deadline = System.nanoTime() + 1_500_000_000L
        while (!header.endsWith("\r\n\r\n")) {
            if (header.length >= 8192 || System.nanoTime() > deadline) return
            val b = input.read()
            if (b < 0) return
            header.append(b.toChar())
        }
        val request = header.toString().substringBefore("\r\n").split(' ')
        val route = request.getOrNull(1).takeIf { request.first() == "GET" }
        val last = snapshot
        val age = last?.let { TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - it.first) }
        val body = when {
            last == null || age == null || age > 10000 -> null
            route == path -> page
            route == path + "state" -> JSONObject(last.second).put("age", age).toString().toByteArray()
            else -> null
        }
        val code = if (body == null) "404 Not Found" else "200 OK"
        val type = if (route == path) "text/html; charset=utf-8" else "application/json"
        socket.getOutputStream().apply {
            write(("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body?.size ?: 0}\r\n" +
                "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
                "X-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\n\r\n").toByteArray())
            if (body != null) write(body)
        }
    }
}

private class BrinkRemoteRoom(origin: String) : BrinkRoom {
    private val base = URI(origin.trim().trimEnd('/')).also {
        require(it.scheme == "https" && it.host != null && it.userInfo == null && it.path.isEmpty() &&
            it.query == null && it.fragment == null)
    }.toString()
    private fun send(method: String, url: String, key: String? = null, body: String? = null): String {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.requestMethod = method
            if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            check(connection.responseCode in 200..299)
            if (method != "POST") return ""
            return connection.inputStream.bufferedReader().use { reader ->
                buildString { while (length < 512) { val c = reader.read(); if (c < 0) break; append(c.toChar()) } }
            }
        } finally { connection.disconnect() }
    }
    private val room = JSONObject(send("POST", "$base/rooms", body = "{}"))
    private fun token(name: String) = room.getString(name).also { require(it.matches(Regex("[0-9a-f]{48}"))) }
    private val secret = token("secret")
    override val invitation = "$base/${token("id")}/"
    override fun update(state: String) { send("PUT", invitation + "state", secret, state) }
    override fun close() { send("DELETE", invitation, secret) }
}

internal sealed interface RoomStatus {
    data object Idle : RoomStatus
    data object Starting : RoomStatus
    data class Ready(val link: String) : RoomStatus
    data class Failed(val label: Int) : RoomStatus
}

internal class BrinkRoomHost(private val scope: CoroutineScope) {
    var status by mutableStateOf<RoomStatus>(RoomStatus.Idle)
        private set
    private var task: Job? = null

    fun stop() {
        task?.cancel()
        task = null
        status = RoomStatus.Idle
    }

    fun start(local: Boolean, open: () -> BrinkRoom, snapshot: () -> String?) {
        if (status == RoomStatus.Starting || status is RoomStatus.Ready) return
        status = RoomStatus.Starting
        task = scope.launch {
            var room: BrinkRoom? = null
            try {
                var lastPayload = ""
                var lastSentAt = 0L
                withTimeout(12000) {
                    withContext(Dispatchers.IO) { room = open() }
                    val host = checkNotNull(room)
                    val first = snapshot() ?: throw RoomError(R.string.brink_room_changed)
                    withContext(Dispatchers.IO) { host.update(first) }
                    lastPayload = first
                    lastSentAt = android.os.SystemClock.elapsedRealtime()
                    status = RoomStatus.Ready(host.invitation)
                }
                while (isActive) {
                    delay(900)
                    val payload = snapshot() ?: throw RoomError(R.string.brink_room_changed)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (!local && payload == lastPayload && now - lastSentAt < 5_000L) continue
                    withContext(Dispatchers.IO) { room?.update(payload) }
                    lastPayload = payload
                    lastSentAt = android.os.SystemClock.elapsedRealtime()
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                ensureActive()
                status = RoomStatus.Failed(when {
                    e is RoomError -> e.label
                    !local -> R.string.brink_room_error
                    e is SecurityException -> R.string.brink_room_permission
                    else -> R.string.brink_room_bind
                })
                android.util.Log.w("BrinkTogether", "Session failed (${e.javaClass.simpleName})")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { room?.close() } }
            }
        }
    }
}

internal class RoomControls(val host: BrinkRoomHost, val start: (String) -> Unit)

@Composable
internal fun rememberBrinkRoom(episode: Episode, state: BrinkState, model: BrinkViewModel): RoomControls {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val host = remember(episode.id) { BrinkRoomHost(scope) }
    val feed = state.shows.firstOrNull { it.id == episode.showId }?.feedUrl?.ifBlank { null } ?: episode.feedUrl
    DisposableEffect(host, episode.audio, feed) { onDispose { host.stop() } }
    return RoomControls(host) { relay ->
        host.start(relay.isBlank(), open = {
            if (!brinkRoomEligible(feed, episode) || BrinkFeedCredentials.has(app, feed) ||
                (episode.feedUrl.isNotBlank() && BrinkFeedCredentials.has(app, episode.feedUrl)) ||
                BrinkFeedCredentials.authorization(app, episode.audio) != null) throw RoomError(R.string.brink_room_private)
            if (relay.isBlank()) BrinkLocalRoom(wifiAddress(app), app.assets.open("listen-together.html").use { it.readBytes() })
            else BrinkRemoteRoom(relay)
        }, snapshot = {
            val player = model.state.value
            if (player.current?.id != episode.id) null else JSONObject()
                .put("title", episode.title.take(256)).put("url", episode.audio)
                .put("paused", !player.playing || player.buffering || !player.connected)
                .put("audioTime", model.playbackPosition.value.coerceAtLeast(0) / 1000.0)
                .put("playbackRate", player.speed.toDouble()).toString()
        })
    }
}

@Composable
internal fun BrinkTogetherPage(episode: Episode, state: BrinkState, model: BrinkViewModel, controls: RoomControls) {
    val (allowed, request) = rememberBrinkLocalNetworkAccess()
    var relay by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf(false) }
    val host = controls.host
    val status = host.status
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            BrinkListeningEpisode(episode)
        }
        when {
            status is RoomStatus.Ready -> {
                Text(stringResource(if (status.link.startsWith("http://")) R.string.brink_room_ready else R.string.brink_room_online),
                    style = MaterialTheme.typography.titleMediumEmphasized)
                val qr by produceState<android.graphics.Bitmap?>(null, status.link) {
                    value = withContext(Dispatchers.Default) { runCatching { BrinkQrCodes.bitmap(status.link, 384) }.getOrNull() }
                }
                qr?.let {
                    Surface(Modifier.align(Alignment.CenterHorizontally), shape = MaterialTheme.shapes.extraLarge,
                        color = androidx.compose.ui.graphics.Color.White) {
                        Image(it.asImageBitmap(), stringResource(R.string.brink_ui2_qr_code_for, episode.title),
                            Modifier.padding(BrinkSpacing.space150).size(176.dp))
                    }
                }
                Button({ model.inviteTogether(status.link) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shapes = ButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.Share, null)
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_room_invite))
                }
                BrinkConnectedRow(3) { index, segment ->
                    FilledTonalButton(onClick = {
                        if (index == 1) model.togglePlayback()
                        else model.seek((model.playbackPosition.value + (index - 1) * 15000L).coerceAtLeast(0))
                    }, modifier = segment.modifier.heightIn(min = 52.dp),
                        colors = if (index == 1) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                        interactionSource = segment.source, shapes = segment.buttonShapes) {
                        Text(when (index) {
                            0 -> "−15 s"
                            2 -> "+15 s"
                            else -> stringResource(if (state.playing) R.string.brink_room_pause else R.string.brink_ui_play_436e61)
                        })
                    }
                }
                TextButton(host::stop, modifier = Modifier.align(Alignment.CenterHorizontally), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_room_end)) }
            }
            status == RoomStatus.Starting -> {
                Text(stringResource(R.string.brink_room_starting))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(host::stop) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
            }
            state.current?.id != episode.id -> {
                Button({ model.play(episode) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_play_episode_b717b4)) }
            }
            else -> {
                BrinkPlayerSettingsSegments(listOf(stringResource(R.string.brink_room_wifi), stringResource(R.string.brink_room_internet)),
                    if (remote) 1 else 0, { true }, { remote = it == 1 }, Modifier.fillMaxWidth())
                if (remote) OutlinedTextField(relay, { relay = it.take(256) }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = brinkInputShape(), label = { Text(stringResource(R.string.brink_room_relay)) })
                val permission = !remote && !allowed
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(stringResource(if (remote) R.string.brink_room_trust else R.string.brink_room_local),
                        style = MaterialTheme.typography.titleSmallEmphasized)
                    Text(stringResource(R.string.brink_room_notice), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (status is RoomStatus.Failed) Text(stringResource(status.label), style = MaterialTheme.typography.titleSmallEmphasized)
                Button({ if (permission) request() else controls.start(if (remote) relay.trim() else "") },
                    enabled = !remote || relay.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(if (remote) BrinkSymbols.Language else BrinkSymbols.Wifi, null)
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(when {
                        permission -> R.string.brink_room_permission
                        status is RoomStatus.Failed -> R.string.brink_ui_retry_942087
                        !remote -> R.string.brink_room_start
                        else -> R.string.brink_room_remote
                    }))
                }
            }
        }
    }
}
