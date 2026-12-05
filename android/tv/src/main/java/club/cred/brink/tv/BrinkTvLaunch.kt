package club.cred.brink.tv

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import club.cred.brink.BrinkEpisodeLaunchIntents
import club.cred.brink.BrinkExternalLaunchIntents
import club.cred.brink.BrinkShareLinks
import club.cred.brink.BrinkShortcutTarget

/** What an incoming TV intent asks for. Only voice playback may start audio; everything else opens a page. */
internal sealed interface TvLaunch {
    data class Open(val route: TvRoute) : TvLaunch
    /** Remote search, or "search for … on Brink": opens Search with the spoken text. */
    data class Search(val query: String) : TvLaunch
    /** "Play … on Brink" (MEDIA_PLAY_FROM_SEARCH). A null query resumes the last episode. */
    data class VoicePlay(val query: String?) : TvLaunch
    data class Link(val request: BrinkShareLinks.Request) : TvLaunch
}

internal object BrinkTvLaunch {
    /** Watch Next rows open the episode page. Like the phone's episode contract, this cannot request playback. */
    const val ACTION_CONTINUE = "club.cred.brink.tv.action.CONTINUE"
    const val EPISODE = "brink.tv.episode"

    fun continueIntent(context: Context, episodeId: String): Intent {
        require(BrinkEpisodeLaunchIntents.validId(episodeId))
        return Intent(ACTION_CONTINUE).setComponent(ComponentName(context, BrinkTvActivity::class.java))
            .putExtra(EPISODE, episodeId)
    }

    /** Spoken text only: caller URLs, media IDs and playback extras are ignored. */
    internal fun query(raw: Any?): String? {
        if (raw != null && raw !is String) return null
        val text = (raw as? String)?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return text.takeIf { it.length <= 200 && it.none(Char::isISOControl) }
    }

    fun parse(intent: Intent): TvLaunch? = runCatching {
        when (intent.action) {
            ACTION_CONTINUE -> {
                val extras = intent.extras ?: return null
                if (extras.keySet() != setOf(EPISODE)) return null
                val id = (extras.get(EPISODE) as? String)?.takeIf(BrinkEpisodeLaunchIntents::validId) ?: return null
                return TvLaunch.Open(TvRoute.EpisodeDetails(id))
            }
            Intent.ACTION_SEARCH -> return query(intent.extras?.get(SearchManager.QUERY))?.let(TvLaunch::Search)
                ?: TvLaunch.Open(TvRoute.Search)
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                if (intent.data != null) return null
                val extras = intent.extras
                val raw = extras?.get(SearchManager.QUERY) ?: extras?.get(MediaStore.EXTRA_MEDIA_TITLE)
                if (raw != null && raw !is String) return null
                return TvLaunch.VoicePlay(query(raw))
            }
        }
        // Shared service, notification and episode PendingIntents use the phone launch contract.
        when (val target = BrinkExternalLaunchIntents.parse(intent)?.target) {
            BrinkShortcutTarget.Player, BrinkShortcutTarget.Resume -> TvLaunch.Open(TvRoute.NowPlaying)
            BrinkShortcutTarget.Search -> TvLaunch.Open(TvRoute.Search)
            BrinkShortcutTarget.UpNext -> TvLaunch.Open(TvRoute.UpNext)
            is BrinkShortcutTarget.Show -> TvLaunch.Open(TvRoute.Show(target.showId))
            is BrinkShortcutTarget.Episode -> TvLaunch.Open(TvRoute.EpisodeDetails(target.episodeId))
            is BrinkShortcutTarget.Link -> TvLaunch.Link(target.request)
            else -> null
        }
    }.getOrNull()
}
