@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject

/** Listening progress is saved this often while a video plays, and whenever it pauses, ends or closes. */
private const val YOUTUBE_SAVE_INTERVAL_MS = 15_000L
private const val YOUTUBE_STATE_UNSTARTED = -1
private const val YOUTUBE_STATE_ENDED = 0
private const val YOUTUBE_STATE_PLAYING = 1
private const val YOUTUBE_STATE_BUFFERING = 3

/**
 * The open YouTube episode's transport, read by the regular player screen in place of the audio player's state. The
 * player's controls (play/pause, skip, scrubber, chapters, speed) reach the embed through [BrinkViewModel], which
 * forwards them here while a YouTube episode is open. Main thread only.
 */
@Stable
internal class BrinkYouTubeSession(val playback: BrinkYouTubePlayback) {
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var ended by mutableStateOf(false); private set
    var durationMs by mutableLongStateOf((playback.episode.durationSeconds * 1000L).coerceAtLeast(0)); private set
    var speed by mutableFloatStateOf(playback.speed.coerceIn(.25f, 2f)); private set
    var failed by mutableStateOf(false)
    /** Provided as [LocalBrinkPlaybackPosition] so only the leaves that draw time recompose on ticks. */
    val position = mutableLongStateOf(playback.startMs)
    /** Runs JavaScript in the embed; set while its WebView exists. */
    internal var script: ((String) -> Unit)? = null

    fun toggle() { if (playing || buffering && !ended) pause() else play() }
    fun play() { script?.invoke("window.brinkPlay && window.brinkPlay()") }
    fun pause() { script?.invoke("window.brinkPause && window.brinkPause()") }
    fun seek(positionMs: Long) {
        val target = positionMs.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        position.longValue = target
        script?.invoke("window.brinkSeek && window.brinkSeek(${target / 1000.0})")
    }
    fun setRate(rate: Float) {
        val clamped = rate.coerceIn(.25f, 2f)
        if (clamped == speed) return
        speed = clamped
        script?.invoke("window.brinkRate && window.brinkRate($clamped)")
    }

    internal fun report(timeSeconds: Double, durationSeconds: Double, state: Int?) {
        if (!timeSeconds.isNaN() && timeSeconds >= 0) position.longValue = (timeSeconds * 1000).toLong()
        if (!durationSeconds.isNaN() && durationSeconds > 0) durationMs = (durationSeconds * 1000).toLong()
        if (state != null) {
            playing = state == YOUTUBE_STATE_PLAYING
            buffering = state == YOUTUBE_STATE_BUFFERING || state == YOUTUBE_STATE_UNSTARTED
            ended = state == YOUTUBE_STATE_ENDED
        }
    }
}

/**
 * A YouTube episode on the regular player screen, with YouTube's embedded player (the IFrame API in a WebView) where
 * the artwork goes. YouTube's terms allow its videos only in its own player and only while it is on screen, so it
 * pauses when Brink leaves the foreground or the embed leaves the screen, and has no media notification. Progress and
 * history are saved through the same listening store as audio.
 */
@Composable
internal fun BrinkYouTubePlayerHost(session: BrinkYouTubeSession, model: BrinkViewModel,
    content: @Composable (embed: @Composable (Modifier) -> Unit) -> Unit) {
    val playback = session.playback
    val episode = playback.episode
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tracker = remember(session) { BrinkYouTubeProgressTracker(playback.startMs) { position, elapsed, completed ->
        model.recordYouTubeProgress(episode.id, position, elapsed, completed)
    } }
    val webView = remember(session) {
        createYouTubeWebView(context, playback, onReport = { time, duration, state ->
            session.report(time, duration, state); tracker.report(time, duration, state)
        }, onError = { session.failed = true })
    }
    DisposableEffect(session, lifecycle) {
        session.script = { js -> webView.evaluateJavascript(js, null) }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> { session.pause(); webView.onPause(); tracker.flush() }
                Lifecycle.Event.ON_RESUME -> webView.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            tracker.flush()
            session.script = null
            webView.apply { stopLoading(); loadUrl("about:blank"); removeJavascriptInterface(BRIDGE); destroy() }
        }
    }
    content { modifier -> BrinkYouTubeEmbed(session, webView, modifier) }
}

