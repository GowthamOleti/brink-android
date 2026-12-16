package club.cred.brink

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.Player
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pocket Casts-style listening stats, measured on this device: wall-clock listening, time saved by speed,
 * by trimmed silence, by skipping forward and by automatic intro/outro skips, plus bounded daily and
 * per-year show totals for the recap. One small record; never read on the playback path.
 */
data class BrinkListeningStats(
    val since: Long = 0,
    val listenedMs: Long = 0,
    val speedSavedMs: Long = 0,
    val trimSavedMs: Long = 0,
    val skippedMs: Long = 0,
    val autoSkippedMs: Long = 0,
    /** ISO date → listened ms; the newest 400 days are kept. */
    val daily: Map<String, Long> = emptyMap(),
    /** "year|showId" → listened ms; the current and previous year are kept. */
    val yearShows: Map<String, Long> = emptyMap(),
    /** "year" → distinct episodes started that year (counted once per episode per year). */
    val yearEpisodes: Map<String, Int> = emptyMap(),
    val yearEpisodeIds: Map<String, List<String>> = emptyMap(),
    /** Listening from before the recorder existed has been filled in from listening history (once). */
    val seeded: Boolean = false,
    /**
     * ISO dates on which audio actually played in Brink, as measured by the recorder. "Days listened"
     * counts only these: the history backfill and Mark as played (which stamps today on an episode)
     * never add a day. The newest [BrinkListeningStatsPolicy.MAX_DAYS] are kept.
     */
    val playedDays: Set<String> = emptySet(),
) {
    val savedMs: Long get() = speedSavedMs + trimSavedMs + skippedMs + autoSkippedMs
}

internal data class BrinkStatsDelta(val showId: String?, val episodeId: String?, val wallMs: Long, val mediaMs: Long, val speed: Float,
    val skippedMs: Long = 0, val autoSkippedMs: Long = 0, val atMs: Long)

/** One episode's lifetime listening from the durable history, used once to backfill stats. */
internal data class BrinkHistorySeedEntry(val episodeId: String, val showId: String?, val listenedMs: Long, val lastPlayedAt: Long)

internal object BrinkListeningStatsPolicy {
    const val MAX_DAYS = 400
    const val MAX_YEAR_EPISODES = 1_000
    /** Newest episodes considered by the one-time backfill; bounds catalogue lookups on large libraries. */
    const val SEED_LIMIT = 5_000

