@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.ComponentName
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import kotlinx.coroutines.*
import org.json.JSONArray
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal data class RadioStation(val id: String, val name: String, val url: String, val detail: String)
internal object BrinkStreams {
    fun valid(url: String): Boolean {
        if (url.length !in 10..4096 || !url.startsWith("https://")) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.trimEnd('.')?.lowercase() ?: return false
        return uri.rawUserInfo == null && '.' in host && host.last().isLetter() && !host.endsWith(".local") &&
            !host.endsWith(".localhost") && !host.endsWith(".internal") && uri.fragment == null
    }

    fun decode(body: String): List<RadioStation> {
        val array = JSONArray(body)
        return buildList {
            for (i in 0 until minOf(80, array.length())) {
                val row = array.optJSONObject(i) ?: continue
                val url = listOf(row.optString("url_resolved"), row.optString("url")).firstOrNull(::valid) ?: continue
                val name = row.optString("name").trim().take(120)
                if (name.isBlank() || row.optInt("lastcheckok", 1) == 0) continue
                val details = listOf("country","codec").map { row.optString(it).take(60) }.filter(String::isNotBlank).joinToString(" · ")
                add(RadioStation(BrinkFeedParser.stableId(url), name, url, details))
            }
        }.distinctBy { it.id }
    }

    suspend fun search(query: String): List<RadioStation> = withContext(Dispatchers.IO) {
        for (server in listOf("de1", "at1", "nl1")) {
            ensureActive()
            val uri = Uri.parse("https://$server.api.radio-browser.info/json/stations/search").buildUpon()
                .appendQueryParameter("limit","60").appendQueryParameter("hidebroken","true")
                .appendQueryParameter("order","clickcount").appendQueryParameter("reverse","true")
            if (query.isNotBlank()) uri.appendQueryParameter("name", query.trim())
            val connection = URI(uri.toString()).toURL().openConnection() as HttpsURLConnection
            try {
                connection.connectTimeout = 4000
                connection.readTimeout = 6000
                connection.setRequestProperty("User-Agent","Brink Android/1.0")
                if (connection.responseCode != 200) continue
                val text = connection.inputStream.use { BrinkBoundedFeedInputStream(it, 512_000L).reader().readText() }
                return@withContext decode(text)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* try the next directory mirror */ }
            finally { connection.disconnect() }
        }
        throw java.io.IOException("Radio directory unavailable")
    }
}