/** The embed in the artwork slot. Leaving the screen (transcript, a narrow layout swap) pauses it. */
@Composable
private fun BrinkYouTubeEmbed(session: BrinkYouTubeSession, webView: WebView, modifier: Modifier) {
    val context = LocalContext.current
    val videoLabel = stringResource(R.string.brink_player_episode_video)
    Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Color.Black)
        .semantics { contentDescription = videoLabel }, contentAlignment = Alignment.Center) {
        if (session.failed) Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150), modifier = Modifier.padding(BrinkSpacing.space300)) {
            Text(stringResource(R.string.brink_youtube_player_error), color = Color.White, style = MaterialTheme.typography.bodyLarge)
            FilledTonalButton(onClick = { openBrinkLink(context, BrinkYouTubeFeedUrl.watchUrl(session.playback.videoId)) },
                shapes = ButtonDefaults.shapes()) {
                Icon(BrinkSymbols.OpenInNew, null)
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_youtube_player_open_app))
            }
        // The slot can compose twice for a moment (a relayout, a transition), so each copy owns a container and the
        // newest takes the WebView. Releasing an older copy must not pull the WebView out of the newer one.
        } else AndroidView(modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                FrameLayout(viewContext).apply {
                    setBackgroundColor(AndroidColor.BLACK)
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            },
            onRelease = { container ->
                if (webView.parent === container) { session.pause(); container.removeView(webView) }
            })
    }
}

private const val BRIDGE = "BrinkYouTube"

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
private fun createYouTubeWebView(context: android.content.Context, playback: BrinkYouTubePlayback,
    onReport: (time: Double, duration: Double, state: Int?) -> Unit, onError: () -> Unit): WebView {
    val main = Handler(Looper.getMainLooper())
    return WebView(context).apply {
        setBackgroundColor(AndroidColor.BLACK)
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // The page is Brink's own; only the player iframe and its scripts load. Any link out (the YouTube logo, a
        // channel name) opens in the YouTube app or browser instead of replacing the player.
        webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                android.util.Log.d("BrinkYouTube", "${message.message()} (${message.sourceId()}:${message.lineNumber()})"); return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                openBrinkLink(view.context, request.url.toString())
                return true
            }
        }
        addJavascriptInterface(object {
            @JavascriptInterface fun post(message: String) {
                val json = runCatching { JSONObject(message) }.getOrNull() ?: return
                main.post {
                    if (json.has("error")) onError()
                    onReport(json.optDouble("time", Double.NaN), json.optDouble("duration", Double.NaN),
                        if (json.has("state")) json.optInt("state") else null)
                }
            }
        }, BRIDGE)
        // An https base gives the embed a referrer, which YouTube requires (error 152/153 without one), as on iOS.
        loadDataWithBaseURL("https://${context.packageName}/", youTubeEmbedHtml(playback), "text/html", "utf-8", null)
    }
}