    /**
     * Fills in listening the recorder never saw, so totals match listening history exactly. History stores
     * wall-clock listening per episode with its last play time: each episode's missing share is credited to
     * that day, show and year. Episodes played on both sides of the recorder's start share the remainder in
     * proportion. Speed and silence savings were never tracked, so time saved is left as measured.
     */
    fun seed(stats: BrinkListeningStats, historyTotalMs: Long, entries: List<BrinkHistorySeedEntry>, nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault()): BrinkListeningStats {
        if (stats.seeded) return stats
        val missing = (historyTotalMs - stats.listenedMs).coerceAtLeast(0)
        if (missing == 0L) return stats.copy(seeded = true)
        val recordingSince = stats.since.takeIf { it > 0 } ?: Long.MAX_VALUE
        val (older, newer) = entries.filter { it.listenedMs > 0 && it.lastPlayedAt > 0 }.partition { it.lastPlayedAt < recordingSince }
        var budget = missing
        val portions = ArrayList<Pair<BrinkHistorySeedEntry, Long>>()
        older.sortedByDescending { it.lastPlayedAt }.forEach { entry ->
            val take = minOf(entry.listenedMs, budget)
            if (take > 0) { portions += entry to take; budget -= take }
        }
        val newerTotal = newer.sumOf { it.listenedMs }
        if (budget > 0 && newerTotal > 0) {
            val pool = budget
            newer.forEach { entry ->
                val take = minOf(entry.listenedMs, (pool.toDouble() * entry.listenedMs / newerTotal).toLong(), budget)
                if (take > 0) { portions += entry to take; budget -= take }
            }
        }
        val nowYear = Instant.ofEpochMilli(nowMs).atZone(zone).year
        val keepYears = setOf(nowYear.toString(), (nowYear - 1).toString())
        val daily = stats.daily.toMutableMap()
        val shows = stats.yearShows.toMutableMap()
        val ids = stats.yearEpisodeIds.mapValuesTo(mutableMapOf()) { it.value.toMutableList() }
        val counts = stats.yearEpisodes.toMutableMap()
        portions.forEach { (entry, ms) ->
            val date = Instant.ofEpochMilli(minOf(entry.lastPlayedAt, recordingSince - 1)).atZone(zone).toLocalDate()
            val year = date.year.toString()
            daily.merge(date.toString(), ms, Long::plus)
            if (year in keepYears) {
                entry.showId?.takeIf { it.isNotBlank() && it.length <= 4096 }?.let { shows.merge("$year|$it", ms, Long::plus) }
                val key = episodeKey(entry.episodeId)
                val seen = ids.getOrPut(year) { mutableListOf() }
                if (key !in seen) { seen += key; counts.merge(year, 1, Int::plus) }
            }
        }
        val trimmed = if (daily.size > MAX_DAYS) daily.toSortedMap().entries.drop(daily.size - MAX_DAYS).associate { it.key to it.value } else daily
        val start = portions.minOfOrNull { (entry, ms) -> (minOf(entry.lastPlayedAt, recordingSince - 1) - ms).coerceAtLeast(1) }
        return stats.copy(seeded = true, listenedMs = stats.listenedMs + missing,
            since = listOfNotNull(start, stats.since.takeIf { it > 0 }).minOrNull() ?: stats.since,
            daily = trimmed, yearShows = shows.filterKeys { it.substringBefore('|') in keepYears },
            yearEpisodes = counts.filterKeys { it in keepYears },
            yearEpisodeIds = ids.filterKeys { it in keepYears }.mapValues { it.value.takeLast(MAX_YEAR_EPISODES) })
    }
    /** Recap episode counting keeps short hashes, never full episode IDs, so the record stays small. */
    fun episodeKey(id: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .take(5).joinToString("") { "%02x".format(it.toInt() and 255) }
    /**
     * Speed saves wall × (speed − 1); media beyond wall × speed is trimmed silence. Slower speeds and
     * jitter never produce negative savings. Seeks are reported separately and excluded by the caller.
     */
    fun split(wallMs: Long, mediaMs: Long, speed: Float): Pair<Long, Long> {
        if (wallMs <= 0 || mediaMs <= 0) return 0L to 0L
        val atSpeed = (wallMs * speed.coerceIn(.5f, 5f)).toLong()
        val speedSaved = (atSpeed - wallMs).coerceAtLeast(0)
        val trimSaved = (mediaMs - atSpeed).takeIf { it > 250 }?.coerceAtMost(wallMs * 4) ?: 0
        return speedSaved to trimSaved
    }
    fun apply(stats: BrinkListeningStats, delta: BrinkStatsDelta, zone: ZoneId = ZoneId.systemDefault()): BrinkListeningStats {
        val date = Instant.ofEpochMilli(delta.atMs).atZone(zone).toLocalDate()
        val year = date.year.toString()
        val (speedSaved, trimSaved) = split(delta.wallMs, delta.mediaMs, delta.speed)
        val day = date.toString()
        val daily = (stats.daily + (day to ((stats.daily[day] ?: 0) + delta.wallMs.coerceAtLeast(0))))
            .let { if (it.size > MAX_DAYS) it.toSortedMap().entries.drop(it.size - MAX_DAYS).associate { e -> e.key to e.value } else it }
        val playedDays = if (delta.wallMs > 0 && day !in stats.playedDays) (stats.playedDays + day)
            .let { if (it.size > MAX_DAYS) it.sorted().takeLast(MAX_DAYS).toSet() else it } else stats.playedDays
        val keepYears = setOf(year, (date.year - 1).toString())
        val showKey = delta.showId?.takeIf { it.isNotBlank() && it.length <= 4096 }?.let { "$year|$it" }
        val yearShows = (if (showKey != null && delta.wallMs > 0) stats.yearShows + (showKey to ((stats.yearShows[showKey] ?: 0) + delta.wallMs)) else stats.yearShows)
            .filterKeys { it.substringBefore('|') in keepYears }
        val seen = stats.yearEpisodeIds[year].orEmpty()
        val episodeKey = delta.episodeId?.let(::episodeKey)
        val newEpisode = episodeKey != null && delta.wallMs > 0 && episodeKey !in seen
        val yearIds = (if (newEpisode) stats.yearEpisodeIds + (year to (seen + episodeKey!!).takeLast(MAX_YEAR_EPISODES)) else stats.yearEpisodeIds)
            .filterKeys { it in keepYears }
        val yearCounts = (if (newEpisode) stats.yearEpisodes + (year to ((stats.yearEpisodes[year] ?: 0) + 1)) else stats.yearEpisodes).filterKeys { it in keepYears }
        return stats.copy(since = if (stats.since == 0L) delta.atMs else stats.since,
            listenedMs = stats.listenedMs + delta.wallMs.coerceAtLeast(0), speedSavedMs = stats.speedSavedMs + speedSaved,
            trimSavedMs = stats.trimSavedMs + trimSaved, skippedMs = stats.skippedMs + delta.skippedMs.coerceAtLeast(0),
            autoSkippedMs = stats.autoSkippedMs + delta.autoSkippedMs.coerceAtLeast(0),
            daily = daily, yearShows = yearShows, yearEpisodes = yearCounts, yearEpisodeIds = yearIds, playedDays = playedDays)
    }

    data class Recap(val year: Int, val listenedMs: Long, val daysListened: Int, val episodes: Int,
        val topShows: List<Pair<String, Long>>, val topDay: Pair<String, Long>?)
    fun recap(stats: BrinkListeningStats, year: Int): Recap {
        val days = stats.daily.filterKeys { it.startsWith("$year-") }.filterValues { it > 0 }
        val shows = stats.yearShows.filterKeys { it.startsWith("$year|") }.map { it.key.substringAfter('|') to it.value }
            .sortedByDescending { it.second }.take(5)
        return Recap(year, days.values.sum(), daysListened(stats, year), stats.yearEpisodes["$year"] ?: 0, shows, days.maxByOrNull { it.value }?.toPair())
    }
    /** Days with real in-app playback, in [year] or overall; never days that only had a status mark. */
    fun daysListened(stats: BrinkListeningStats, year: Int? = null): Int =
        if (year == null) stats.playedDays.size else stats.playedDays.count { it.startsWith("$year-") }
    fun lastDays(stats: BrinkListeningStats, today: LocalDate, count: Int = 30): List<Pair<LocalDate, Long>> =
        (count - 1 downTo 0).map { back -> today.minusDays(back.toLong()).let { it to (stats.daily[it.toString()] ?: 0L) } }
}

internal object BrinkListeningStatsCodec {
    fun encode(value: BrinkListeningStats): JSONObject = JSONObject().put("version", 1).put("since", value.since)
        .put("listenedMs", value.listenedMs).put("speedSavedMs", value.speedSavedMs).put("trimSavedMs", value.trimSavedMs)
        .put("skippedMs", value.skippedMs).put("autoSkippedMs", value.autoSkippedMs)
        .put("daily", JSONObject(value.daily as Map<*, *>)).put("yearShows", JSONObject(value.yearShows as Map<*, *>))
        .put("yearEpisodes", JSONObject(value.yearEpisodes as Map<*, *>))
        .put("yearEpisodeIds", JSONObject().apply { value.yearEpisodeIds.forEach { (year, ids) -> put(year, org.json.JSONArray(ids)) } })
        .put("seeded", value.seeded).put("playedDays", org.json.JSONArray(value.playedDays.sorted()))
    fun decode(json: JSONObject): BrinkListeningStats {
        fun longs(key: String) = json.optJSONObject(key)?.let { rows -> rows.keys().asSequence().associateWith { rows.getLong(it).coerceAtLeast(0) } }.orEmpty()
        return BrinkListeningStats(json.optLong("since"), json.optLong("listenedMs").coerceAtLeast(0), json.optLong("speedSavedMs").coerceAtLeast(0),
            json.optLong("trimSavedMs").coerceAtLeast(0), json.optLong("skippedMs").coerceAtLeast(0), json.optLong("autoSkippedMs").coerceAtLeast(0),
            longs("daily"), longs("yearShows"), longs("yearEpisodes").mapValues { it.value.toInt() },
            json.optJSONObject("yearEpisodeIds")?.let { rows -> rows.keys().asSequence().associateWith { year ->
                rows.getJSONArray(year).let { ids -> List(minOf(ids.length(), BrinkListeningStatsPolicy.MAX_YEAR_EPISODES)) { ids.getString(it) } } } }.orEmpty(),
            json.optBoolean("seeded"), playedDays(json))
    }
    /** Records written before playedDays existed: an unseeded daily map is purely recorder-measured, so
     * its days are genuine; a seeded one mixes in backfilled (possibly mark-dated) days and starts empty. */
    private fun playedDays(json: JSONObject): Set<String> {
        json.optJSONArray("playedDays")?.let { rows -> return List(minOf(rows.length(), BrinkListeningStatsPolicy.MAX_DAYS)) { rows.getString(it) }.toSet() }
        if (json.optBoolean("seeded")) return emptySet()
        return json.optJSONObject("daily")?.let { rows -> rows.keys().asSequence().filter { rows.optLong(it) > 0 }.toSet() }.orEmpty()
    }
}

internal object BrinkListeningStatsStore {
    const val FAMILY = "brink-stats"
    private const val KEY = "stats"
    // Decoded copy of the last raw document, so flushes and the stats screen never re-parse an unchanged record.
    @Volatile private var memo: Pair<String, BrinkListeningStats>? = null
    fun read(context: Context): BrinkListeningStats {
        val raw = BrinkStorage.preferences(context, FAMILY).getString(KEY, null) ?: return BrinkListeningStats()
        memo?.takeIf { it.first == raw }?.let { return it.second }
        return (runCatching { BrinkListeningStatsCodec.decode(JSONObject(raw)) }.getOrNull() ?: BrinkListeningStats()).also { memo = raw to it }
    }
    fun add(context: Context, deltas: List<BrinkStatsDelta>) {
        if (deltas.isEmpty()) return
        write(context, deltas.fold(read(context)) { stats, delta -> BrinkListeningStatsPolicy.apply(stats, delta) })
    }
    /** The stats screen's read: backfills pre-recorder listening from history once, then plain reads. */
    fun readSeeded(context: Context): BrinkListeningStats = BrinkStorage.transaction(context) {
        val current = read(context)
        if (current.seeded || BrinkStorage.restoring) return@transaction current
        val history = BrinkProgress(context).snapshot()
        val entries = history.resumes.values.asSequence().filter { it.listenedMs > 0 }
            .sortedByDescending { it.lastPlayedAt }.take(BrinkListeningStatsPolicy.SEED_LIMIT)
            .map { BrinkHistorySeedEntry(it.episodeId, BrinkCatalogStore.preview(context, it.episodeId)?.showId, it.listenedMs, it.lastPlayedAt) }
            .toList()
        BrinkListeningStatsPolicy.seed(current, history.totalMs, entries, System.currentTimeMillis()).also { write(context, it) }
    }
    /** Starts again from zero; marked seeded so history is not backfilled into a deliberate reset. */
    fun reset(context: Context) = write(context, BrinkListeningStats(seeded = true))
    internal fun write(context: Context, next: BrinkListeningStats) {
        val raw = BrinkListeningStatsCodec.encode(next).toString()
        check(BrinkStorage.preferences(context, FAMILY).commitChanges { putString(KEY, raw) })
        memo = raw to next
    }
}

/**
 * Measures listening without touching playback checkpoints: samples every 5 s on the player looper,
 * treats seeks and transitions as boundaries, buffers deltas and writes them every two minutes or on pause.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class BrinkListeningStatsRecorder(private val context: Context, private val player: Player, private val handler: Handler) : Player.Listener {
    private var sampleWall = 0L
    private var samplePosition = 0L
    private var sampleId: String? = null
    private var sampleShowId: String? = null
    private var sampleSpeed = 1f
    private var autoSkipNext = false
    private val buffer = ArrayList<BrinkStatsDelta>()
    private var lastFlush = SystemClock.elapsedRealtime()
    private var restoreEpoch = BrinkStorage.restoreEpoch()
    private var closed = false
    private var collecting = false
    private val preferences = BrinkStorage.preferences(context, "brink-native")
    private val settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == BrinkLibrarySettingsStore.KEY) readCollectionSetting()
    }
    private fun readCollectionSetting() {
        BrinkPersistenceExecutor.submit { BrinkLibrarySettingsStore(context).snapshot().collectDetailedStats }.whenComplete { value, error ->
            if (error == null) handler.post {
                if (!closed && collecting != value) {
                    collecting = value == true; sampleWall = 0; sampleId = null
                    buffer.clear(); autoSkipNext = false
                    handler.removeCallbacks(tick)
                    if (collecting && player.isPlaying) {
                        beginSample(SystemClock.elapsedRealtime())
                        handler.postDelayed(tick, 5_000)
                    }
                }
            }
        }
    }
    // The sampler runs only while audio is playing; a paused player costs nothing.
    private val tick = object : Runnable { override fun run() { if (!closed && collecting && player.isPlaying) { sample(); handler.postDelayed(this, 5_000) } } }
    init { preferences.registerOnSharedPreferenceChangeListener(settingsListener); readCollectionSetting(); player.addListener(this); if (player.isPlaying) handler.postDelayed(tick, 5_000) }

    /** The service calls this right before seeking past an intro or outro. */
    fun markAutoSkip(targetMs: Long) { autoSkipNext = currentLibrary() && targetMs > player.currentPosition }

