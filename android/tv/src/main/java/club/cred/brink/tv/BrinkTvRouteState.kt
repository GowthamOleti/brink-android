package club.cred.brink.tv

import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.Episode

/** One TV destination. The in-memory episode preview is never saved in the Activity state. */
internal sealed interface TvRoute {
    data object Home : TvRoute
    data object Search : TvRoute
    data object NowPlaying : TvRoute
    data object About : TvRoute
    data class Show(val showId: String) : TvRoute
    data class EpisodeDetails(val episodeId: String, val preview: Episode? = null, val source: BrinkAutoPlaySource? = null) : TvRoute
}

/** A bounded Activity-state payload containing just route ids and optional autoplay context. */
internal object TvRouteState {
    private const val MaxEntries = 12
    private const val MaxIdLength = 4096
    private const val MaxSourceLength = 4200
    private const val Fields = 3

    private fun fields(route: TvRoute): List<String>? = when (route) {
        TvRoute.Home -> listOf("home", "", "")
        TvRoute.Search -> listOf("search", "", "")
        TvRoute.NowPlaying -> listOf("player", "", "")
        TvRoute.About -> listOf("about", "", "")
        is TvRoute.Show -> route.showId.validId()?.let { listOf("show", it, "") }
        is TvRoute.EpisodeDetails -> route.episodeId.validId()?.let {
            listOf("episode", it, route.source?.encode()?.takeIf { source -> source.length <= MaxSourceLength }.orEmpty())
        }
    }

    private fun String.validId() = takeIf { it.isNotBlank() && it.length <= MaxIdLength }

    fun push(stack: MutableList<TvRoute>, next: TvRoute) {
        val key = fields(next) ?: return
        if (next == TvRoute.Home || stack.lastOrNull()?.let(::fields) == key) return
        if (stack.size >= MaxEntries) stack.removeAt(1)
        stack.add(next)
    }

    fun encode(stack: List<TvRoute>): List<String> =
        listOf("home", "", "") + stack.asSequence().filterNot { it == TvRoute.Home }
            .toList().takeLast(MaxEntries - 1).mapNotNull(::fields).flatten()

    fun decode(saved: List<String>): List<TvRoute> {
        val stack = mutableListOf<TvRoute>(TvRoute.Home)
        if (saved.size % Fields != 0 || saved.size > MaxEntries * Fields) return stack
        saved.chunked(Fields).forEach { (kind, id, source) ->
            val route = when (kind) {
                "search" -> TvRoute.Search
                "player" -> TvRoute.NowPlaying
                "about" -> TvRoute.About
                "show" -> id.validId()?.let { TvRoute.Show(it) }
                "episode" -> id.validId()?.let {
                    TvRoute.EpisodeDetails(it, source = source.takeIf(String::isNotEmpty)?.let { BrinkAutoPlaySource.decode(it) })
                }
                else -> null
            }
            if (route != null) push(stack, route)
        }
        return stack
    }
}
