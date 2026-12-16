package club.cred.brink.tv

import androidx.annotation.StringRes
import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.Episode
import club.cred.brink.R

/** One TV destination. The in-memory episode preview is never saved in the Activity state. */
internal sealed interface TvRoute {
    data object Home : TvRoute
    data object Library : TvRoute
    data object UpNext : TvRoute
    data object Search : TvRoute
    /** Settings: account and sync, playback, local network and licences. Saved as "about" for older state. */
    data object About : TvRoute
    data object Licenses : TvRoute
    data object NowPlaying : TvRoute
    data class Show(val showId: String) : TvRoute
    data class EpisodeDetails(val episodeId: String, val preview: Episode? = null, val source: BrinkAutoPlaySource? = null) : TvRoute
}

/** Top navigation tabs, in display order. Each is a root destination; pages are pushed above it. */
internal enum class TvTab(@StringRes val label: Int, val route: TvRoute) {
    Home(R.string.brink_ui_home_3a7869, TvRoute.Home),
    Library(R.string.brink_ui_library_dc20b3, TvRoute.Library),
    UpNext(R.string.brink_ui_up_next_f9730e, TvRoute.UpNext),
    Search(R.string.brink_ui_search_49c266, TvRoute.Search),
    Settings(R.string.brink_ui_settings_74a883, TvRoute.About);

    companion object {
        fun of(route: TvRoute): TvTab? = entries.firstOrNull { it.route == route }
    }
}

/** A bounded Activity-state payload containing just route ids and optional autoplay context. */
internal object TvRouteState {
    private const val MaxEntries = 12
    private const val MaxIdLength = 4096
    private const val MaxSourceLength = 4200
    private const val Fields = 3

    private fun fields(route: TvRoute): List<String>? = when (route) {
        TvRoute.Home -> listOf("home", "", "")
        TvRoute.Library -> listOf("library", "", "")
        TvRoute.UpNext -> listOf("upnext", "", "")
        TvRoute.Search -> listOf("search", "", "")
        TvRoute.NowPlaying -> listOf("player", "", "")
        TvRoute.About -> listOf("about", "", "")
        TvRoute.Licenses -> listOf("licenses", "", "")
        is TvRoute.Show -> route.showId.validId()?.let { listOf("show", it, "") }
        is TvRoute.EpisodeDetails -> route.episodeId.validId()?.let {
            listOf("episode", it, route.source?.encode()?.takeIf { source -> source.length <= MaxSourceLength }.orEmpty())
        }
    }

    /** Stable identity of a page for saved scroll and focus state. */
    fun key(route: TvRoute): String = fields(route)?.take(2)?.joinToString(":") ?: route.toString()

    private fun String.validId() = takeIf { it.isNotBlank() && it.length <= MaxIdLength }

    fun push(stack: MutableList<TvRoute>, next: TvRoute) {
        val key = fields(next) ?: return
        if (next == TvRoute.Home || stack.lastOrNull()?.let(::fields) == key) return
        if (stack.size >= MaxEntries) stack.removeAt(1)
        stack.add(next)
    }

    /** Switching tabs drops pushed pages: Back from any tab returns to Home, then leaves the app. */
    fun select(stack: MutableList<TvRoute>, tab: TvTab) {
        if (stack.size == (if (tab == TvTab.Home) 1 else 2) && stack.last() == tab.route) return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        push(stack, tab.route)
    }

    /** The tab the visible page belongs to: the nearest tab root beneath it. */
    fun tab(stack: List<TvRoute>): TvTab = stack.asReversed().firstNotNullOfOrNull(TvTab::of) ?: TvTab.Home

    fun encode(stack: List<TvRoute>): List<String> =
        listOf("home", "", "") + stack.asSequence().filterNot { it == TvRoute.Home }
            .toList().takeLast(MaxEntries - 1).mapNotNull(::fields).flatten()

    fun decode(saved: List<String>): List<TvRoute> {
        val stack = mutableListOf<TvRoute>(TvRoute.Home)
        if (saved.size % Fields != 0 || saved.size > MaxEntries * Fields) return stack
        saved.chunked(Fields).forEach { (kind, id, source) ->
            val route = when (kind) {
                "library" -> TvRoute.Library
                "upnext" -> TvRoute.UpNext
                "search" -> TvRoute.Search
                "player" -> TvRoute.NowPlaying
                "about" -> TvRoute.About
                "licenses" -> TvRoute.Licenses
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
