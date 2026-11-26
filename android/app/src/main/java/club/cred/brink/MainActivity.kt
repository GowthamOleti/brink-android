package club.cred.brink

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

class MainActivity : ComponentActivity() {
    private var pendingLaunch by mutableStateOf<BrinkShortcutRequest?>(null)
    private var pendingImport by mutableStateOf<android.net.Uri?>(null)
    private var pictureInPicture by mutableStateOf(false)
    private val model: BrinkViewModel by viewModels()
    private val supportsPictureInPicture by lazy {
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    private data class VideoWindow(val eligible: Boolean, val width: Int, val height: Int)
    private fun videoWindow() = model.state.value.let { VideoWindow(it.videoVisible && it.playing && !it.playbackSettings.videoAsAudio &&
        it.videoWidth > 0 && it.videoHeight > 0, it.videoWidth, it.videoHeight) }
    private fun pipParams(window: VideoWindow): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        if (window.width > 0 && window.height > 0) {
            // Android rejects ratios outside roughly 1:2.39 – 2.39:1.
            val ratio = (window.width.toFloat() / window.height).coerceIn(.42f, 2.38f)
            setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(window.eligible)
    }.build()
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(BrinkAppLanguages.wrap(newBase)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingLaunch = if (savedInstanceState == null) BrinkExternalLaunchIntents.parse(intent)
            else BrinkLaunchRequestState.restore(savedInstanceState)
        pendingImport = if (savedInstanceState == null) BrinkIncomingPodcastLists.parse(intent)
            else savedInstanceState.getString("brink.pendingOpml")?.let(android.net.Uri::parse)?.takeIf { it.scheme == "content" }
        enableEdgeToEdge()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeVisible() } }
        if (Build.VERSION.SDK_INT >= 31 && supportsPictureInPicture) lifecycleScope.launch {
            model.state.map { videoWindow() }.distinctUntilChanged().collect { setPictureInPictureParams(pipParams(it)) }
        }
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val foldFlow = remember {
                WindowInfoTracker.getOrCreate(this@MainActivity).windowLayoutInfo(this@MainActivity).map { info ->
                    info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull {
                        it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
                    }
                }.catch { emit(null) }.distinctUntilChanged()
            }
            val fold by foldFlow.collectAsStateWithLifecycle(initialValue = null)
            CompositionLocalProvider(LocalBrinkFoldingFeature provides fold) {
                BrinkApp(model, pendingLaunch, pictureInPicture) { consumed ->
                    if (pendingLaunch?.token == consumed) pendingLaunch = null
                }
                pendingImport?.let { uri -> androidx.compose.material3.MaterialTheme(colorScheme = monochromeColors(androidx.compose.foundation.isSystemInDarkTheme())) {
                    BrinkIncomingPodcastList(uri, state, model) { pendingImport = null }
                } }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingLaunch = BrinkExternalLaunchIntents.parse(intent)
        pendingImport = BrinkIncomingPodcastLists.parse(intent)
    }
    /** Before Android 12, the activity enters PiP when the user leaves visible video. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val window = videoWindow()
        if (window.eligible && Build.VERSION.SDK_INT < 31 && supportsPictureInPicture)
            runCatching { enterPictureInPictureMode(pipParams(window)) }
    }
    override fun onStart() { super.onStart(); BrinkReviewPrompt.maybeAsk(this) }
    /** Refresh "Continue listening" on Android surfaces whenever Brink leaves the foreground. */
    override fun onStop() { super.onStop(); val app = applicationContext; lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { BrinkEngage.publish(app) } }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture = isInPictureInPictureMode
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingImport?.let { outState.putString("brink.pendingOpml", it.toString()) }
        BrinkLaunchRequestState.save(this, outState, pendingLaunch)
        super.onSaveInstanceState(outState)
    }
}
