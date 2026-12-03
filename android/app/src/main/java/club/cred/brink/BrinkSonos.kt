package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** A Sonos speaker (or group coordinator) found on the local network. */
data class BrinkSonosSpeaker(val name: String, val host: String)

/**
 * "Play on Sonos" over the home network (Pocket Casts A09 equivalent without the Sonos partner service):
 * SSDP finds ZonePlayers, then UPnP AVTransport hands the speaker the publisher's HTTPS audio URL and position.
 * The speaker streams the episode itself. Only private LAN addresses on port 1400 are ever contacted, over
 * plain sockets, so app-wide cleartext HTTP stays disabled.
 */
internal object BrinkSonos {
    private const val PORT = 1400
    private const val AV = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val AV_PATH = "/MediaRenderer/AVTransport/Control"
    private const val MAX_RESPONSE = 256 * 1024

    fun discover(context: Context, timeoutMs: Int = 2_500): List<BrinkSonosSpeaker> {
        if (!BrinkLocalNetworkPermission.allowed(context)) return emptyList()
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("brink-sonos")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        try {
            val hosts = LinkedHashSet<String>()
            DatagramSocket().use { socket ->
                socket.soTimeout = 400
                val probe = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n" +
                    "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n").toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                repeat(2) { socket.send(DatagramPacket(probe, probe.size, group, 1900)) }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(2048)
                while (System.currentTimeMillis() < deadline && hosts.size < 32) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                    locationHost(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let(hosts::add)
                }
            }
            return hosts.mapNotNull { host ->
                runCatching { roomName(http(host, "GET", "/xml/device_description.xml", emptyMap(), null)) }.getOrNull()
                    ?.let { BrinkSonosSpeaker(it, host) }
            }.sortedBy { it.name.lowercase() }
        } finally { runCatching { lock?.release() } }
    }

    /** The host of an SSDP response's LOCATION header, only when it is a private-network Sonos endpoint. */
    fun locationHost(response: String): String? {
        val location = response.lineSequence().firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
            ?.substringAfter(':')?.trim() ?: return null
        val uri = runCatching { java.net.URI(location) }.getOrNull() ?: return null
        if (uri.scheme != "http" || uri.port != PORT) return null
        return uri.host?.takeIf(::privateHost)
    }
    /** IPv4 literals on private or link-local ranges only; names are never resolved. */
    fun privateHost(host: String): Boolean {
        val parts = host.split('.').mapNotNull { it.toIntOrNull()?.takeIf { value -> value in 0..255 } }
        if (parts.size != 4 || host.count { it == '.' } != 3) return false
        return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168) || (parts[0] == 169 && parts[1] == 254)
    }
    fun roomName(xml: String): String? = Regex("<roomName>([^<]{1,100})</roomName>").find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()
        ?: Regex("<friendlyName>([^<]{1,100})</friendlyName>").find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()

    fun clock(ms: Long): String { val s = ms.coerceAtLeast(0) / 1000; return "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) }
    fun parseClock(value: String): Long? {
        val parts = value.trim().split(':').map { it.substringBefore('.').toLongOrNull() ?: return null }
        if (parts.size != 3 || parts[1] !in 0..59 || parts[2] !in 0..59 || parts[0] < 0) return null
        return (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000
    }
    fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
    private fun unescape(value: String): String = value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** DIDL-Lite so the Sonos app shows the episode title, show and artwork. */
    fun didl(episode: Episode): String = buildString {
        append("<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
        append("xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\"><item id=\"brink\" parentID=\"0\" restricted=\"1\">")
        append("<dc:title>").append(escape(episode.title.take(200))).append("</dc:title>")
        append("<dc:creator>").append(escape(episode.showTitle.take(200))).append("</dc:creator>")
        episode.artworkUrl.takeIf { it.startsWith("https://") }?.let { append("<upnp:albumArtURI>").append(escape(it)).append("</upnp:albumArtURI>") }
        append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
        append("<res protocolInfo=\"http-get:*:").append(BrinkCast.mimeType(episode.audio, null)).append(":*\">").append(escape(episode.audio)).append("</res>")
        append("</item></DIDL-Lite>")
    }
    fun envelope(action: String, arguments: List<Pair<String, String>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
        append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:").append(action).append(" xmlns:u=\"").append(AV).append("\">")
        append("<InstanceID>0</InstanceID>")
        arguments.forEach { (name, value) -> append('<').append(name).append('>').append(escape(value)).append("</").append(name).append('>') }
        append("</u:").append(action).append("></s:Body></s:Envelope>")
    }

    fun play(speaker: BrinkSonosSpeaker, episode: Episode, positionMs: Long) {
        brinkRequire(BrinkCast.castable(episode.audio), R.string.brink_ui2_sonos_web_audio_only)
        soap(speaker, "SetAVTransportURI", listOf("CurrentURI" to episode.audio, "CurrentURIMetaData" to didl(episode)))
        if (positionMs >= 5_000) runCatching { seek(speaker, positionMs) } // Some streams aren't seekable before playback starts.
        soap(speaker, "Play", listOf("Speed" to "1"))
    }
    fun resume(speaker: BrinkSonosSpeaker) { soap(speaker, "Play", listOf("Speed" to "1")) }
    fun pause(speaker: BrinkSonosSpeaker) { soap(speaker, "Pause", emptyList()) }
    fun stop(speaker: BrinkSonosSpeaker) { soap(speaker, "Stop", emptyList()) }
    fun seek(speaker: BrinkSonosSpeaker, positionMs: Long) { soap(speaker, "Seek", listOf("Unit" to "REL_TIME", "Target" to clock(positionMs))) }
    /** Current speaker position, or null when it can't be read. */
    fun position(speaker: BrinkSonosSpeaker): Long? = runCatching {
        Regex("<RelTime>([^<]+)</RelTime>").find(soap(speaker, "GetPositionInfo", emptyList()))?.groupValues?.get(1)?.let(::parseClock)
    }.getOrNull()

    private fun soap(speaker: BrinkSonosSpeaker, action: String, arguments: List<Pair<String, String>>): String {
        val body = envelope(action, arguments)
        return http(speaker.host, "POST", AV_PATH, mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$AV#$action\""), body)
    }

    /** Minimal HTTP/1.1 over a plain socket to a private LAN address. Throws on non-200 responses. */
    private fun http(host: String, method: String, path: String, headers: Map<String, String>, body: String?): String {
        require(privateHost(host)) { "Not a local speaker address" }
        val payload = body?.toByteArray(Charsets.UTF_8)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, PORT), 2_000); socket.soTimeout = 4_000
            val request = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: ").append(host).append(':').append(PORT).append("\r\nConnection: close\r\n")
                headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                if (payload != null) append("Content-Length: ").append(payload.size).append("\r\n")
                append("\r\n")
            }
            socket.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); payload?.let(::write); flush() }
            val raw = ByteArrayOutputStream()
            socket.getInputStream().use { input ->
                val chunk = ByteArray(8192)
                while (true) { val n = input.read(chunk); if (n < 0) break; raw.write(chunk, 0, n); check(raw.size() <= MAX_RESPONSE) { "Speaker response too large" } }
            }
            return response(raw.toByteArray())
        }
    }
    /** Splits status, headers and (possibly chunked) body. */
    fun response(bytes: ByteArray): String {
        val text = String(bytes, Charsets.UTF_8)
        val split = text.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: error("Malformed speaker response")
        val head = text.substring(0, split); var body = text.substring(split + 4)
        val status = head.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull()
        if (head.lineSequence().any { it.startsWith("Transfer-Encoding:", true) && it.contains("chunked", true) }) body = dechunk(body)
        if (status != 200) {
            val code = Regex("<errorCode>(\\d+)</errorCode>").find(body)?.groupValues?.get(1)
            brinkFail(when (code) { "800", "701" -> R.string.brink_ui2_sonos_group_leader
                "714", "716" -> R.string.brink_ui2_sonos_unplayable
                else -> R.string.brink_ui2_sonos_rejected })
        }
        return body
    }
    private fun dechunk(body: String): String = buildString {
        var rest = body
        while (rest.isNotEmpty()) {
            val line = rest.substringBefore("\r\n"); val size = line.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) break
            val start = line.length + 2
            append(rest, start, minOf(rest.length, start + size)); rest = rest.substring(minOf(rest.length, start + size + 2))
        }
    }
}

