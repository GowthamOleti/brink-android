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
import club.cred.brink.wear.protocol.BrinkWearPlayEpisode
import club.cred.brink.wear.protocol.BrinkWearHandoff
import club.cred.brink.wear.protocol.BrinkWearBrowseRequest
import club.cred.brink.wear.protocol.BrinkWearBrowsePage
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

enum class BrinkPhoneLink { Searching, NoPhone, Connected, Unreachable }

data class BrinkPhoneUi(
    val link: BrinkPhoneLink = BrinkPhoneLink.Searching,
    val state: BrinkRemoteState? = null,
    /** elapsedRealtime when [state] arrived. */
    val receivedAt: Long = 0,
    val message: String? = null,
    val actionsSupported: Boolean = false,
    val browseSupported: Boolean = false,
    val peerSupported: Boolean = false,
    val queueSupported: Boolean = false,
    val takeoverSupported: Boolean = false,
    val transferring: Boolean = false,
    val searchSupported: Boolean = false,
) {
    fun position(now: Long): Long = state?.projectedPosition(now - receivedAt, connected = !stale()) ?: 0
    fun stale(): Boolean = state != null && link != BrinkPhoneLink.Connected
}

data class BrinkPhoneBrowseUi(val request: BrinkWearBrowseRequest? = null, val page: BrinkWearBrowsePage? = null,
    val loading: Boolean = false, val error: String = "")

private const val AFTER_COMMAND_MS = 700L

/** Talks to the phone's BrinkWearRemoteService over the Data Layer. */
class BrinkPhoneRemote(context: Context) : MessageClient.OnMessageReceivedListener {
    private val app = context.applicationContext
    private val messages = Wearable.getMessageClient(app)
    private val capabilities = Wearable.getCapabilityClient(app)
    private val ui = MutableStateFlow(BrinkPhoneUi())
    val state: StateFlow<BrinkPhoneUi> = ui.asStateFlow()
    @Volatile private var node: String? = null
    private var discovery: Job? = null
    private val listener = CapabilityClient.OnCapabilityChangedListener {
        scope?.let { active ->
            discovery?.cancel()
            discovery = active.launch { refresh() }
        }
    }
    private var scope: CoroutineScope? = null
    private var browseJob: Job? = null
    private var browseSequence = 0
    private val browsing = MutableStateFlow(BrinkPhoneBrowseUi())
    val browseState: StateFlow<BrinkPhoneBrowseUi> = browsing.asStateFlow()

    fun start(scope: CoroutineScope) {
        stop()
        this.scope = scope
        browsing.value.request?.let { browse(it.parentId, it.offset) }
        messages.addListener(this)
        capabilities.addListener(listener, BrinkWearProtocol.PHONE_CAPABILITY)
        capabilities.addLocalCapability(BrinkWearProtocol.VISIBLE_REMOTE)
        discovery = scope.launch { refresh() }
    }

    fun stop() {
        if (scope == null) return
        browseJob?.cancel(); browseJob = null
        discovery?.cancel(); discovery = null; scope = null
        capabilities.removeListener(listener, BrinkWearProtocol.PHONE_CAPABILITY)
        capabilities.removeLocalCapability(BrinkWearProtocol.VISIBLE_REMOTE)
        messages.removeListener(this)
    }

    fun clearBrowse() { browseJob?.cancel(); browseJob = null; browsing.value = BrinkPhoneBrowseUi() }

