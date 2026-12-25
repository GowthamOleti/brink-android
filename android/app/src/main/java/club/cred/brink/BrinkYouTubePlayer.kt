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
internal const val YOUTUBE_LOAD_RETRY_MS = 10_000L
internal const val YOUTUBE_FIRST_BUFFER_RETRY_MS = 5_000L
private const val YOUTUBE_PROGRESS_THRESHOLD_MS = 500L
internal const val YOUTUBE_STATE_UNSTARTED = -1
internal const val YOUTUBE_STATE_ENDED = 0
internal const val YOUTUBE_STATE_PLAYING = 1
internal const val YOUTUBE_STATE_BUFFERING = 3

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
    var pageGeneration by mutableLongStateOf(1L); private set
    var ready by mutableStateOf(false); private set
    var hasPlayedOnPage by mutableStateOf(false); private set
    var wantsPlayback by mutableStateOf(true); private set
    var startupProgressSeen by mutableStateOf(false); private set
    internal var automaticRetryUsed: Boolean = false; private set
    private var startCheckPositionMs: Long = playback.startMs
    private var furthestStartupPositionMs: Long = playback.startMs
    /** Provided as [LocalBrinkPlaybackPosition] so only the leaves that draw time recompose on ticks. */
    val position = mutableLongStateOf(playback.startMs)
    /** Runs JavaScript in the embed; set while its WebView exists. */
    internal var script: ((String) -> Unit)? = null
    /** Reloads the embed page for a new generation; set while its WebView exists. */
    internal var onReload: ((generation: Long, startMs: Long, speed: Float, autoplay: Boolean) -> Unit)? = null

    fun toggle() { if (playing || (buffering && wantsPlayback && !ended)) pause() else play() }
    fun play() {
        wantsPlayback = true
        if (failed) { retry(); return }
        script?.invoke("window.brinkPlay && window.brinkPlay()")
    }
    fun pause() {
        wantsPlayback = false
        script?.invoke("window.brinkPause && window.brinkPause()")
    }
    fun seek(positionMs: Long) {
        val target = positionMs.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        position.longValue = target
        if (!hasPlayedOnPage) {
            startCheckPositionMs = target
            furthestStartupPositionMs = target
        }
        script?.invoke("window.brinkSeek && window.brinkSeek(${target / 1000.0})")
    }
    fun setRate(rate: Float) {
        val clamped = rate.coerceIn(.25f, 2f)
        if (clamped == speed) return
        speed = clamped
        script?.invoke("window.brinkRate && window.brinkRate($clamped)")
    }

    /** Manual user retry: resets the automatic retry budget and reloads from the current position. */
    fun retry() {
        failed = false
        automaticRetryUsed = false
        ready = false
        hasPlayedOnPage = false
        startupProgressSeen = false
        buffering = true
        playing = false
        ended = false
        wantsPlayback = true
        pageGeneration += 1L
        startCheckPositionMs = position.longValue
        furthestStartupPositionMs = position.longValue
        onReload?.invoke(pageGeneration, position.longValue, speed, true)
    }

    internal fun noteStartupProgress(generation: Long) {
        if (generation != pageGeneration) return
        startupProgressSeen = true
    }

    internal fun noteReady(generation: Long) {
        if (generation != pageGeneration) return
        ready = true
        startCheckPositionMs = position.longValue
        furthestStartupPositionMs = position.longValue
        if (!wantsPlayback) script?.invoke("window.brinkPause && window.brinkPause()")
    }

    internal fun report(timeSeconds: Double, durationSeconds: Double, state: Int?, generation: Long = pageGeneration) {
        if (generation != pageGeneration) return
        if (!timeSeconds.isNaN() && timeSeconds >= 0) {
            val pos = (timeSeconds * 1000).toLong()
            position.longValue = pos
            if (!hasPlayedOnPage && pos > furthestStartupPositionMs) furthestStartupPositionMs = pos
        }
        if (!durationSeconds.isNaN() && durationSeconds > 0) durationMs = (durationSeconds * 1000).toLong()
        if (state == YOUTUBE_STATE_PLAYING) {
            hasPlayedOnPage = true
            ready = true
            automaticRetryUsed = false
            failed = false
        }
        if (state != null) {
            playing = state == YOUTUBE_STATE_PLAYING
            buffering = state == YOUTUBE_STATE_BUFFERING || state == YOUTUBE_STATE_UNSTARTED
            ended = state == YOUTUBE_STATE_ENDED
        }
    }

    internal fun reportError(generation: Long = pageGeneration) {
        if (generation != pageGeneration) return
        failed = true
        playing = false
        buffering = false
    }

    internal fun onLoadTimeout(generation: Long, visible: Boolean): Boolean {
        if (generation != pageGeneration || !visible || ready || failed || !wantsPlayback) return false
        return attemptAutomaticRetry()
    }

    internal fun onFirstBufferTimeout(generation: Long, visible: Boolean): Boolean {
        if (generation != pageGeneration || !visible || !ready || !buffering || hasPlayedOnPage || playing ||
            !wantsPlayback || ended || failed) return false
        if (furthestStartupPositionMs > startCheckPositionMs + YOUTUBE_PROGRESS_THRESHOLD_MS) return false
        return attemptAutomaticRetry()
    }

    private fun attemptAutomaticRetry(): Boolean {
        if (!automaticRetryUsed) {
            automaticRetryUsed = true
            pageGeneration += 1L
            ready = false
            hasPlayedOnPage = false
            startupProgressSeen = false
            buffering = true
            playing = false
            startCheckPositionMs = position.longValue
            furthestStartupPositionMs = position.longValue
            onReload?.invoke(pageGeneration, position.longValue, speed, wantsPlayback)
            return true
        }
        failed = true
        buffering = false
        playing = false
        return false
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
    var visible by remember(session) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val tracker = remember(session) { BrinkYouTubeProgressTracker(playback.startMs) { position, elapsed, completed ->
        model.recordYouTubeProgress(episode.id, position, elapsed, completed)
    } }
    val webView = remember(session) {
        createYouTubeWebView(context, session) { time, duration, state, gen ->
            if (gen == session.pageGeneration) tracker.report(time, duration, state)
        }
    }
    LaunchedEffect(session, session.pageGeneration, visible, session.ready, session.wantsPlayback, session.failed) {
        if (visible && !session.ready && !session.failed && session.wantsPlayback) {
            val gen = session.pageGeneration
            kotlinx.coroutines.delay(YOUTUBE_LOAD_RETRY_MS)
            session.onLoadTimeout(gen, visible)
        }
    }
    LaunchedEffect(session, session.pageGeneration, visible, session.ready, session.buffering,
        session.hasPlayedOnPage, session.wantsPlayback, session.failed) {
        if (visible && session.ready && session.buffering && !session.hasPlayedOnPage &&
            session.wantsPlayback && !session.failed) {
            val gen = session.pageGeneration
            kotlinx.coroutines.delay(YOUTUBE_FIRST_BUFFER_RETRY_MS)
            session.onFirstBufferTimeout(gen, visible)
        }
    }
    DisposableEffect(session, lifecycle) {
        session.script = { js -> webView.evaluateJavascript(js, null) }
        session.onReload = { gen, startMs, rate, autoplay ->
            webView.stopLoading()
            webView.loadDataWithBaseURL("https://${context.packageName}/",
                youTubeEmbedHtml(playback, gen, startMs, rate, autoplay), "text/html", "utf-8", null)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> { visible = false; session.pause(); webView.onPause(); tracker.flush() }
                Lifecycle.Event.ON_RESUME -> { visible = true; webView.onResume() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            tracker.flush()
            session.script = null
            session.onReload = null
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
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                FilledTonalButton(onClick = session::retry, shapes = ButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.Refresh, null)
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_ui_retry_942087))
                }
                OutlinedButton(onClick = { openBrinkLink(context, BrinkYouTubeFeedUrl.watchUrl(session.playback.videoId)) },
                    shapes = ButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.OpenInNew, null, tint = Color.White)
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_youtube_player_open_app), color = Color.White)
                }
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
private fun createYouTubeWebView(context: android.content.Context, session: BrinkYouTubeSession,
    onReport: (time: Double, duration: Double, state: Int?, gen: Long) -> Unit): WebView {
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
                if (BuildConfig.DEBUG) android.util.Log.d("BrinkYouTube", "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                return true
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
                val gen = json.optLong("gen", -1L)
                main.post {
                    if (gen != session.pageGeneration) return@post
                    if (json.optBoolean("startupProgress")) {
                        session.noteStartupProgress(gen)
                        return@post
                    }
                    if (json.optBoolean("ready")) {
                        session.noteReady(gen)
                        return@post
                    }
                    if (json.has("error")) session.reportError(gen)
                    val time = json.optDouble("time", Double.NaN)
                    val duration = json.optDouble("duration", Double.NaN)
                    val state = if (json.has("state")) json.optInt("state") else null
                    session.report(time, duration, state, gen)
                    onReport(time, duration, state, gen)
                }
            }
        }, BRIDGE)
        // An https base gives the embed a referrer, which YouTube requires (error 152/153 without one), as on iOS.
        loadDataWithBaseURL("https://${context.packageName}/",
            youTubeEmbedHtml(session.playback, session.pageGeneration, session.position.longValue, session.speed, session.wantsPlayback),
            "text/html", "utf-8", null)
    }
}

