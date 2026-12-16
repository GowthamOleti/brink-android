package club.cred.brink

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDevicesTest {
    private val source = BrinkPeer("a", "Phone", "Episode", true, true, 10000, 20000, 1.5, 1000, 5)
    private val target = source.copy(id = "b", name = "Watch", active = false, running = false)

    @Test fun projectionStopsOnPauseAndAtDuration() {
        assertEquals(13000L, source.positionAt(3000))
        assertEquals(20000L, source.positionAt(100000))
        assertEquals(10000L, target.positionAt(100000))
    }

    @Test fun onlyActiveSourceCanInitiateTransferAndCarIdsAreRevisionBound() {
        val state = BrinkDevicesState("b", listOf(source, target))
        assertEquals("Play here", state.actions(source).single { it.action == "move" }.label)
        assertFalse(state.actions(target).any { it.action == "move" })
        assertTrue(state.actions(source.copy(title = "")).isEmpty())
        val old = BrinkAutoBrowseRepository.deviceActions(state).keys
        val newer = BrinkAutoBrowseRepository.deviceActions(state.copy(peers = listOf(source.copy(rev = 6), target)))
        assertTrue(old.filter { BrinkAutoBrowseRepository.parse(it)?.id?.startsWith("a|") == true }.none { it in newer })
    }

    @Test fun playerAcknowledgesExactPausedPositionAndStartsOncePerPreparedTransaction() {
        var active = true
        val starts = mutableListOf<Long>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getCurrentMediaItem" -> MediaItem.Builder().setMediaId("local").build()
                "getPlayWhenReady", "isPlaying" -> active
                "getPlaybackState" -> Player.STATE_READY
                "getCurrentPosition" -> 12345L
                "getDuration" -> 60000L
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "pause" -> { active = false; null }
                else -> null
            }
        } as Player
        val frames = Channel<String>(16)
        val sent = mutableListOf<JSONObject>()
        val main = shadowOf(Looper.getMainLooper())
        BrinkDevices.attach(player, "Phone", { "key" to "Episode" }, { if (it == "key") "local" else null },
            { _, position -> starts.add(position); true })
        val session = CoroutineScope(Dispatchers.Main.immediate).launch {
            BrinkDevices.session(frames) { sent.add(JSONObject(it)) }
        }
        fun request(type: String, id: String, rev: Int = 1): JSONObject {
            frames.trySend(JSONObject().put("type", type).put("rev", rev).put("id", id)
                .put("position", 45678).put("key", "key").toString())
            main.idle()
            return sent.last()
        }
        try {
            main.idleFor(100, TimeUnit.MILLISECONDS)
            assertEquals("state", sent.single().getString("type"))
            assertFalse(request("pause", "old", 0).getBoolean("ok"))
            assertTrue(active)
            val paused = request("pause", "move", 2)
            assertFalse(active)
            assertEquals(12345L, paused.getLong("position"))
            assertTrue(request("prepare", "move", 2).getBoolean("ok"))
            assertTrue(request("start", "move", 2).getBoolean("ok"))
            assertFalse(request("start", "move", 2).getBoolean("ok"))
            assertEquals(listOf(45678L), starts)
        } finally {
            session.cancel()
            BrinkDevices.detach(player)
            main.idle()
        }
    }
}
