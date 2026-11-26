package club.cred.brink.tv

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.BrinkExternalLaunchIntents
import club.cred.brink.BrinkShortcutTarget
import club.cred.brink.BrinkViewModel
import club.cred.brink.Episode
import kotlinx.coroutines.launch

/** One TV back stack entry. Episodes carry only the lightweight preview, never notes bodies. */
internal sealed interface TvRoute {
    data object Home : TvRoute
    data object Search : TvRoute
    data object NowPlaying : TvRoute
    data object About : TvRoute
    data class Show(val showId: String) : TvRoute
    /** [source] is the list the episode was opened from, so autoplay continues through it (P05). */
    data class EpisodeDetails(val episodeId: String, val preview: Episode? = null, val source: BrinkAutoPlaySource? = null) : TvRoute
}

/**
 * Leanback entry point. It hosts the phone's BrinkViewModel, so playback goes through the same
 * MediaController → BrinkPlaybackService session, and library/queue/progress writes use the
 * same ordered persistence as the phone app.
 */
class BrinkTvActivity : ComponentActivity() {
    private var launch by mutableStateOf<TvRoute?>(null)
    private val model: BrinkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) launch = route(intent)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeVisible() } }
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val stack = remember { mutableStateListOf<TvRoute>(TvRoute.Home) }
            val pending = launch
            LaunchedEffect(pending) {
                if (pending != null) {
                    if (stack.lastOrNull() != pending) stack.add(pending)
                    launch = null
                }
            }
            BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
            BrinkTvTheme(state) {
                BrinkTvApp(model, state, stack.last(),
                    navigate = { route -> if (stack.last() != route) stack.add(route) },
                    back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)?.let { launch = it }
    }

    /** Shared service, notification and episode PendingIntents use the phone launch contract. */
    private fun route(intent: Intent): TvRoute? = when (val target = BrinkExternalLaunchIntents.parse(intent)?.target) {
        BrinkShortcutTarget.Player, BrinkShortcutTarget.Resume -> TvRoute.NowPlaying
        BrinkShortcutTarget.Search -> TvRoute.Search
        is BrinkShortcutTarget.Show -> TvRoute.Show(target.showId)
        is BrinkShortcutTarget.Episode -> TvRoute.EpisodeDetails(target.episodeId)
        else -> null
    }
}
