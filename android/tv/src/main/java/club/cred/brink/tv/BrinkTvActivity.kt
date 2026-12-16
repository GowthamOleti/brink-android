package club.cred.brink.tv

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import club.cred.brink.BrinkGoogleAuthorizationHost
import club.cred.brink.BrinkViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val TvStackSaver = listSaver<SnapshotStateList<TvRoute>, String>(
    save = { TvRouteState.encode(it) },
    restore = { TvRouteState.decode(it).toMutableStateList() },
)

/**
 * Leanback entry point. It hosts the phone's BrinkViewModel, so playback goes through the same
 * MediaController → BrinkPlaybackService session, and library/queue/progress writes use the
 * same ordered persistence and Google sync as the phone app.
 */
class BrinkTvActivity : ComponentActivity() {
    private var launch by mutableStateOf<TvLaunch?>(null)
    private val model: BrinkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) launch = BrinkTvLaunch.parse(intent)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeVisible() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) {
            club.cred.brink.BrinkGoogleSyncRenewal.renewIfDue(this@BrinkTvActivity)
        } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { club.cred.brink.BrinkGoogleSync.observe(application, model) } }
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val stack = rememberSaveable(saver = TvStackSaver) { mutableStateListOf<TvRoute>(TvRoute.Home) }
            var searchQuery by rememberSaveable { mutableStateOf("") }
            val pending = launch
            // Voice playback waits for the library and the session; every other launch opens a page at once.
            val ready = pending !is TvLaunch.VoicePlay && pending !is TvLaunch.Link || (state.loaded && state.connected)
            LaunchedEffect(pending, ready) {
                if (pending == null || !ready) return@LaunchedEffect
                launch = null
                when (pending) {
                    is TvLaunch.Open -> TvTab.of(pending.route)?.let { TvRouteState.select(stack, it) } ?: TvRouteState.push(stack, pending.route)
                    is TvLaunch.Search -> {
                        // An open Search page only searches when it first appears, so run the new query here.
                        if (stack.last() == TvRoute.Search && pending.query.trim().length >= 2) model.searchRemote(pending.query, immediate = true)
                        searchQuery = pending.query
                        TvRouteState.select(stack, TvTab.Search)
                    }
                    is TvLaunch.VoicePlay -> {
                        val started = pending.query?.let(model::playFromVoiceSearch) ?: model.resumeFromShortcut()
                        if (started) TvRouteState.push(stack, TvRoute.NowPlaying)
                    }
                    is TvLaunch.Link -> model.resolveLink(pending.request) { id -> TvRouteState.push(stack, TvRoute.EpisodeDetails(id)) }
                }
            }
            // Keep the home screen's Watch Next row current whenever listening pauses.
            LaunchedEffect(state.playing, state.loaded) {
                if (state.loaded && !state.playing) launch(Dispatchers.IO) { BrinkTvWatchNext.publish(applicationContext) }
            }
            BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
            BrinkTvTheme(state) {
                BrinkGoogleAuthorizationHost()
                BrinkTvDriveAuthorizationHost()
                BrinkTvApp(model, state, stack,
                    selectTab = { tab -> TvRouteState.select(stack, tab) },
                    navigate = { route -> TvTab.of(route)?.let { TvRouteState.select(stack, it) } ?: TvRouteState.push(stack, route) },
                    searchQuery = searchQuery, onSearchQuery = { searchQuery = it })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        BrinkTvLaunch.parse(intent)?.let { launch = it }
    }

    /** The remote's search key (or a keyboard's) opens Search. */
    override fun onSearchRequested(): Boolean { launch = TvLaunch.Open(TvRoute.Search); return true }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) { launch = TvLaunch.Open(TvRoute.Search); return true }
        return super.onKeyUp(keyCode, event)
    }

    override fun onStop() {
        super.onStop()
        val app = applicationContext
        club.cred.brink.BrinkGoogleSync.syncSoon(app)
        lifecycleScope.launch(Dispatchers.IO) { BrinkTvWatchNext.publish(app) }
    }
}