/** Active "Play on Sonos" session shown in the player sheet. */
data class BrinkSonosSession(val speaker: BrinkSonosSpeaker, val episodeId: String, val playing: Boolean = true, val working: Boolean = false)

@androidx.compose.runtime.Composable
internal fun BrinkSonosSheet(state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val session by model.sonos.collectAsStateWithLifecycle()
    val episode = state.current
    val (networkAllowed, requestNetwork) = rememberBrinkLocalNetworkAccess()
    var refresh by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val speakers by androidx.compose.runtime.produceState<List<BrinkSonosSpeaker>?>(null, refresh, networkAllowed) {
        value = null
        if (networkAllowed) value = model.discoverSonos()
    }
    BrinkPlaybackModalSheet(session?.let { stringResource(R.string.brink_msg_playing_on_a1b4b9, it.speaker.name) } ?: stringResource(R.string.brink_ui_play_on_sonos_ee7407), onDismiss) { dismiss ->
        val active = session
        if (active != null && networkAllowed) item {
            BrinkSettingsSection(stringResource(R.string.brink_label_speaker_controls), if (active.working) "Updating…" else "") {
                androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilledTonalButton(onClick = { model.sonosSkip(-10_000) }, enabled = !active.working) { androidx.compose.material3.Text(stringResource(R.string.brink_ui2_seconds_earlier, 10)) }
                    androidx.compose.material3.Button(onClick = { model.sonosToggle() }, enabled = !active.working) { androidx.compose.material3.Text(stringResource(if (active.playing) R.string.brink_ui_pause_858e4b else R.string.brink_ui_play_436e61)) }
                    androidx.compose.material3.FilledTonalButton(onClick = { model.sonosSkip(30_000) }, enabled = !active.working) { androidx.compose.material3.Text(stringResource(R.string.brink_ui2_seconds_later, 30)) }
                }
                BrinkSettingsAction(stringResource(R.string.brink_label_stop_and_continue_on_phone), "Brink picks up where the speaker stopped", BrinkSymbols.PhoneAndroid, !active.working) {
                    model.stopSonos(); dismiss()
                }
            }
        }
        item {
            BrinkSettingsSection(stringResource(R.string.brink_label_speakers_on_this_wi_fi), if (episode == null) "Play an episode first" else if (!BrinkCast.castable(episode.audio)) "This episode has no web audio Sonos can stream" else "") {
                val rows = speakers
                when {
                    !networkAllowed -> androidx.compose.material3.FilledTonalButton(onClick = requestNetwork) {
                        androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.brink_local_network_allow))
                    }
                    rows == null -> BrinkRowSkeletons(count = 2, artworkSize = 24.dp, trailing = true)
                    rows.isEmpty() -> androidx.compose.material3.Text(stringResource(R.string.brink_label_no_sonos_speakers_found_make_sure_this_phone_is_on_the), style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                    else -> rows.forEach { speaker ->
                        BrinkSettingsAction(speaker.name, if (active?.speaker == speaker) stringResource(R.string.brink_ui_playing_now_885700) else speaker.host,
                            BrinkSymbols.Speaker, episode != null && BrinkCast.castable(episode.audio) && active?.working != true,
                            literal = true) { model.playOnSonos(speaker) }
                    }
                }
                if (networkAllowed) androidx.compose.material3.TextButton(onClick = { refresh++ }) { androidx.compose.material3.Text(stringResource(R.string.brink_label_search_again)) }
            }
        }
        item { androidx.compose.material3.Text(stringResource(R.string.brink_label_sonos_streams_the_publisher_s_audio_directly_silence_t),
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall) }
    }
}