internal fun youTubeEmbedHtml(playback: BrinkYouTubePlayback): String {
    val videoId = JSONObject.quote(playback.videoId)
    val start = playback.startMs / 1000.0
    val rate = playback.speed.coerceIn(.25f, 2f)
    return """
        <!doctype html>
        <html><head>
          <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
          <meta name="referrer" content="strict-origin-when-cross-origin">
          <style>html,body,#player{margin:0;padding:0;height:100%;width:100%;background:#000;overflow:hidden}
            iframe{border:0;display:block;position:absolute;top:0;left:0;width:100%;height:100%}</style>
        </head><body>
          <div id="player"></div>
          <script>
            var brinkPlayer = null;
            function brinkPost(extra) {
              var payload = Object.assign({}, extra || {});
              if (brinkPlayer && typeof brinkPlayer.getCurrentTime === 'function') {
                payload.time = brinkPlayer.getCurrentTime() || 0;
                payload.duration = brinkPlayer.getDuration() || 0;
              }
              $BRIDGE.post(JSON.stringify(payload));
            }
            function onYouTubeIframeAPIReady() {
              brinkPlayer = new YT.Player('player', {
                videoId: $videoId,
                // Brink's player controls drive the video, so YouTube's own control bar is hidden.
                playerVars: { controls: 0, disablekb: 1, fs: 0, playsinline: 1, rel: 0, iv_load_policy: 3, cc_load_policy: 0 },
                events: {
                  onReady: function(event) {
                    if ($start > 1) event.target.seekTo($start, true);
                    try { event.target.setPlaybackRate($rate); } catch (e) {}
                    event.target.playVideo();
                    var last = null;
                    setInterval(function() {
                      var moving = typeof brinkPlayer.getPlayerState === 'function'
                        && [YT.PlayerState.PLAYING, YT.PlayerState.BUFFERING].indexOf(brinkPlayer.getPlayerState()) >= 0;
                      var polled = (brinkPlayer.getCurrentTime() || 0) + '/' + (brinkPlayer.getDuration() || 0);
                      if (!moving && polled === last) return;
                      last = polled;
                      brinkPost({});
                    }, 1000);
                  },
                  onError: function(event) { brinkPost({ error: event.data }); },
                  onStateChange: function(event) { brinkPost({ state: event.data }); }
                }
              });
            }
            window.brinkPause = function() { if (brinkPlayer && brinkPlayer.pauseVideo) brinkPlayer.pauseVideo(); };
            window.brinkPlay = function() { if (brinkPlayer && brinkPlayer.playVideo) brinkPlayer.playVideo(); };
            window.brinkSeek = function(seconds) {
              if (brinkPlayer && brinkPlayer.seekTo) { brinkPlayer.seekTo(seconds, true); brinkPost({}); }
            };
            window.brinkRate = function(rate) {
              if (brinkPlayer && brinkPlayer.setPlaybackRate) { try { brinkPlayer.setPlaybackRate(rate); } catch (e) {} }
            };
          </script>
          <script async src="https://www.youtube.com/iframe_api"></script>
        </body></html>
    """.trimIndent()
}

/**
 * Turns the player's position reports into listening progress: a save every [YOUTUBE_SAVE_INTERVAL_MS] while playing
 * and on pause, end or close. Listening time counts only real playback, capped by wall-clock time since the last report,
 * so seeking forward is not counted as listening.
 */
internal class BrinkYouTubeProgressTracker(startMs: Long, private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val save: (positionMs: Long, elapsedMs: Long, completed: Boolean) -> Unit) {
    private var positionMs = startMs
    private var durationMs = 0L
    private var playing = false
    private var lastReportAt = -1L
    private var unsavedElapsedMs = 0L
    private var lastSaveAt = clock()
    private var dirty = false
    private var completed = false

    fun report(timeSeconds: Double, durationSeconds: Double, state: Int?) {
        val now = clock()
        if (!timeSeconds.isNaN() && timeSeconds >= 0) {
            val position = (timeSeconds * 1000).toLong()
            if (playing && lastReportAt >= 0) {
                val advanced = position - positionMs
                if (advanced > 0) unsavedElapsedMs += minOf(advanced, now - lastReportAt)
            }
            if (position != positionMs) dirty = true
            positionMs = position
        }
        if (!durationSeconds.isNaN() && durationSeconds > 0) durationMs = (durationSeconds * 1000).toLong()
        lastReportAt = now
        when (state) {
            YOUTUBE_STATE_PLAYING -> playing = true
            YOUTUBE_STATE_ENDED -> {
                playing = false
                if (!completed) {
                    completed = true
                    save(if (durationMs > 0) durationMs else positionMs, unsavedElapsedMs, true)
                    unsavedElapsedMs = 0; dirty = false; lastSaveAt = now
                }
                return
            }
            null -> Unit
            else -> { playing = false; flush(); return }
        }
        if (dirty && now - lastSaveAt >= YOUTUBE_SAVE_INTERVAL_MS) flush()
    }

    fun flush() {
        if (completed || (!dirty && unsavedElapsedMs == 0L)) return
        save(positionMs, unsavedElapsedMs, false)
        unsavedElapsedMs = 0; dirty = false; lastSaveAt = clock()
    }
}