    /** One requested four-row page; old replies and replies for other routes cannot replace it. */
    fun browse(parent: String, offset: Int = 0) {
        val active = scope ?: return
        val request = runCatching { BrinkWearBrowseRequest(++browseSequence, parent, offset) }.getOrNull() ?: return
        browseJob?.cancel()
        browsing.value = BrinkPhoneBrowseUi(request, loading = true)
        browseJob = active.launch {
            try {
                val target = findPhone() ?: error("Phone unavailable")
                check(ui.value.browseSupported)
                messages.sendMessage(target, BrinkWearProtocol.BROWSE_REQUEST_PATH, BrinkWearCodec.encodeBrowseRequest(request)).await()
                delay(8_000)
                browsing.update { if (it.request == request && it.loading) it.copy(loading = false, error = "The phone did not reply. Try again.") else it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { browsing.update { if (it.request == request) it.copy(loading = false, error = "Connect to a phone running the latest Brink and try again.") else it } }
        }
    }

    fun send(command: BrinkRemoteCommand) {
        val active = scope ?: return
        active.launch {
            val target = node ?: findPhone() ?: return@launch
            try {
                messages.sendMessage(target, BrinkWearProtocol.COMMAND_PATH, BrinkWearCodec.encodeCommand(command)).await()
                delay(AFTER_COMMAND_MS)
                refresh()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                Log.w(TAG, "Command not delivered", error)
                ui.update { it.copy(link = BrinkPhoneLink.Unreachable) }
            }
        }
    }

    fun queueAction(episodeId: String, path: String) {
        val active = scope ?: return
        if (!ui.value.actionsSupported) return
        val current = ui.value.state?.current?.id.orEmpty()
        if ((current.isEmpty() || path != BrinkWearProtocol.PLAY_EPISODE_PATH) && !ui.value.queueSupported) return
        val request = runCatching { BrinkWearPlayEpisode(episodeId, current) }.getOrNull() ?: return
        if (ui.value.state?.upNext?.none { it.id == episodeId } != false) return
        active.launch {
            val target = node ?: findPhone() ?: return@launch
            try {
                ui.update { it.copy(message = null) }
                messages.sendMessage(target, path, BrinkWearCodec.encodePlayEpisode(request)).await()
                delay(AFTER_COMMAND_MS); refresh()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ui.update { it.copy(link = BrinkPhoneLink.Unreachable, message = "The phone could not be reached.") } }
        }
    }

    fun takeOver(id: String, ready: suspend () -> Boolean, play: (Long, List<String>) -> Unit) {
        val active = scope ?: return
        val target = node ?: return
        val snapshot = ui.value
        if (!snapshot.takeoverSupported || snapshot.transferring || snapshot.state?.current?.id != id) return
        ui.update { it.copy(transferring = true, message = null) }
        active.launch {
            try {
                check(ready() && node == target)
                val data = kotlinx.coroutines.withTimeoutOrNull(12_000) {
                    messages.sendRequest(target, BrinkWearProtocol.TAKEOVER_PATH,
                        BrinkWearCodec.encodeHandoff(BrinkWearHandoff(id, 0))).await()
                } ?: error("Timeout")
                val reply = BrinkWearCodec.decodeHandoff(data)
                check(reply.episodeId == id && ready() && node == target && scope === active)
                play(reply.positionMs, snapshot.state.upNext.map { it.id })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ui.update { it.copy(message = "Couldn’t switch. Check phone playback.") } }
            finally { ui.update { it.copy(transferring = false) } }
            refresh()
        }
    }

    fun handoff(episodeId: String, positionMs: Long) {
        val active = scope ?: return
        if (!ui.value.actionsSupported) return
        val request = runCatching { BrinkWearHandoff(episodeId, positionMs) }.getOrNull() ?: return
        active.launch {
            val target = node ?: findPhone() ?: return@launch
            try {
                ui.update { it.copy(message = null) }
                messages.sendMessage(target, BrinkWearProtocol.HANDOFF_PATH, BrinkWearCodec.encodeHandoff(request)).await()
                delay(AFTER_COMMAND_MS); refresh()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ui.update { it.copy(link = BrinkPhoneLink.Unreachable, message = "Couldn't continue on phone. Resume on watch to keep listening.") } }
        }
    }

    private suspend fun refresh() {
        val target = findPhone() ?: return
        try {
            messages.sendMessage(target, BrinkWearProtocol.STATE_REQUEST_PATH, BrinkWearCodec.encodeStateRequest()).await()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            Log.w(TAG, "Phone did not take the request", error)
            node = null
            ui.update { it.copy(link = BrinkPhoneLink.Unreachable) }
        }
    }

    private suspend fun findPhone(): String? {
        val all = try {
            capabilities.getAllCapabilities(CapabilityClient.FILTER_REACHABLE).await()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            Log.w(TAG, "Capability lookup failed", error); emptyMap()
        }
        val nodes = all[BrinkWearProtocol.PHONE_CAPABILITY]?.nodes.orEmpty()
        val chosen = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        node = chosen?.id
        val actions = chosen != null && all[BrinkWearProtocol.PHONE_ACTIONS_CAPABILITY]?.nodes?.any { it.id == chosen.id } == true
        val browse = chosen != null && all[BrinkWearProtocol.PHONE_BROWSE_CAPABILITY]?.nodes?.any { it.id == chosen.id } == true
        val search = browse && all[BrinkWearProtocol.PHONE_SEARCH_CAPABILITY]?.nodes?.any { it.id == chosen.id } == true
        val peer = chosen != null && all[club.cred.brink.wear.protocol.BrinkWearPeerProtocol.CAPABILITY]?.nodes?.any { it.id == chosen.id } == true
        ui.update { it.copy(link = if (chosen == null) BrinkPhoneLink.NoPhone else it.link, actionsSupported = actions,
            queueSupported = chosen != null && all[BrinkWearProtocol.QUEUE_CAPABILITY]?.nodes?.any { it.id == chosen.id } == true,
            takeoverSupported = chosen != null && all[BrinkWearProtocol.TAKEOVER_CAPABILITY]?.nodes?.any { it.id == chosen.id } == true,
            browseSupported = browse, peerSupported = peer, searchSupported = search) }
        return chosen?.id
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.sourceNodeId != node) return
        if (event.path == BrinkWearProtocol.BROWSE_PAGE_PATH) {
            runCatching { BrinkWearCodec.decodeBrowsePage(event.data) }.getOrNull()?.let { page ->
                browsing.update { if (it.request == page.request) BrinkPhoneBrowseUi(page.request, page, error = page.error) else it }
            }
            return
        }
        if (event.path == BrinkWearProtocol.RESULT_PATH) {
            runCatching { BrinkWearCodec.decodeResult(event.data) }.getOrNull()?.let { result ->
                ui.update { it.copy(message = result.message.takeIf { !result.success }) }
            }
            return
        }
        if (event.path != BrinkWearProtocol.STATE_PATH) return
        try {
            val decoded = BrinkWearCodec.decodeState(event.data)
            ui.update { it.copy(link = BrinkPhoneLink.Connected, state = decoded, receivedAt = SystemClock.elapsedRealtime()) }
        } catch (error: BrinkWearProtocolException) {
            Log.w(TAG, "Ignored malformed phone state: ${error.message}")
        }
    }

    private companion object { const val TAG = "BrinkWear" }
}
