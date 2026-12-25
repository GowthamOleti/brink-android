@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.material3.ButtonDefaults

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

class MainActivity : ComponentActivity() {
    private val desktopShortcuts = BrinkDesktopShortcuts()
    private var pendingLaunch by mutableStateOf<BrinkShortcutRequest?>(null)
    private var pendingLive by mutableStateOf(false)
    private var pendingImport by mutableStateOf<android.net.Uri?>(null)
    /** An opened "Share shows" link (trybrink.app/list#…); the list lives in the link itself. */
    private var pendingShowList by mutableStateOf<String?>(null)
    private var pictureInPicture by mutableStateOf(false)
    private val model: BrinkViewModel by viewModels()
    private val appleAccess: BrinkAppleAccessViewModel by viewModels()
    private val supportsPictureInPicture by lazy {
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    private data class VideoWindow(val eligible: Boolean, val width: Int, val height: Int)
    private fun videoWindow() = model.state.value.let { VideoWindow(it.youtubePlayback == null &&
        it.videoVisible && it.playing && !it.playbackSettings.videoAsAudio &&
        it.videoWidth > 0 && it.videoHeight > 0, it.videoWidth, it.videoHeight) }
    private fun pipParams(window: VideoWindow): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        if (window.width > 0 && window.height > 0) {
            // Android rejects ratios outside roughly 1:2.39 – 2.39:1.
            val ratio = (window.width.toFloat() / window.height).coerceIn(.42f, 2.38f)
            setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        if (window.eligible) {
            model.videoBounds()?.let { setSourceRectHint(it) }
            if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(true)
        }
    }.build()
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(BrinkAppLanguages.wrap(newBase)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BrinkArtworkSwatchStore.warm(this)
        BrinkAppLanguages.migrateLegacySelection(this)
        pendingLaunch = if (savedInstanceState == null) parseLaunch(intent)
            else BrinkLaunchRequestState.restore(savedInstanceState)
        pendingLive = savedInstanceState?.getBoolean("brink.live") ?: (intent.action == BrinkLiveAlerts.OPEN)
        pendingImport = if (savedInstanceState == null) BrinkIncomingPodcastLists.parse(intent)
            else savedInstanceState.getString("brink.pendingOpml")?.let(android.net.Uri::parse)?.takeIf { it.scheme == "content" }
        pendingShowList = if (savedInstanceState == null) BrinkIncomingShowLists.parse(intent)
            else savedInstanceState.getString("brink.pendingShowList")?.takeIf(BrinkShowListLink::isShowListLink)
        handleAppleSignInReturn(intent)
        enableEdgeToEdge()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeVisible() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { BrinkGoogleSync.observe(application, model) } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { runCatching { BrinkGoogleSyncRenewal.renewIfDue(this@MainActivity) } } }
        if (Build.VERSION.SDK_INT >= 31 && supportsPictureInPicture) lifecycleScope.launch {
            model.state.map { videoWindow() }.distinctUntilChanged().collect { setPictureInPictureParams(pipParams(it)) }
        }
        if (Build.VERSION.SDK_INT >= 37) observeEpisodeHandoff()
        setContent {
            var betaExpired by remember { mutableStateOf(BrinkClosedBeta.expired()) }
            if (BrinkClosedBeta.enabled) androidx.compose.runtime.LaunchedEffect(Unit) {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    BrinkClosedBeta.awaitExpiry()
                    betaExpired = true
                }
            }
            if (betaExpired) {
                val export = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
                ) { uri -> uri?.let(model::exportBackup) }
                androidx.compose.material3.MaterialTheme(colorScheme = monochromeColors(false)) {
                    androidx.compose.material3.Surface {
                        androidx.compose.foundation.layout.Column(
                            modifier = androidx.compose.ui.Modifier.fillMaxSize().safeDrawingPadding().padding(BrinkSpacing.space300),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(BrinkSpacing.space200, androidx.compose.ui.Alignment.CenterVertically)
                        ) {
                            androidx.compose.material3.Text(getString(R.string.brink_closed_beta_ended), style = androidx.compose.material3.MaterialTheme.typography.headlineMedium)
                            androidx.compose.material3.Text(getString(R.string.brink_closed_beta_update))
                            androidx.compose.material3.Button(shapes = ButtonDefaults.shapes(), onClick = { openBrinkLink(this@MainActivity, "https://play.google.com/store/apps/details?id=com.brinkpod.app") }) {
                                androidx.compose.material3.Text(getString(R.string.brink_closed_beta_open_play))
                            }
                            androidx.compose.material3.TextButton(shapes = ButtonDefaults.shapes(), onClick = { export.launch("Brink Library.json") }) {
                                androidx.compose.material3.Text(getString(R.string.brink_closed_beta_export))
                            }
                        }
                    }
                }
                return@setContent
            }
            val state by model.state.collectAsStateWithLifecycle()
            val foldFlow = remember {
                WindowInfoTracker.getOrCreate(this@MainActivity).windowLayoutInfo(this@MainActivity).map { info ->
                    info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull {
                        it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
                    }
                }.catch { emit(null) }.distinctUntilChanged()
            }
            val fold by foldFlow.collectAsStateWithLifecycle(initialValue = null)
            // Phones draw the app straight into the window; the Android XR build hosts it in a spatial panel.
            brinkWindowHost {
            CompositionLocalProvider(LocalBrinkFoldingFeature provides fold, LocalBrinkDesktopShortcuts provides desktopShortcuts) {
                BrinkApp(model, pendingLaunch, pictureInPicture) { consumed ->
                    if (pendingLaunch?.token == consumed) pendingLaunch = null
                }
                if (pendingLive) androidx.compose.material3.MaterialTheme(colorScheme = monochromeColors(BRINK_DARK_MODE_AVAILABLE && androidx.compose.foundation.isSystemInDarkTheme())) {
                    BrinkRadioSheet(model, state, fromNotification = true) { pendingLive = false }
                }
                pendingImport?.let { uri -> androidx.compose.material3.MaterialTheme(colorScheme = monochromeColors(BRINK_DARK_MODE_AVAILABLE && androidx.compose.foundation.isSystemInDarkTheme())) {
                    BrinkIncomingPodcastList(uri, state, model) { pendingImport = null }
                } }
                pendingShowList?.let { link -> androidx.compose.material3.MaterialTheme(colorScheme = monochromeColors(BRINK_DARK_MODE_AVAILABLE && androidx.compose.foundation.isSystemInDarkTheme())) {
                    BrinkSharedShowListSheet(link, state, model) { pendingShowList = null }
                } }
            }
            }
        }
    }
    override fun onKeyShortcut(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (!pictureInPicture && pendingImport == null && hasWindowFocus()) {
            val command = BrinkDesktopCommand.from(event)
            if (command != null && desktopShortcuts.route?.invoke(command) == true) return true
        }
        return super.onKeyShortcut(keyCode, event)
    }
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (BrinkDesktopPlayback.isPlayPause(event) && !pictureInPicture && pendingImport == null &&
            desktopShortcuts.route != null) {
            val state = model.state.value
            if (state.loaded && !state.restoring && state.current != null) { model.togglePlayback(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?,
        menu: android.view.Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        if (desktopShortcuts.route != null && !pictureInPicture && pendingImport == null) {
            val shortcuts = BrinkDesktopCommand.entries.map {
                android.view.KeyboardShortcutInfo(getString(it.label), it.keyCode, android.view.KeyEvent.META_CTRL_ON)
            } + android.view.KeyboardShortcutInfo(getString(BrinkDesktopPlayback.label), android.view.KeyEvent.KEYCODE_SPACE, 0)
            data?.add(android.view.KeyboardShortcutGroup(getString(R.string.app_name), shortcuts))
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == BrinkLiveAlerts.OPEN) pendingLive = true
        pendingLaunch = parseLaunch(intent)
        pendingImport = BrinkIncomingPodcastLists.parse(intent)
        BrinkIncomingShowLists.parse(intent)?.let { pendingShowList = it }
        handleAppleSignInReturn(intent)
    }
    private fun handleAppleSignInReturn(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW && intent.dataString == "brink://apple-sign-in") {
            appleAccess.refresh(pendingSignInOnly = true)
        }
    }

    private fun parseLaunch(intent: Intent): BrinkShortcutRequest? = BrinkExternalLaunchIntents.parse(intent)?.also {
        if (intent.action == BrinkLauncherShortcuts.ACTION && it.target == BrinkShortcutTarget.Resume) {
            BrinkLauncherShortcuts.reportResume(this)
        }
    }
        ?: if (Build.VERSION.SDK_INT >= 37) BrinkEpisodeHandoff.parse(intent) else null

    @androidx.annotation.RequiresApi(37)
    private fun observeEpisodeHandoff() {
        val params = android.app.HandoffActivityParams.Builder().setAllowHandoffWithoutPackageInstalled(false).build()
        lifecycleScope.launch {
            model.state.map(BrinkEpisodeHandoff::eligible).distinctUntilChanged().collect { enabled ->
                setHandoffEnabled(enabled, params)
            }
        }
    }

    @androidx.annotation.RequiresApi(37)
    override fun onHandoffActivityDataRequested(requestInfo: android.app.HandoffActivityDataRequestInfo): android.app.HandoffActivityData? {
        val state = model.state.value
        val episode = state.current?.takeIf { BrinkEpisodeHandoff.eligible(state) && !BrinkStorage.restoring } ?: return null
        // Use MainActivity even when the current launcher icon is an activity alias.
        return BrinkEpisodeHandoff.data(android.content.ComponentName(this, MainActivity::class.java),
            episode.id, model.transcriptPlaybackPosition(episode.id))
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
    override fun onStop() {
        super.onStop()
        val app = applicationContext
        BrinkGoogleSync.syncSoon(app)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { BrinkEngage.publish(app) }
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture = isInPictureInPictureMode
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("brink.live", pendingLive)
        pendingImport?.let { outState.putString("brink.pendingOpml", it.toString()) }
        pendingShowList?.let { outState.putString("brink.pendingShowList", it) }
        BrinkLaunchRequestState.save(this, outState, pendingLaunch)
        super.onSaveInstanceState(outState)
    }
}
