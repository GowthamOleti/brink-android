package club.cred.brink

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import android.util.Log
import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkRemoteState
import club.cred.brink.wear.protocol.BrinkWearCodec
import club.cred.brink.wear.protocol.BrinkWearProtocol
import club.cred.brink.wear.protocol.BrinkWearProtocolException
import club.cred.brink.wear.protocol.BrinkWearText
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/** Pure mapping from the phone's existing widget/playback model to the bounded watch snapshot. */
internal object BrinkWearRemoteMapping {
    fun phase(value: BrinkWidgetPhase): BrinkRemotePhase = when (value) {
        BrinkWidgetPhase.Empty -> BrinkRemotePhase.Empty
        BrinkWidgetPhase.Paused -> BrinkRemotePhase.Paused
        BrinkWidgetPhase.Playing -> BrinkRemotePhase.Playing
        BrinkWidgetPhase.Buffering -> BrinkRemotePhase.Buffering
        BrinkWidgetPhase.Error -> BrinkRemotePhase.Error
        BrinkWidgetPhase.Restoring -> BrinkRemotePhase.Restoring
    }

    fun episode(value: Episode): BrinkRemoteEpisode = BrinkRemoteEpisode(
        value.id, value.title, value.showTitle,
        value.durationSeconds.coerceIn(0, Long.MAX_VALUE / 1000) * 1000,
        value.audio.takeIf { value.id.length <= BrinkWearProtocol.MAX_ID && value.id.none(Char::isISOControl) &&
            BrinkPublisherVideo.canDownload(value) && BrinkWearText.isHttpsUrl(it) }.orEmpty(),
    )

    /**
     * [current] is the current episode's lightweight preview when it is still in the library.
     * [queued] are previews of the first pending IDs in saved order; [pendingTotal] counts every pending ID.
     */
    fun state(widget: BrinkWidgetState, speed: Float, current: Episode?, queued: List<Episode>, pendingTotal: Int): BrinkRemoteState {
        val phase = phase(widget.phase)
        val id = widget.episodeId
        if (phase == BrinkRemotePhase.Restoring) return BrinkRemoteState(phase)
        val upNext = queued.asSequence().filter { it.id != id && it.id.length <= BrinkWearProtocol.MAX_ID && it.id.none(Char::isISOControl) }.distinctBy { it.id }
            .take(BrinkWearProtocol.MAX_UP_NEXT).map(::episode).toList()
        if (!phase.hasEpisode || id == null) return BrinkRemoteState(BrinkRemotePhase.Empty,
            upNext = upNext, upNextTotal = pendingTotal.coerceAtLeast(upNext.size))
        val preview = current?.takeIf { it.id == id }
        val playing = if (preview == null) BrinkRemoteEpisode(id, widget.title, widget.showTitle, widget.durationMs, "")
            else episode(preview).copy(title = widget.title.ifBlank { preview.title }, showTitle = widget.showTitle.ifBlank { preview.showTitle })
        val safeSpeed = speed.takeIf { it.isFinite() }?.coerceIn(BrinkRemoteState.MIN_SPEED, BrinkRemoteState.MAX_SPEED) ?: 1f
        return BrinkRemoteState(phase, playing, widget.positionMs.coerceAtLeast(0), widget.durationMs.coerceAtLeast(0), safeSpeed,
            upNext, pendingTotal.coerceAtLeast(upNext.size), widget.offline)
    }

    /**
     * The watch sends an explicit Play or Pause; the phone toggles only when that changes something, so a
     * stale watch screen cannot invert the phone's current state. Skips reuse the session's own skip intervals.
     */
    fun widgetAction(command: BrinkRemoteCommand, phase: BrinkRemotePhase): BrinkWidgetAction? {
        if (!phase.hasEpisode) return null
        return when (command) {
            BrinkRemoteCommand.Play -> if (phase.pauses) null else BrinkWidgetAction.PlayPause
            BrinkRemoteCommand.Pause -> if (phase.pauses) BrinkWidgetAction.PlayPause else null
            BrinkRemoteCommand.SkipBack -> BrinkWidgetAction.Back
            BrinkRemoteCommand.SkipForward -> BrinkWidgetAction.Forward
        }
    }

    /** Saved pending IDs after the current item; invalid or missing snapshots mean an empty queue, never a crash. */
    fun pendingIds(savedPlayback: String?, currentId: String?): List<String> = try {
        savedPlayback?.let { PlaybackSnapshot.decode(JSONObject(it)).queue.filter { id -> id != currentId } }.orEmpty()
    } catch (_: Exception) { emptyList() }
}

internal object BrinkWearRemoteReader {
    /** Reads only the small session record, the current preview and at most ten queued previews. */
    fun read(context: Context): BrinkRemoteState = BrinkStorage.transaction(context) {
        if (BrinkStorage.restoring) return@transaction BrinkRemoteState(BrinkRemotePhase.Restoring)
        val live = BrinkPlayerWidgets.liveSnapshot()
        val widget = BrinkWidgetStateReader.read(context, live)
        val id = widget.episodeId
        val pending = BrinkWearRemoteMapping.pendingIds(BrinkStorage.read(context, "playback"), id)
        val queued = pending.asSequence().take(BrinkWearProtocol.MAX_UP_NEXT).mapNotNull { BrinkCatalogStore.preview(context, it) }.toList()
        BrinkWearRemoteMapping.state(widget, live?.playbackSpeed ?: 1f, id?.let { BrinkCatalogStore.preview(context, it) }, queued, pending.size)
    }
}

