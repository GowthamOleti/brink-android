// SPDX-License-Identifier: GPL-3.0-only
// Adapted from AuralListen, 2026-12-17. See assets/licenses/podcast-tools/NOTICE.txt.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object BrinkNeverSkip {
    private val networkLink = Regex("/podcast/(?:[0-9]+-)?([a-z0-9-]+)/")
    private val series = Regex("^([^:|]{3,45})\\s*[:|]\\s+")
    fun topic(e: Episode) = networkLink.find(e.link.lowercase())?.groupValues?.get(1)
        ?: series.find(e.title)?.groupValues?.get(1)?.trim()?.lowercase()?.takeIf { it.any(Char::isLetter) }

    data class Fact(val published: Long, val finished: Boolean, val started: Boolean, val topic: String?)
    data class Score(val show: Boolean = false, val topics: Set<String> = emptySet())
    fun score(facts: List<Fact>, now: Long): Score {
        fun hot(rows: List<Fact>): Boolean {
            val start = rows.filter { it.finished && it.published > 0 }.minOfOrNull { it.published } ?: return false
            val recent = rows.filter { it.published in start..(now - 7L * 86_400_000) }
                .sortedByDescending { it.published }.take(10)
            return recent.size >= 5 && recent.count { it.finished || it.started } * 5 >= recent.size * 4
        }
        val byTopic = hashMapOf<String, MutableList<Fact>>()
        for (fact in facts) {
            val topic = fact.topic ?: continue
            byTopic.getOrPut(topic) { ArrayList() }.add(fact)
        }
        return Score(hot(facts), byTopic.entries.filter { hot(it.value) }.mapTo(hashSetOf()) { it.key })
    }

    fun fact(e: Episode, state: BrinkState): Fact {
        val entry = state.resumes[e.id]
        val position = entry?.positionMs ?: 0
        val heard = (entry?.listenedMs ?: 0) > 0
        val finished = heard && (e.id in state.completed ||
            (e.durationSeconds in 1..360000 && position >= e.durationSeconds * 900))
        return Fact(e.publishedAt, finished, heard && !finished && position > 0, topic(e))
    }
}

internal class BrinkAffinityCache(private val model: BrinkViewModel) {
    private val mutex = Mutex()
    private val cacheLock = Any()
    private val cache = linkedMapOf<String, BrinkNeverSkip.Score>()
    private var key: Any? = null

    fun peek(show: String, version: Any): BrinkNeverSkip.Score? = synchronized(cacheLock) {
        if (key == version) cache[show] else null
    }

    suspend fun score(show: String, version: Any): BrinkNeverSkip.Score = mutex.withLock {
        synchronized(cacheLock) {
            if (key != version) { cache.clear(); key = version }
            cache[show]?.let { return it }
        }
        val state = model.state.value
        val score = model.readCatalog { app, check ->
            val ids = BrinkCatalogStore.episodeIds(app, show).take(128).toList()
            val facts = ids.chunked(32).flatMap { page ->
                check()
                BrinkCatalogStore.previews(app, show, page).map { BrinkNeverSkip.fact(it, state) }
            }
            BrinkNeverSkip.score(facts, System.currentTimeMillis())
        }
        synchronized(cacheLock) {
            if (cache.size >= 64) cache.remove(cache.keys.first())
            cache[show] = score
        }
        score
    }
}

@Composable
internal fun rememberNeverSkip(e: Episode, state: BrinkState, model: BrinkViewModel): Boolean {
    if (state.restoring || !state.loaded || state.resumes.isEmpty() || e.id in state.completed ||
        e.id == state.current?.id || (state.resumes[e.id]?.positionMs ?: 0) > 0) return false
    val version = listOf(state.catalogVersion, BrinkStorage.restoreEpoch(), state.completed.size.toLong(),
        state.resumes.size.toLong(), System.currentTimeMillis() / 86_400_000)
    val cached = model.affinity.peek(e.showId, version)
    if (cached != null) return cached.show || BrinkNeverSkip.topic(e) in cached.topics
    val result by produceState<BrinkNeverSkip.Score?>(null, model, e.showId, version) {
        val hit = model.affinity.peek(e.showId, version)
        if (hit != null) { value = hit; return@produceState }
        value = null
        delay(200)
        try { value = model.affinity.score(e.showId, version) }
        catch (c: CancellationException) { throw c }
        catch (_: Exception) { value = null }
    }
    val score = result ?: return false
    return score.show || BrinkNeverSkip.topic(e) in score.topics
}

@Composable
internal fun BrinkNeverSkipStats(state: BrinkState, model: BrinkViewModel) {
    val version = listOf(state.catalogVersion, BrinkStorage.restoreEpoch(), state.completed.size.toLong(),
        state.resumes.size.toLong(), System.currentTimeMillis() / 86_400_000)
    val names by produceState<List<Pair<Show, String?>>?>(null, model, version) {
        try {
            val recent = model.readCatalog { app, check ->
                BrinkCatalogStore.episodeShowIds(app, state.history.take(100).mapTo(linkedSetOf()) { it.episodeId }, check)
                    .distinct().take(20).toList()
            }
            val found = mutableListOf<Pair<Show, String?>>()
            for (id in recent) {
                val show = state.shows.firstOrNull { it.id == id } ?: continue
                val score = model.affinity.score(id, version)
                if (score.show) found.add(show to null)
                score.topics.take(3).forEach { found.add(show to it.replace('-', ' ')) }
                if (found.size >= 5) break
            }
            value = found.take(5)
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { value = emptyList() }
    }
    val rows = names.orEmpty()
    if (rows.isNotEmpty()) BrinkStatsCard(androidx.compose.ui.res.stringResource(R.string.brink_never_skip),
        subtitle = androidx.compose.ui.res.stringResource(R.string.brink_never_skip_help)) {
        rows.forEach { (show, topic) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Cover(show.artwork, size = 44.dp, cornerRadius = 12.dp, artworkUrl = show.artworkUrl, showPlaceholder = true)
                Column(Modifier.weight(1f)) {
                    Text(topic ?: show.title, style = MaterialTheme.typography.titleMediumEmphasized)
                    if (topic != null) Text(show.title, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
