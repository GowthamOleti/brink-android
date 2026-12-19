package club.cred.brink

import android.content.Context
import androidx.compose.runtime.*
import club.cred.brink.thirdparty.glasscast.GlassDiscovery
import club.cred.brink.thirdparty.glasscast.HeardBefore
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Include older completed originals even on daily feeds with thousands of releases. */
internal fun rerunWindow(ids: Sequence<String>, completed: Set<String>, check: () -> Unit): List<String> {
    val recent = ArrayList<String>()
    val heard = ArrayList<String>()
    for (id in ids) {
        check()
        if (id in completed) {
            if (heard.size < 512) heard.add(id)
        } else if (recent.size < 256) recent.add(id)
        if (recent.size == 256 && heard.size >= minOf(512, completed.size)) break
    }
    return if (heard.isEmpty() || recent.isEmpty()) emptyList() else recent + heard
}

/** One compact scan per visible show, shared by all its rows. Do not retain audio URLs or episode bodies. */
internal class BrinkReruns(private val model: BrinkViewModel, private val scope: CoroutineScope) {
    private val lock = Mutex()
    private val cacheLock = Any()
    private val shows = linkedMapOf<String, Set<String>>()
    private var completed = emptySet<String>()
    private var version = -1L
    private var epoch = -1L
    private val dismissed = mutableStateMapOf<String, Boolean>()

    fun peek(show: String): Set<String>? {
        val state = model.state.value
        if (state.completed.isEmpty() || state.restoring || !state.loaded) return emptySet()
        val currentEpoch = BrinkStorage.restoreEpoch()
        return synchronized(cacheLock) {
            if (version == state.catalogVersion && completed == state.completed && epoch == currentEpoch) shows[show] else null
        }
    }

    suspend fun matches(show: String): Set<String> = lock.withLock {
        val state = model.state.value
        if (state.completed.isEmpty() || state.restoring || !state.loaded) return emptySet()
        val currentEpoch = BrinkStorage.restoreEpoch()
        synchronized(cacheLock) {
            if (version != state.catalogVersion || completed != state.completed || epoch != currentEpoch) {
                shows.clear()
                version = state.catalogVersion
                completed = state.completed
                epoch = currentEpoch
            }
            shows[show]?.let { return it }
        }
        val found = model.readCatalog { app, check ->
            val prefs = app.getSharedPreferences("brink-reruns", Context.MODE_PRIVATE)
            // Publisher refreshes retain older episodes in the catalog. Walk ID pages first so
            // a show with no finished episodes doesn't need a single title or description read.
            val ids = rerunWindow(BrinkCatalogStore.episodeIds(app, show), state.completed, check)
            val rows = ids.chunked(32).flatMap { batch ->
                check()
                BrinkCatalogStore.previews(app, show, batch).map {
                    HeardBefore.Episode(it.id, it.title.take(512), it.durationSeconds.coerceIn(0, Long.MAX_VALUE / 1000) * 1000,
                        it.publishedAt, it.id in state.completed)
                }
            }
            check()
            HeardBefore.find(mapOf(show to rows), emptyList(), prefs.getStringSet("dismissed", emptySet()).orEmpty()).keys.toSet()
        }
        synchronized(cacheLock) {
            if (shows.size >= 64) shows.remove(shows.keys.first())
            shows[show] = found
        }
        found
    }

    fun hidden(id: String) = dismissed[id] == true
    fun dismiss(id: String) {
        dismissed[id] = true
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val prefs = model.getApplication<android.app.Application>().getSharedPreferences("brink-reruns", Context.MODE_PRIVATE)
                val ids = prefs.getStringSet("dismissed", emptySet()).orEmpty().toList().takeLast(999).toSet() + id
                prefs.edit().putStringSet("dismissed", ids).apply()
            }
        }
    }
}

@Composable
internal fun possibleRerun(episode: Episode, ui: BrinkEpisodeRowUi, model: BrinkViewModel?): Boolean {
    if (model == null || !ui.loaded || !ui.editable || ui.completed || ui.active || ui.resumePositionMs >= 30_000 ||
        episode.showId == "local-files" || model.reruns.hidden(episode.id)) return false
    val cached = model.reruns.peek(episode.showId)
    if (cached != null) return episode.id in cached
    val matches by produceState(emptySet<String>(), model, episode.showId, BrinkStorage.restoreEpoch()) {
        value = model.reruns.peek(episode.showId) ?: emptySet()
        if (model.reruns.peek(episode.showId) != null) return@produceState
        delay(180)
        try { value = model.reruns.matches(episode.showId) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A missing hint must never block playback. */ }
    }
    return episode.id in matches
}

private fun pickFeedKey(url: String) = BrinkFeedIdentity.key(url) ?: url.trim().lowercase()

internal data class BrinkPicks(val genres: List<Int>, val titles: Set<String>, val feeds: Set<String>) {
    fun rows(charts: Map<Int?, BrinkChartShelf>, round: Int, hidden: Set<String>): List<BrinkRankedShow> {
        val lanes = (genres + listOf<Int?>(null)).map { genre ->
            val fresh = charts[genre]?.rows.orEmpty().take(if (round == 0) 30 else 50).filter {
                pickFeedKey(it.show.feedUrl) !in feeds && it.show.title.trim().lowercase() !in titles &&
                    it.show.id !in hidden
            }
            GlassDiscovery.dealt(fresh, round, genre ?: 0)
        }
        return brinkDistinctDiscoverRows((0 until 15).flatMap { i -> lanes.mapNotNull { it.getOrNull(i) } }).take(15)
    }
}
