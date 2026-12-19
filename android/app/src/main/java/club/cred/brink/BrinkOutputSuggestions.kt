package club.cred.brink

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.RouteDiscoveryPreference
import android.media.SuggestedDeviceInfo
import androidx.annotation.RequiresApi
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object BrinkOutputHistory {
    const val ENABLED = "enabled"
    private const val VISITS = "visits"
    private const val MAX_VISITS = 48
    private const val RETENTION = 60L * 24 * 60 * 60 * 1000
    private const val SESSION_GAP = 10L * 60 * 1000
    val permissions = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)

    fun allowed(context: Context) = permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    suspend fun preferences(context: Context) = withContext(Dispatchers.IO) {
        context.applicationContext.getSharedPreferences("brink-audio-outputs", Context.MODE_PRIVATE).also {
            it.contains(ENABLED) // Wait for the initial disk read off the playback thread.
        }
    }

    data class Visit(val key: String, val time: Long)

    fun read(prefs: SharedPreferences, now: Long): List<Visit> =
        prefs.getStringSet(VISITS, emptySet()).orEmpty().mapNotNull { entry ->
            val time = entry.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val key = entry.substringAfter(':', "")
            if (key.isBlank() || time !in (now - RETENTION)..now) null else Visit(key, time)
        }.sortedByDescending { it.time }.take(MAX_VISITS)

    fun record(prefs: SharedPreferences, keys: Set<String>, now: Long) {
        if (!prefs.getBoolean(ENABLED, false)) return
        val history = read(prefs, now)
        val visits = add(history, keys, now)
        if (visits != history) prefs.edit().putStringSet(VISITS, visits.mapTo(mutableSetOf()) { "${it.time}:${it.key}" }).apply()
    }

    fun add(history: List<Visit>, keys: Set<String>, now: Long): List<Visit> {
        val recent = history.filter { it.time in (now - RETENTION)..now }
        val fresh = keys.filterNot { key -> recent.any { it.key == key && now - it.time < SESSION_GAP } }
        return (fresh.map { Visit(it, now) } + recent).take(MAX_VISITS)
    }

    fun rank(history: List<Visit>, available: Set<String>, selected: Set<String>): List<String> {
        val counts = history.groupingBy { it.key }.eachCount()
        // History is newest first. Stable sorting keeps the most recent device first on ties.
        return history.map { it.key }.distinct()
            .filter { it in available && it !in selected && counts.getValue(it) >= 2 }
            .sortedByDescending { counts.getValue(it) }.take(3)
    }
}