    private fun currentLibrary(): Boolean {
        val epoch = BrinkStorage.restoreEpoch()
        if (epoch != restoreEpoch || BrinkStorage.restoring) {
            restoreEpoch = epoch
            sampleWall = 0; sampleId = null; autoSkipNext = false
            buffer.clear()
        }
        return !BrinkStorage.restoring
    }

    private fun beginSample(now: Long, start: Player.PositionInfo? = null) {
        val item = start?.mediaItem ?: player.currentMediaItem
        sampleId = item?.mediaId?.takeIf { player.isPlaying }
        sampleWall = if (sampleId != null) now else 0L
        samplePosition = (start?.positionMs ?: player.currentPosition).coerceAtLeast(0)
        sampleShowId = item?.mediaMetadata?.extras?.getString("brink.showId")
        sampleSpeed = player.playbackParameters.speed
    }

    private fun sample(boundary: Boolean = false, end: Player.PositionInfo? = null, next: Player.PositionInfo? = null) {
        if (!collecting || !currentLibrary()) { sampleWall = 0; sampleId = null; return }
        val now = SystemClock.elapsedRealtime()
        val id = if (end != null) end.mediaItem?.mediaId ?: sampleId else player.currentMediaItem?.mediaId
        val position = (end?.positionMs ?: player.currentPosition).coerceAtLeast(0)
        if (sampleWall > 0 && id != null && id == sampleId && (player.isPlaying || boundary)) {
            val wall = (now - sampleWall).coerceIn(0, 15_000)
            val media = (position - samplePosition).coerceAtLeast(0)
            if (wall > 0) buffer += BrinkStatsDelta(sampleShowId, id, wall, media, sampleSpeed, atMs = System.currentTimeMillis())
        }
        beginSample(now, next)
        flushWhenDue(now)
    }
    private fun flushWhenDue(now: Long) {
        if (buffer.isNotEmpty() && (now - lastFlush >= 120_000 || !player.isPlaying)) flush()
    }
    private fun flush() {
        if (!currentLibrary()) return
        val batch = buffer.toList(); buffer.clear(); lastFlush = SystemClock.elapsedRealtime()
        BrinkPersistenceExecutor.mutate(context, restoreEpoch) { BrinkListeningStatsStore.add(context, batch) }
    }
    override fun onIsPlayingChanged(isPlaying: Boolean) {
        sample(boundary = !isPlaying)
        handler.removeCallbacks(tick)
        if (isPlaying && !closed && collecting) handler.postDelayed(tick, 5_000)
    }
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (!currentLibrary()) return
        if (reason != Player.DISCONTINUITY_REASON_SKIP) sample(boundary = true, end = oldPosition, next = newPosition)
        val jump = newPosition.positionMs - oldPosition.positionMs
        if (collecting && reason == Player.DISCONTINUITY_REASON_SEEK && jump > 0 &&
            oldPosition.mediaItemIndex == newPosition.mediaItemIndex && oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId) {
            val item = newPosition.mediaItem ?: player.currentMediaItem
            buffer += BrinkStatsDelta(item?.mediaMetadata?.extras?.getString("brink.showId"), item?.mediaId,
                wallMs = 0, mediaMs = 0, speed = player.playbackParameters.speed,
                skippedMs = if (autoSkipNext) 0 else jump, autoSkippedMs = if (autoSkipNext) jump else 0,
                atMs = System.currentTimeMillis())
            flushWhenDue(SystemClock.elapsedRealtime())
        }
        autoSkipNext = false
    }
    override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) { sample() }
    fun release() {
        closed = true; preferences.unregisterOnSharedPreferenceChangeListener(settingsListener); handler.removeCallbacks(tick); player.removeListener(this)
        sample(boundary = true); if (buffer.isNotEmpty()) flush()
    }
}