/**
 * Data Layer endpoint for the Brink watch app. Google Play services only delivers messages from paired
 * nodes running this package with the same signing certificate. Commands go through the widget receiver,
 * so the watch uses the same single MediaSession, controller gate and timeout as launcher widgets.
 */
class BrinkWearRemoteService : WearableListenerService() {
    override fun onRequest(nodeId: String, path: String, data: ByteArray): com.google.android.gms.tasks.Task<ByteArray> =
        BrinkWearPeerEndpoint.request(applicationContext, nodeId, path, data)
    override fun onMessageReceived(event: MessageEvent) {
        try {
            when (event.path) {
                BrinkWearProtocol.BROWSE_REQUEST_PATH -> {
                    val request = BrinkWearCodec.decodeBrowseRequest(event.data)
                    val page = try { BrinkWearBrowseReader.page(this, request) }
                    catch (_: Exception) { club.cred.brink.wear.protocol.BrinkWearBrowsePage(request, emptyList(), error = getString(R.string.brink_ui2_wear_page_unavailable)) }
                    Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, BrinkWearProtocol.BROWSE_PAGE_PATH, BrinkWearCodec.encodeBrowsePage(page))
                }
                BrinkWearProtocol.STATE_REQUEST_PATH -> if (BrinkWearCodec.isStateRequest(event.data)) reply(event.sourceNodeId)
                BrinkWearProtocol.HANDOFF_PATH -> {
                    val request = BrinkWearCodec.decodeHandoff(event.data)
                    sendBroadcast(android.content.Intent(this, BrinkWearEpisodeActionReceiver::class.java)
                        .setAction(BrinkWearEpisodeActionReceiver.HANDOFF).putExtra("episode", request.episodeId)
                        .putExtra("position", request.positionMs).putExtra("node", event.sourceNodeId))
                }
                BrinkWearProtocol.NEXT_PATH, BrinkWearProtocol.REMOVE_PATH, BrinkWearProtocol.PLAY_EPISODE_PATH -> {
                    val request = BrinkWearCodec.decodePlayEpisode(event.data)
                    sendBroadcast(android.content.Intent(this, BrinkWearEpisodeActionReceiver::class.java)
                        .setAction(BrinkWearEpisodeActionReceiver.ACTION).putExtra("episode", request.episodeId)
                        .putExtra("path", event.path).putExtra("current", request.expectedCurrentId).putExtra("node", event.sourceNodeId))
                }
                BrinkWearProtocol.COMMAND_PATH -> {
                    val command = BrinkWearCodec.decodeCommand(event.data)
                    val current = BrinkWearRemoteReader.read(this)
                    BrinkWearRemoteMapping.widgetAction(command, current.phase)?.let { sendBroadcast(BrinkWidgetIntents.intent(this, WEAR_WIDGET_ID, it)) }
                    send(event.sourceNodeId, current)
                }
            }
        } catch (error: BrinkWearProtocolException) {
            Log.w(TAG, "Ignored malformed watch message on ${event.path}: ${error.message}")
        } catch (error: Exception) {
            Log.w(TAG, "Watch request failed", error)
        }
    }

    private fun reply(node: String) = send(node, BrinkWearRemoteReader.read(this))

    private fun send(node: String, state: BrinkRemoteState) {
        Wearable.getMessageClient(this).sendMessage(node, BrinkWearProtocol.STATE_PATH, BrinkWearCodec.encodeState(state))
            .addOnFailureListener { Log.w(TAG, "Could not reach the watch", it) }
    }

    private companion object {
        const val TAG = "BrinkWear"
        /** Widget IDs are positive; zero keeps watch commands in their own receiver data URI. */
        const val WEAR_WIDGET_ID = 0
    }
}

/** Only a watch with the remote activity started advertises this capability. */
internal object BrinkWearRemoteUpdates {
    private val changes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var nodes = emptySet<String>()

    fun changed() {
        if (nodes.isNotEmpty()) changes.trySend(Unit)
    }

    fun install(context: Context) {
        val app = context.applicationContext
        val client = Wearable.getCapabilityClient(app)
        val name = BrinkWearProtocol.VISIBLE_REMOTE
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var revision = 0L
        fun update(info: com.google.android.gms.wearable.CapabilityInfo) {
            nodes = info.nodes.map { it.id }.toSet()
            changed()
        }
        client.addListener(CapabilityClient.OnCapabilityChangedListener { revision++; update(it) }, name)
        client.getCapability(name, CapabilityClient.FILTER_REACHABLE).addOnSuccessListener { if (revision == 0L) update(it) }
        scope.launch {
            for (ignored in changes) {
                delay(180)
                changes.tryReceive()
                if (nodes.isEmpty()) continue
                try {
                    val bytes = BrinkWearCodec.encodeState(BrinkWearRemoteReader.read(app))
                    for (node in nodes) Wearable.getMessageClient(app).sendMessage(node, BrinkWearProtocol.STATE_PATH, bytes).await()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* A reachability change requests another snapshot. */ }
            }
        }
    }
}
