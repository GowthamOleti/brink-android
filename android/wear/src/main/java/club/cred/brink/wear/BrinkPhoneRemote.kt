package club.cred.brink.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkRemoteState
import club.cred.brink.wear.protocol.BrinkWearCodec
import club.cred.brink.wear.protocol.BrinkWearProtocol
import club.cred.brink.wear.protocol.BrinkWearProtocolException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

enum class BrinkPhoneLink { Searching, NoPhone, Connected, Unreachable }

data class BrinkPhoneUi(
    val link: BrinkPhoneLink = BrinkPhoneLink.Searching,
    val state: BrinkRemoteState? = null,
    /** elapsedRealtime when [state] arrived. */
    val receivedAt: Long = 0,
) {
    fun position(now: Long): Long = state?.projectedPosition(now - receivedAt) ?: 0
    fun stale(now: Long): Boolean = state != null && now - receivedAt > BrinkPhonePollPolicy.STALE_MS
}

/** Poll cadence while the app is visible. Nothing polls when the activity is stopped. */
object BrinkPhonePollPolicy {
    const val PLAYING_MS = 5_000L
    const val IDLE_MS = 10_000L
    const val NO_PHONE_MS = 15_000L
    const val AFTER_COMMAND_MS = 700L
    const val STALE_MS = 20_000L

    fun nextDelay(link: BrinkPhoneLink, phase: BrinkRemotePhase?): Long = when {
        link != BrinkPhoneLink.Connected -> NO_PHONE_MS
        phase == BrinkRemotePhase.Playing || phase == BrinkRemotePhase.Buffering -> PLAYING_MS
        else -> IDLE_MS
    }
}

/** Talks to the phone's BrinkWearRemoteService over the Data Layer. */
class BrinkPhoneRemote(context: Context) : MessageClient.OnMessageReceivedListener {
    private val app = context.applicationContext
    private val messages = Wearable.getMessageClient(app)
    private val capabilities = Wearable.getCapabilityClient(app)
    private val ui = MutableStateFlow(BrinkPhoneUi())
    val state: StateFlow<BrinkPhoneUi> = ui.asStateFlow()
    @Volatile private var node: String? = null
    private var polling: Job? = null
    private var scope: CoroutineScope? = null

    fun start(scope: CoroutineScope) {
        stop()
        this.scope = scope
        messages.addListener(this)
        polling = scope.launch {
            while (isActive) {
                refresh()
                delay(BrinkPhonePollPolicy.nextDelay(ui.value.link, ui.value.state?.phase))
            }
        }
    }

    fun stop() {
        polling?.cancel(); polling = null; scope = null
        messages.removeListener(this)
    }

    fun send(command: BrinkRemoteCommand) {
        val active = scope ?: return
        active.launch {
            val target = node ?: findPhone() ?: return@launch
            try {
                messages.sendMessage(target, BrinkWearProtocol.COMMAND_PATH, BrinkWearCodec.encodeCommand(command)).await()
                delay(BrinkPhonePollPolicy.AFTER_COMMAND_MS)
                refresh()
            } catch (error: Exception) {
                Log.w(TAG, "Command not delivered", error)
                ui.update { it.copy(link = BrinkPhoneLink.Unreachable) }
            }
        }
    }

    private suspend fun refresh() {
        val target = findPhone() ?: return
        try {
            messages.sendMessage(target, BrinkWearProtocol.STATE_REQUEST_PATH, BrinkWearCodec.encodeStateRequest()).await()
        } catch (error: Exception) {
            Log.w(TAG, "Phone did not take the request", error)
            node = null
            ui.update { it.copy(link = BrinkPhoneLink.Unreachable) }
        }
    }

    private suspend fun findPhone(): String? {
        val nodes = try {
            capabilities.getCapability(BrinkWearProtocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        } catch (error: Exception) {
            Log.w(TAG, "Capability lookup failed", error); emptySet()
        }
        val chosen = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        node = chosen?.id
        if (chosen == null) ui.update { it.copy(link = BrinkPhoneLink.NoPhone) }
        return chosen?.id
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != BrinkWearProtocol.STATE_PATH || event.sourceNodeId != node) return
        try {
            val decoded = BrinkWearCodec.decodeState(event.data)
            ui.value = BrinkPhoneUi(BrinkPhoneLink.Connected, decoded, SystemClock.elapsedRealtime())
        } catch (error: BrinkWearProtocolException) {
            Log.w(TAG, "Ignored malformed phone state: ${error.message}")
        }
    }

    private companion object { const val TAG = "BrinkWear" }
}