/** Passive route discovery. Never connects, transfers playback, or scans for Bluetooth devices. */
@RequiresApi(37)
internal class BrinkOutputSuggestions(
    private val context: Context,
    private val player: Player,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
) : Player.Listener, SharedPreferences.OnSharedPreferenceChangeListener {
    private var router: MediaRouter2? = null
    private var refresh: Job? = null
    private var listen: Job? = null
    private var listening = emptySet<String>()
    private var published = emptyList<SuggestedDeviceInfo>()
    private val routes = object : MediaRouter2.RouteCallback() {
        override fun onRoutesUpdated(routes: List<MediaRoute2Info>) = update()
    }
    private val controllers = object : MediaRouter2.ControllerCallback() {
        override fun onControllerUpdated(controller: MediaRouter2.RoutingController) = update()
    }
    private val transfers = object : MediaRouter2.TransferCallback() {
        override fun onTransfer(oldController: MediaRouter2.RoutingController, newController: MediaRouter2.RoutingController) = update()
        override fun onStop(controller: MediaRouter2.RoutingController) = update()
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(this)
        player.addListener(this)
        sync()
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        player.removeListener(this)
        stop()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key == null || key == BrinkOutputHistory.ENABLED) sync()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_DEVICE_INFO_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED)) sync()
    }

    private fun sync() {
        if (!prefs.getBoolean(BrinkOutputHistory.ENABLED, false) || !BrinkOutputHistory.allowed(context) ||
            player.currentMediaItem == null || player.playbackState == Player.STATE_ENDED) {
            stop()
            return
        }
        if (router == null) {
            if (!player.isPlaying) return
            try {
                val media = MediaRouter2.getInstance(context)
                router = media
                val preference = RouteDiscoveryPreference.Builder(listOf(MediaRoute2Info.FEATURE_LIVE_AUDIO,
                    MediaRoute2Info.FEATURE_REMOTE_AUDIO_PLAYBACK, MediaRoute2Info.FEATURE_REMOTE_PLAYBACK), false).build()
                media.registerRouteCallback(context.mainExecutor, routes, preference)
                media.registerControllerCallback(context.mainExecutor, controllers)
                media.registerTransferCallback(context.mainExecutor, transfers)
            } catch (_: RuntimeException) { stop(); return }
        }
        update(force = true)
        refresh?.cancel()
        refresh = scope.launch {
            // Keep the switcher useful for a short pause. Renew expiring suggestions during long episodes.
            while (router != null) {
                delay(if (player.isPlaying) 300_000L else 120_000L)
                if (!player.isPlaying || !BrinkOutputHistory.allowed(context)) { stop(); break }
                update(force = true)
            }
        }
    }

    private fun stop() {
        refresh?.cancel()
        listen?.cancel()
        listening = emptySet()
        val media = router ?: return
        router = null
        if (published.isNotEmpty()) runCatching { media.clearDeviceSuggestions() }
        published = emptyList()
        runCatching { media.unregisterTransferCallback(transfers) }
        runCatching { media.unregisterControllerCallback(controllers) }
        runCatching { media.unregisterRouteCallback(routes) }
    }

    private fun eligible(route: MediaRoute2Info): Boolean = route.name.isNotBlank() && when (route.type) {
        MediaRoute2Info.TYPE_BLUETOOTH_A2DP, MediaRoute2Info.TYPE_BLE_HEADSET,
        MediaRoute2Info.TYPE_WIRED_HEADPHONES, MediaRoute2Info.TYPE_WIRED_HEADSET,
        MediaRoute2Info.TYPE_USB_HEADSET, MediaRoute2Info.TYPE_REMOTE_SPEAKER,
        MediaRoute2Info.TYPE_MULTICHANNEL_SPEAKER_GROUP -> true
        else -> false
    }

    private fun key(route: MediaRoute2Info) = BrinkDigests.sha256Hex(route.id)

    private fun active(media: MediaRouter2): Set<String> {
        val device = player.deviceInfo
        val controller = if (device.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL) media.systemController
            else media.controllers.drop(1).let { remote ->
                remote.firstOrNull { it.id == device.routingControllerId } ?: remote.singleOrNull()
            }
        return controller?.selectedRoutes.orEmpty().filter(::eligible).mapTo(mutableSetOf(), ::key)
    }

    private fun update(force: Boolean = false) {
        val media = router ?: return
        try {
            val selected = active(media)
            val playing = if (player.isPlaying) selected else emptySet()
            if (playing != listening) {
                listen?.cancel()
                listening = playing
                if (playing.isNotEmpty()) listen = scope.launch {
                    delay(30_000)
                    if (router === media && player.isPlaying && BrinkOutputHistory.allowed(context) &&
                        runCatching { active(media) }.getOrNull() == playing) {
                        BrinkOutputHistory.record(prefs, playing, System.currentTimeMillis())
                    }
                }
            }
            val candidates = media.routes.filter { eligible(it) &&
                it.suitabilityStatus != MediaRoute2Info.SUITABILITY_STATUS_NOT_SUITABLE_FOR_TRANSFER
            }.associateBy(::key)
            val history = BrinkOutputHistory.read(prefs, System.currentTimeMillis())
            val suggestions = BrinkOutputHistory.rank(history, candidates.keys, selected).map { id ->
                val route = candidates.getValue(id)
                SuggestedDeviceInfo.Builder(route.name.toString(), route.id, route.type).build()
            }
            if (suggestions != published || force && suggestions.isNotEmpty()) {
                if (suggestions.isEmpty()) media.clearDeviceSuggestions() else media.setDeviceSuggestions(suggestions)
                published = suggestions
            }
        } catch (_: RuntimeException) {
            stop()
        } catch (_: LinkageError) {
            // Some system builds omit the flagged device suggestion API.
            stop()
        }
    }
}