internal fun youTubeEmbedHtml(playback: BrinkYouTubePlayback, generation: Long = 1L,
    startMs: Long = playback.startMs, speed: Float = playback.speed, autoplay: Boolean = true): String {
    val videoId = JSONObject.quote(playback.videoId)
    val start = startMs / 1000.0
    val rate = speed.coerceIn(.25f, 2f)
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
            var brinkGeneration = $generation;
            var brinkDidReportReady = false;
            var brinkReportedProgress = false;
            function brinkPost(extra) {
              var payload = Object.assign({ gen: brinkGeneration }, extra || {});
              if (brinkPlayer && typeof brinkPlayer.getCurrentTime === 'function') {
                payload.time = brinkPlayer.getCurrentTime() || 0;
                payload.duration = brinkPlayer.getDuration() || 0;
              }
              $BRIDGE.post(JSON.stringify(payload));
            }
            function brinkNoteStartupProgress() {
              if (brinkReportedProgress || brinkDidReportReady) return;
              brinkReportedProgress = true;
              brinkPost({ startupProgress: true });
            }
            function onYouTubeIframeAPIReady() {
              brinkPlayer = new YT.Player('player', {
                videoId: $videoId,
                // Brink's player controls drive the video, so YouTube's own control bar is hidden.
                playerVars: { controls: 0, disablekb: 1, fs: 0, playsinline: 1, rel: 0, iv_load_policy: 3, cc_load_policy: 0 },
                events: {
                  onReady: function(event) {
                    brinkDidReportReady = true;
                    brinkPost({ ready: true });
                    if ($start > 1) event.target.seekTo($start, true);
                    try { event.target.setPlaybackRate($rate); } catch (e) {}
                    if ($autoplay) event.target.playVideo();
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
          <script async src="https://www.youtube.com/iframe_api" onload="brinkNoteStartupProgress()"></script>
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