/** Separate session so an indefinite broadcast never changes the podcast queue, history or resume point. */
@androidx.media3.common.util.UnstableApi
class BrinkRadioService : MediaSessionService() {
    private var radio: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setNotificationId(19287).build())
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setLoadControl(brinkPlaybackLoadControl(BrinkDeviceProfile.from(this).constrained))
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true).build()
        radio = MediaSession.Builder(this, player).setId("brink-radio").build()
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        radio.takeIf { controllerInfo.uid == applicationInfo.uid && !BrinkClosedBeta.expired() }
    override fun onDestroy() {
        radio?.run { player.release(); release() }
        radio = null
        super.onDestroy()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun BrinkRadioSheet(model: BrinkViewModel, state: BrinkState, fromNotification: Boolean = false, dismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var playing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var tuned by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    DisposableEffect(app, retry) {
        var closed = false
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkRadioService::class.java))).buildAsync()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = sync(player)
            fun sync(player: Player) {
                tuned = player.currentMediaItem?.mediaId
                title = player.currentMediaItem?.mediaMetadata?.title?.toString()
                playing = player.playWhenReady
                buffering = player.playbackState == Player.STATE_BUFFERING
                failure = player.playerError != null
            }
        }
        future.addListener({
            if (!closed) try {
                val player = future.get()
                controller = player
                player.addListener(listener)
                listener.sync(player)
            } catch (_: Exception) { failure = true }
        }, ContextCompat.getMainExecutor(app))
        onDispose {
            closed = true
            controller?.removeListener(listener)
            MediaController.releaseFuture(future)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf<String?>(if (fromNotification) null else "") }
    var attempt by remember { mutableIntStateOf(0) }
    val stations by key(search, attempt) {
        produceState<Result<List<RadioStation>>?>(null) {
            val term = search ?: return@produceState
            try { value = Result.success(BrinkStreams.search(term)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { value = Result.failure(e) }
        }
    }
    val live by produceState(emptyList<RadioStation>(), state.followed, state.playbackSettings.liveAlerts) {
        while (isActive && state.playbackSettings.liveAlerts) {
            value = withContext(Dispatchers.IO) { BrinkLiveAlerts.streams(app, state.followed, System.currentTimeMillis()) }
            delay(30000)
        }
    }
    fun tune(station: RadioStation) {
        val player = controller ?: return
        if (model.state.value.playbackRequested) model.togglePlayback()
        failure = false
        player.setMediaItem(MediaItem.Builder().setMediaId(station.id).setUri(station.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(station.name).setArtist(station.detail).build()).build())
        player.prepare()
        player.play()
    }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        keyboard?.hide()
        search = query.trim()
        attempt++
    }
    fun LazyListScope.directory(prefix: String, rows: List<RadioStation>) {
        itemsIndexed(rows, key = { _, row -> prefix + row.id }) { index, row ->
            val current = row.id == tuned
            BrinkListeningRow(row.name, row.detail, index, rows.size,
                leading = {
                    BrinkShapedIcon(if (current) BrinkSymbols.GraphicEq else BrinkSymbols.Headphones,
                        if (current) MaterialShapes.Sunny else MaterialShapes.Cookie6Sided,
                        MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface, size = 44.dp)
                }, selected = current, enabled = controller != null, trailing = {
                    Icon(if (current && playing && !failure) BrinkSymbols.Pause else BrinkSymbols.PlayArrow,
                        stringResource(if (current && playing && !failure) R.string.brink_room_pause else R.string.brink_ui_play_436e61))
                }) {
                if (current && playing && !failure) controller?.pause() else tune(row)
            }
        }
    }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_radio), dismiss, headerIcon = BrinkSymbols.Headphones,
        itemSpacing = BrinkSpacing.space25, fullHeight = true, floatingActions = if (title == null) null else ({
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Icon(BrinkSymbols.GraphicEq, null)
                    Text(title.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failure) Text(stringResource(R.string.brink_radio_failed), style = MaterialTheme.typography.bodyMedium)
                BrinkConnectedRow(2) { i, part ->
                    val pause = playing && !failure
                    FilledTonalButton(onClick = {
                        controller?.let { player ->
                            if (i == 1) { player.stop(); player.clearMediaItems() }
                            else if (pause) player.pause()
                            else {
                                if (model.state.value.playbackRequested) model.togglePlayback()
                                player.seekToDefaultPosition()
                                player.prepare()
                                player.play()
                            }
                        }
                    }, modifier = part.modifier.heightIn(min = 52.dp), shapes = part.buttonShapes, interactionSource = part.source,
                        colors = if (i == 0) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()) {
                        Icon(if (i == 1) BrinkSymbols.Stop else if (pause) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, null)
                        Spacer(Modifier.width(BrinkSpacing.space75))
                        Text(stringResource(when {
                            i == 1 -> R.string.brink_radio_stop
                            pause -> R.string.brink_room_pause
                            else -> R.string.brink_ui_play_436e61
                        }))
                    }
                }
            }
        })) {
        item("directory") {
            Column {
                OutlinedTextField(query, { query = it.take(100) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge, placeholder = { Text(stringResource(R.string.brink_radio_search)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    trailingIcon = { FilledIconButton(onClick = ::submit) {
                        Icon(BrinkSymbols.Search, stringResource(R.string.brink_radio_search))
                    } })
                BrinkListeningHint(stringResource(R.string.brink_radio_help))
                if (controller == null && !failure) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failure && title == null) {
                    BrinkListeningHint(stringResource(R.string.brink_radio_failed))
                    if (controller == null) TextButton({ failure = false; retry++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                }
            }
        }
        if (live.isNotEmpty() && search.isNullOrBlank()) {
            item { Box(Modifier.padding(vertical = BrinkSpacing.space150)) { BrinkSettingsHeading(stringResource(R.string.brink_live_heading)) } }
            directory("live:", live)
        } else if (fromNotification && search == null) item { BrinkListeningHint(stringResource(R.string.brink_live_ended)) }
        when {
            search == null -> item { FilledTonalButton({ search = "" }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_radio_popular))
            } }
            stations == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            stations?.isFailure == true -> item {
                Column {
                    BrinkListeningHint(stringResource(R.string.brink_radio_unavailable))
                    TextButton({ attempt++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                }
            }
            stations?.getOrNull().isNullOrEmpty() -> item { BrinkListeningHint(stringResource(R.string.brink_radio_empty)) }
            else -> {
                item { Box(Modifier.padding(vertical = BrinkSpacing.space150)) {
                    BrinkSettingsHeading(if (search.isNullOrEmpty()) stringResource(R.string.brink_radio_top)
                        else stringResource(R.string.brink_radio_results, search.orEmpty()))
                } }
                directory("station:", stations?.getOrNull().orEmpty())
            }
        }
    }
}
