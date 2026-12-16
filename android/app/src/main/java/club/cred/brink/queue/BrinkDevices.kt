package club.cred.brink

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import androidx.media3.common.Player
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal data class BrinkPeer(
    val id: String, val name: String, val title: String, val active: Boolean, val running: Boolean,
    val position: Long, val duration: Long, val speed: Double, val sampled: Long, val rev: Long, val sleeping: Boolean = false,
) {
    fun positionAt(now: Long): Long {
        val elapsed = if (running) (now - sampled).coerceAtLeast(0) else 0
        return (position + (elapsed * speed).toLong()).coerceAtMost(duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

    fun status(now: Long = SystemClock.elapsedRealtime()): String {
        if (sleeping) return "Standby"
        if (title.isEmpty()) return if (active) "Local playback" else "Ready"
        val seconds = positionAt(now) / 1000
        return (if (running) "Playing" else if (active) "Loading" else "Paused") +
            " · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}

/** Project time only in a visible row. No transport, player or catalog reads on a tick. */
@Composable
internal fun BrinkPeer.displayTime(): Long {
    val clock = remember(this) {
        flow {
            do {
                val time = SystemClock.elapsedRealtime()
                emit(time)
                if (!running || (duration > 0 && positionAt(time) >= duration)) break
                delay(1000)
            } while (true)
        }
    }
    val now by clock.collectAsStateWithLifecycle(SystemClock.elapsedRealtime())
    return now
}

internal data class BrinkDeviceAction(val label: String, val action: String, val from: String, val rev: Long, val to: String = "")
internal data class BrinkDevicesState(val self: String = "", val peers: List<BrinkPeer> = emptyList(), val message: String = "") {
    fun actions(peer: BrinkPeer): List<BrinkDeviceAction> = buildList {
        if (peer.sleeping) {
            add(BrinkDeviceAction("Wake device", "wake", peer.id, peer.rev, peer.id))
            return@buildList
        }
        if (peer.title.isBlank()) return@buildList
        fun button(label: String, action: String, to: String = "") {
            add(BrinkDeviceAction(label, action, peer.id, peer.rev, to))
        }
        val canMove = peers.none { it.active && it.id != peer.id }
        button("−15s", "back")
        if (peer.active) button("Pause", "pause") else if (canMove) button("Play", "move", peer.id)
        button("+30s", "forward")
        if (canMove) peers.filter { it.id != peer.id }.sortedByDescending { it.id == self }.forEach {
            if (it.sleeping) button("Wake and play on ${it.name}", "wake", it.id)
            else button(if (it.id == self) "Play here" else "Play on ${it.name}", "move", it.id)
        }
    }
}

// Registration, player access and the connection generation all live on Main.
// Destinations resolve only existing library IDs. A network frame can never specify a URL.
internal object BrinkDevices {
    private val mutable = MutableStateFlow(BrinkDevicesState())
    val state = mutable.asStateFlow()
    private var connection: Connection? = null
    private var endpoint: Endpoint? = null
    private class Endpoint(
        val player: Player, val name: String, val describe: suspend (String) -> Pair<String, String>?,
        val resolve: suspend (String) -> String?, val start: suspend (String, Long) -> Boolean,
    )
    private data class Ready(val transaction: String, val local: String, val deadline: Long)
    private class Connection(val scope: CoroutineScope, val auth: String?, val send: (String) -> Boolean) {
        var registration: Job? = null
        var revision = 0L
        var ready: Ready? = null
        var update: Job? = null
        var timeout: Job? = null
    }
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) publish()
        }
    }

    fun attach(player: Player, name: String, describe: suspend (String) -> Pair<String, String>?,
               resolve: suspend (String) -> String?, start: suspend (String, Long) -> Boolean) {
        endpoint?.player?.removeListener(listener)
        endpoint = Endpoint(player, name, describe, resolve, start)
        player.addListener(listener)
        publish()
    }

    fun detach(player: Player) {
        if (endpoint?.player !== player) return
        player.removeListener(listener)
        endpoint = null
        connection?.update?.cancel()
        // End this alias when a service is destroyed while a screen still holds the channel.
        if (connection != null) BrinkLiveChannel.credentialsChanged()
    }

    private fun publish() {
        val c = connection ?: return
        val e = endpoint ?: return
        val rev = ++c.revision
        c.update?.cancel()
        c.update = c.scope.launch {
            delay(75)
            val p = e.player
            val id = p.currentMediaItem?.mediaId
            val info = try { id?.let { e.describe(it) } } catch (_: Exception) { null }
            if (!isActive || connection !== c || endpoint !== e || rev != c.revision || id != p.currentMediaItem?.mediaId) return@launch
            val active = p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playerError == null
            c.send(JSONObject().put("type", "state").put("rev", rev).put("name", e.name.take(40))
                .put("title", info?.second?.take(96)).put("key", info?.first.orEmpty())
                .put("position", p.currentPosition.coerceIn(0, 31536000000L)).put("duration", p.duration.coerceIn(0, 31536000000L))
                .put("running", p.isPlaying).put("active", active).put("speed", p.playbackParameters.speed.toDouble()).toString())
        }
    }

    fun refreshRegistration() {
        val c = connection ?: return
        val auth = c.auth ?: return
        c.registration?.cancel()
        c.registration = c.scope.launch {
            val frame = try { BrinkWake.registration(auth) } catch (_: Exception) { null }
            if (isActive && connection === c && frame != null) c.send(frame)
        }
    }

    suspend fun acknowledgeWake(nonce: String, deadline: Long) {
        state.first { devices -> devices.peers.any { it.id == devices.self && it.rev == connection?.revision } }
        if (SystemClock.elapsedRealtime() <= deadline)
            connection?.send?.invoke(JSONObject().put("type", "awake").put("nonce", nonce).toString())
    }

    fun control(action: BrinkDeviceAction) {
        val c = connection ?: return
        val devices = state.value
        val peer = devices.peers.find { it.id == action.from } ?: return
        if (action !in devices.actions(peer) || c.timeout?.isActive == true) return
        val wake = action.action == "wake"
        if (action.action == "move" || wake) {
            mutable.value = devices.copy(message = if (wake) "Waking device…" else "Connecting…")
            c.timeout = c.scope.launch {
                delay(if (wake) 34000 else 16000)
                mutable.value = state.value.copy(message = "No confirmation. Check both players.")
            }
        }
        c.send(JSONObject().put("type", if (wake) "wake" else "control")
            .put("from", if (peer.sleeping) "" else action.from).put("to", action.to)
            .put("rev", action.rev).put("action", action.action).toString())
    }

    suspend fun session(frames: kotlinx.coroutines.channels.ReceiveChannel<String>, auth: String? = null, send: (String) -> Boolean) =
        withContext(Dispatchers.Main.immediate) {
            val c = Connection(this, auth, send)
            connection = c
            try {
                publish()
                for (text in frames) {
                    try { receive(c, JSONObject(text)) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { /* Invalid messages cannot start playback. */ }
                }
            } finally {
                if (connection === c) {
                    connection = null
                    mutable.value = BrinkDevicesState()
                }
            }
        }

    private suspend fun receive(c: Connection, frame: JSONObject) {
        val type = frame.getString("type")
        if (type == "devices") {
            val list = frame.getJSONArray("peers")
            val now = SystemClock.elapsedRealtime()
            val peers = List(list.length().coerceAtMost(24)) { index ->
                val row = list.getJSONObject(index)
                BrinkPeer(row.getString("id"), row.getString("name"), row.getString("title"),
                    row.getBoolean("active"), row.getBoolean("running"), row.getLong("position"),
                    row.getLong("duration"), row.getDouble("speed"), now - (frame.getLong("now") - row.getLong("at")).coerceAtLeast(0),
                    row.getLong("rev"))
            }.sortedByDescending { it.active }
            val sleeping = frame.optJSONArray("sleeping")
            val waiting = if (sleeping == null) emptyList() else List(sleeping.length().coerceAtMost(24)) { index ->
                val row = sleeping.getJSONObject(index)
                BrinkPeer(row.getString("id"), row.getString("name"), "", false, false, 0, 0, 1.0, now, 0, sleeping = true)
            }
            mutable.value = BrinkDevicesState(frame.getString("self"), peers + waiting, state.value.message)
            if (sleeping != null && c.registration == null) refreshRegistration()
            return
        }
        if (type == "failed" || type == "done") {
            c.timeout?.cancel()
            mutable.value = state.value.copy(message = if (type == "done") "" else "Playback changed or unavailable. Try again.")
            return
        }
        val e = endpoint ?: return
        val p = e.player
        val transaction = frame.optString("id")
        fun valid() = connection === c && e === endpoint && frame.optLong("rev") == c.revision
        val reply = JSONObject().put("type", type).put("id", transaction)
        val ok = try {
            valid() && when (type) {
                "prepare" -> {
                    val deadline = SystemClock.elapsedRealtime() + 15000
                    val local = withTimeoutOrNull(10000) { e.resolve(frame.getString("key")) }
                    if (valid() && local != null) c.ready = Ready(transaction, local, deadline)
                    valid() && local != null
                }
                "pause" -> {
                    p.pause()
                    reply.put("position", p.currentPosition.coerceAtLeast(0))
                    !p.playWhenReady && !p.isPlaying
                }
                "start" -> {
                    val ready = c.ready
                    c.ready = null
                    ready != null && ready.transaction == transaction && SystemClock.elapsedRealtime() <= ready.deadline &&
                        e.start(ready.local, frame.optLong("position", p.currentPosition))
                }
                "back", "forward" -> {
                    val limit = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    p.seekTo((p.currentPosition + if (type == "back") -15000 else 30000).coerceIn(0, limit))
                    true
                }
                else -> false
            }
        } catch (cancel: CancellationException) { currentCoroutineContext().ensureActive(); false }
          catch (_: Exception) { false }
        if (transaction.isNotEmpty()) c.send(reply.put("ok", ok).toString())
        if (!ok) publish()
    }
}
