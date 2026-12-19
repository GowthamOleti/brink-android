@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.TreeMap
import kotlin.math.roundToInt

/** iPhone PodcastReleaseSchedule classes. Only daily and weekly-with-a-weekday shows are predicted. */
internal enum class BrinkReleaseCadence { Daily, Weekly, Biweekly, Monthly, Occasional }

/** [weekday] is set for a weekly show when at least 75% of its recent releases share one day. */
internal data class BrinkCadenceInfo(val cadence: BrinkReleaseCadence, val weekday: DayOfWeek?, val typicalGapDays: Double)

internal enum class BrinkReleaseKind { Expected, Released, Surprise, Comeback }

internal data class BrinkReleaseRow(
    val showId: String,
    val title: String,
    val artwork: Int,
    val artworkUrl: String,
    val episodeId: String? = null,
    val episodeTitle: String? = null,
    val estimatedAt: Instant? = null,
    val kind: BrinkReleaseKind = BrinkReleaseKind.Expected,
    val publishedAt: Long = 0L,
    val durationSeconds: Long = 0L,
    /** Days of silence before a comeback episode. */
    val silentDays: Int = 0,
    val cadence: BrinkReleaseCadence? = null,
    val weekday: DayOfWeek? = null,
    /** The released episode preview (one per show per day), so the schedule can play or queue it without a read. */
    val episode: Episode? = null,
) {
    val pending: Boolean get() = kind == BrinkReleaseKind.Expected
    /** Clock position on its day: the estimate for pending rows, the publish time for released ones. */
    val sortTime: Instant? get() = estimatedAt ?: publishedAt.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
}

internal data class BrinkReleaseDay(val date: LocalDate, val rows: List<BrinkReleaseRow>)

internal data class BrinkReleaseSchedule(
    val releasedToday: List<BrinkReleaseRow>,
    val expectedToday: List<BrinkReleaseRow>,
    val expectedTomorrow: List<BrinkReleaseRow>,
    val day: LocalDate,
    /** Seven days from [day]. Today merges released and pending rows; later days hold predictions. Clock order. */
    val week: List<BrinkReleaseDay> = emptyList(),
) {
    fun nextPendingToday(now: ZonedDateTime): BrinkReleaseRow? {
        if (day != now.toLocalDate()) return null
        val moment = now.toInstant()
        // Prefer a future estimate, then a show without a reliable time, then an overdue release.
        return expectedToday.minWithOrNull(compareBy<BrinkReleaseRow> { row ->
            when {
                row.estimatedAt == null -> 1
                row.estimatedAt.isAfter(moment) -> 0
                else -> 2
            }
        }.thenBy { it.estimatedAt })
    }
}

internal object BrinkExpectedReleasePolicy {
    const val SAMPLE_SIZE = 8
    /** Long enough to see the far side of a comeback; the sample itself stays at [SAMPLE_SIZE] days. */
    const val HISTORY_DAYS = 400L
    const val WEEK_DAYS = 7
    private const val MINIMUM_SAMPLE = 4
    private const val MINUTES_PER_DAY = 24 * 60
    private const val DAILY_CEILING = 2.0
    private const val WEEKLY_CEILING = 10.5
    private const val BIWEEKLY_CEILING = 20.5
    private const val MONTHLY_CEILING = 45.5
    private const val DAILY_ACTIVE_DAYS = 30L
    private const val WEEKLY_ACTIVE_DAYS = 45L
    private const val DOMINANCE = 0.75
    private const val COMEBACK_MULTIPLIER = 4.0
    private const val COMEBACK_MINIMUM_DAYS = 30L
    private const val COMEBACK_BASELINE_GAPS = 3

    fun schedule(shows: List<Show>, followed: Set<String>, now: Instant, zone: ZoneId,
        episodesForShow: (Show) -> Sequence<Episode> = { it.episodes.asSequence() },
        checkActive: () -> Unit = {}): BrinkReleaseSchedule {
        val today = now.atZone(zone).toLocalDate()
        val historyStart = today.minusDays(HISTORY_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMs = now.toEpochMilli()
        val released = mutableListOf<BrinkReleaseRow>()
        val pendingByDay = List(WEEK_DAYS) { mutableListOf<BrinkReleaseRow>() }
        for (show in shows) {
            checkActive()
            if (show.id !in followed || show.id == "local-files" || BrinkYouTubeFeedUrl.isFeedUrl(show.feedUrl)) continue
            val recent = recentReleases(episodesForShow(show), zone, historyStart, nowMs)
            val latest = recent.lastEntry() ?: continue
            val dates = recent.navigableKeySet().toList()
            val info = cadence(dates)
            val row = BrinkReleaseRow(show.id, show.title, show.artwork, show.artworkUrl,
                cadence = info?.cadence, weekday = info?.weekday)
            if (latest.key == today) {
                val episode = latest.value
                val silence = comebackSilence(dates)
                val kind = when {
                    silence != null -> BrinkReleaseKind.Comeback
                    info?.cadence == BrinkReleaseCadence.Weekly && info.weekday != null &&
                        weekdayDistance(today.dayOfWeek, info.weekday) > 1 -> BrinkReleaseKind.Surprise
                    else -> BrinkReleaseKind.Released
                }
                released += row.copy(artwork = episode.artwork, artworkUrl = episode.artworkUrl.ifBlank { show.artworkUrl },
                    episodeId = episode.id, episodeTitle = episode.title, kind = kind, publishedAt = episode.publishedAt,
                    durationSeconds = episode.durationSeconds.coerceAtLeast(0), silentDays = silence ?: 0, episode = episode)
            }
            if (info == null || !active(info, dates.last(), today)) continue
            val weekdays = predictedWeekdays(info, dates)
            for (offset in 0 until WEEK_DAYS) {
                val date = today.plusDays(offset.toLong())
                if (date.dayOfWeek !in weekdays || (offset == 0 && latest.key == today)) continue
                pendingByDay[offset] += row.copy(estimatedAt = estimate(recent, date, zone,
                    weekly = info.cadence == BrinkReleaseCadence.Weekly))
            }
        }
        val byName = compareBy<BrinkReleaseRow, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.showId }
        val week = List(WEEK_DAYS) { offset ->
            val rows = if (offset == 0) released + pendingByDay[0] else pendingByDay[offset]
            BrinkReleaseDay(today.plusDays(offset.toLong()), clockOrder(rows))
        }
        return BrinkReleaseSchedule(released.sortedWith(byName), pendingByDay[0].sortedWith(byName),
            pendingByDay[1].sortedWith(byName), today, week)
    }

    /** Predicted or published time, then name; rows without a time go last. */
    fun clockOrder(rows: List<BrinkReleaseRow>): List<BrinkReleaseRow> = rows.sortedWith(
        compareBy<BrinkReleaseRow> { it.sortTime == null }.thenBy { it.sortTime }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.showId })

    /** Cadence of a show from the episodes the caller already holds (the show page's loaded window). */
    fun cadence(episodes: Sequence<Episode>, zone: ZoneId, now: Instant): BrinkCadenceInfo? {
        val start = now.atZone(zone).toLocalDate().minusDays(HISTORY_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        return cadence(recentReleases(episodes, zone, start, now.toEpochMilli()).navigableKeySet().toList())
    }

    /** [dates] are ascending civil release days, at most [SAMPLE_SIZE]. Null below four days: not a rhythm. */
    fun cadence(dates: List<LocalDate>): BrinkCadenceInfo? {
        if (dates.size < MINIMUM_SAMPLE) return null
        val median = median(dates.zipWithNext { earlier, later -> ChronoUnit.DAYS.between(earlier, later).toDouble() })
            ?: return null
        val cadence = when {
            median < DAILY_CEILING -> BrinkReleaseCadence.Daily
            median < WEEKLY_CEILING -> BrinkReleaseCadence.Weekly
            median < BIWEEKLY_CEILING -> BrinkReleaseCadence.Biweekly
            median < MONTHLY_CEILING -> BrinkReleaseCadence.Monthly
            else -> BrinkReleaseCadence.Occasional
        }
        val weekday = if (cadence != BrinkReleaseCadence.Weekly) null else dates.groupingBy { it.dayOfWeek }.eachCount()
            .maxByOrNull { it.value }?.takeIf { it.value >= dates.size * DOMINANCE }?.key
        return BrinkCadenceInfo(cadence, weekday, median)
    }

    private fun active(info: BrinkCadenceInfo, latest: LocalDate, day: LocalDate): Boolean {
        val limit = when (info.cadence) {
            BrinkReleaseCadence.Daily -> DAILY_ACTIVE_DAYS
            BrinkReleaseCadence.Weekly -> WEEKLY_ACTIVE_DAYS
            else -> return false
        }
        return ChronoUnit.DAYS.between(latest, day) <= limit
    }

    private fun predictedWeekdays(info: BrinkCadenceInfo, dates: List<LocalDate>): Set<DayOfWeek> = when (info.cadence) {
        // Weekend episodes need evidence so weekday news does not appear on Saturday and Sunday.
        BrinkReleaseCadence.Daily -> dates.mapTo(HashSet()) { it.dayOfWeek }.let { seen ->
            DayOfWeek.entries.filter { it.value <= 5 || it in seen }.toSet()
        }
        BrinkReleaseCadence.Weekly -> setOfNotNull(info.weekday)
        else -> emptySet()
    }

    /**
     * Days of silence when today's episode ends a break: at least 30 days and four times the usual gap, measured
     * over at least three earlier gaps so the silence cannot raise its own bar. Null otherwise.
     */
    fun comebackSilence(dates: List<LocalDate>): Int? {
        if (dates.size < COMEBACK_BASELINE_GAPS + 2) return null
        val silence = ChronoUnit.DAYS.between(dates[dates.size - 2], dates.last())
        if (silence < COMEBACK_MINIMUM_DAYS) return null
        val baseline = dates.dropLast(1).zipWithNext { earlier, later -> ChronoUnit.DAYS.between(earlier, later).toDouble() }
            .filter { it > 0 }
        if (baseline.size < COMEBACK_BASELINE_GAPS) return null
        val usual = median(baseline)?.takeIf { it > 0 } ?: return null
        return if (silence >= usual * COMEBACK_MULTIPLIER) silence.toInt() else null
    }

    private fun weekdayDistance(a: DayOfWeek, b: DayOfWeek): Int {
        val difference = Math.floorMod(a.value - b.value, 7)
        return minOf(difference, 7 - difference)
    }

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
    }

    /** Recent civil days only. Keep one episode per day and discard older rows as we go. */
    private fun recentReleases(episodes: Sequence<Episode>, zone: ZoneId, start: Long, now: Long): TreeMap<LocalDate, Episode> {
        val days = TreeMap<LocalDate, Episode>()
        var cutoff = start
        for (episode in episodes) {
            if (episode.publishedAt !in cutoff..now || episode.publishedAt <= 0L) continue
            if (episode.mimeType == BrinkYouTubeFeedUrl.MIME_TYPE ||
                (episode.audio.contains("youtu", ignoreCase = true) && BrinkYouTubeFeedUrl.isWatchUrl(episode.audio))) continue
            val day = Instant.ofEpochMilli(episode.publishedAt).atZone(zone).toLocalDate()
            val earlier = days[day]
            if (earlier == null || episode.publishedAt > earlier.publishedAt) days[day] = episode
            if (days.size > SAMPLE_SIZE) days.pollFirstEntry()
            if (days.size == SAMPLE_SIZE) cutoff = days.firstKey().atStartOfDay(zone).toInstant().toEpochMilli()
        }
        return days
    }

    /** A circular cluster keeps times on either side of midnight close together. */
    private fun estimate(recent: Map<LocalDate, Episode>, date: LocalDate, zone: ZoneId, weekly: Boolean): Instant? {
        val minutes = recent.entries.mapNotNull { (day, episode) ->
            if (weekly && day.dayOfWeek != date.dayOfWeek) return@mapNotNull null
            val local = Instant.ofEpochMilli(episode.publishedAt).atZone(zone)
            local.hour * 60 + local.minute
        }
        if (minutes.size < 3) return null
        fun delta(from: Int, to: Int) = Math.floorMod(to - from + MINUTES_PER_DAY / 2, MINUTES_PER_DAY) - MINUTES_PER_DAY / 2
        val anchor = minutes.minBy { minute -> minutes.sumOf { kotlin.math.abs(delta(minute, it)) } }
        val inliers = minutes.map { delta(anchor, it) }.filter { kotlin.math.abs(it) <= 120 }
        if (inliers.size < 3 || inliers.size * 4 < minutes.size * 3) return null
        val estimate = Math.floorMod(anchor + inliers.average().roundToInt(), MINUTES_PER_DAY)
        return date.atTime(estimate / 60, estimate % 60).atZone(zone).toInstant()
    }
}

private data class ReleaseScheduleRequest(
    val epoch: Long, val followed: Set<String>, val catalogVersion: Long, val date: LocalDate, val zone: ZoneId,
) {
    fun matchesDayAndLibrary(other: ReleaseScheduleRequest): Boolean = epoch == other.epoch && followed == other.followed &&
        date == other.date && zone == other.zone
}

private data class CachedReleaseSchedule(val request: ReleaseScheduleRequest, val schedule: BrinkReleaseSchedule)

internal data class BrinkExpectedReleaseState(
    val schedule: BrinkReleaseSchedule?, val now: ZonedDateTime, val retry: (() -> Unit)?,
)

/** Inbox and the schedule page share one small schedule derived from local catalog dates. */
@Composable
internal fun rememberBrinkExpectedReleases(state: BrinkState, model: BrinkViewModel, enabled: Boolean): BrinkExpectedReleaseState {
    val active = enabled && state.loaded && !state.restoring && !state.loadFailed
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by key(active, lifecycle) {
        produceState(ZonedDateTime.now()) {
            if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    value = ZonedDateTime.now()
                    delay(60_000L - Math.floorMod(value.toInstant().toEpochMilli(), 60_000L))
                }
            }
        }
    }
    val epoch = BrinkStorage.restoreEpoch()
    val key = BrinkPageMemory.key("expected-releases")
    var cached by remember(key) { mutableStateOf(BrinkPageMemory.get<CachedReleaseSchedule>(key)) }
    val request = ReleaseScheduleRequest(epoch, state.followed, state.catalogVersion, now.toLocalDate(), now.zone)
    var failed by remember(request) { mutableStateOf(false) }
    var attempt by remember(request) { mutableIntStateOf(0) }
    LaunchedEffect(active, model, request, attempt) {
        if (!active || cached?.request == request) return@LaunchedEffect
        failed = false
        val moment = now.toInstant()
        val since = request.date.minusDays(BrinkExpectedReleasePolicy.HISTORY_DAYS)
            .atStartOfDay(request.zone).toInstant().toEpochMilli()
        try {
            val schedule = model.readCatalog { app, check ->
                BrinkExpectedReleasePolicy.schedule(state.shows, request.followed, moment, request.zone, episodesForShow = { show ->
                    BrinkCatalogStore.releasePreviews(app, show.id, since, moment.toEpochMilli(), request.zone,
                        BrinkExpectedReleasePolicy.SAMPLE_SIZE, check)
                }, checkActive = check)
            }
            cached = BrinkPageMemory.remember(key, CachedReleaseSchedule(request, schedule))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val schedule = cached?.takeIf { it.request.matchesDayAndLibrary(request) }?.schedule
    return BrinkExpectedReleaseState(schedule, now, if (failed && schedule == null) ({ attempt++ }) else null)
}

@Composable
internal fun BrinkNextReleaseCard(release: BrinkReleaseRow, now: ZonedDateTime, openSchedule: () -> Unit,
    modifier: Modifier = Modifier) {
    val palette = rememberArtworkCardColors(release.artwork, release.artworkUrl)
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val estimate = release.estimatedAt
    val timing = if (estimate == null) stringResource(R.string.brink_inbox_release_time_unconfirmed) else {
        val label = if (estimate.isAfter(now.toInstant())) R.string.brink_inbox_release_today_around
            else R.string.brink_inbox_release_usually_out_by
        stringResource(label, rememberReleaseTimeFormatter(now.zone).format(estimate))
    }
    val details: @Composable () -> Unit = {
        Text(release.title, style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = if (largeText) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(BrinkSymbols.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(timing, style = MaterialTheme.typography.labelLarge)
        }
    }
    Surface(onClick = openSchedule, modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = palette.background, contentColor = palette.onSurface) {
        Column(Modifier.padding(BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(release.artwork, size = if (largeText) 48.dp else 72.dp, cornerRadius = 16.dp,
                    artworkUrl = release.artworkUrl, showPlaceholder = true, sampleColorsFromImage = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(stringResource(R.string.brink_inbox_next_release),
                        style = MaterialTheme.typography.labelMediumEmphasized, color = palette.onSurfaceVariant)
                    if (!largeText) details()
                }
                BrinkMorphingBadge(MaterialShapes.Circle, MaterialShapes.Cookie9Sided,
                    containerColor = palette.primaryContainer, size = 44.dp) {
                    Icon(BrinkSymbols.ArrowForward, contentDescription = null, tint = palette.onPrimaryContainer)
                }
            }
            // Let the title and estimated time use the entire card width at accessibility sizes.
            if (largeText) details()
        }
    }
}

/** Locale time ("9:00 AM" / "09:00") following the phone's 24-hour setting. */
@Composable
internal fun rememberReleaseTimeFormatter(zone: ZoneId): DateTimeFormatter {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val use24HourTime = android.text.format.DateFormat.is24HourFormat(context)
    return remember(zone, locale, use24HourTime) {
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, if (use24HourTime) "Hm" else "hm")
        DateTimeFormatter.ofPattern(pattern, locale).withZone(zone)
    }
}

/** "Back after 3 months": days under 60, months under a year, then years and months. */
@Composable
private fun comebackSpan(days: Int): String {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val span = when {
        days < 60 -> resources.getQuantityString(R.plurals.brink_p15_span_days, days, days)
        days < 365 -> (days / 30).let { resources.getQuantityString(R.plurals.brink_p15_span_months, it, it) }
        else -> {
            val years = days / 365
            val months = (days % 365) / 30
            val yearText = resources.getQuantityString(R.plurals.brink_p15_span_years, years, years)
            if (months == 0) yearText else stringResource(R.string.brink_p15_span_pair, yearText,
                resources.getQuantityString(R.plurals.brink_p15_span_months, months, months))
        }
    }
    return stringResource(R.string.brink_p15_back_after, span)
}

/** The greeting and sentence above a day's schedule (iPhone ExpectedReleaseBriefing). */
@Composable
private fun releaseBriefing(day: BrinkReleaseDay, offset: Int, now: ZonedDateTime, format: DateTimeFormatter,
    locale: java.util.Locale): Pair<String, String> {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val total = day.rows.size
    if (offset == 0) {
        val greeting = stringResource(when (now.hour) {
            in 0..11 -> R.string.brink_p15_good_morning
            in 12..16 -> R.string.brink_p15_good_afternoon
            else -> R.string.brink_p15_good_evening
        })
        val moment = now.toInstant()
        val pending = day.rows.filter { it.pending }
        val released = total - pending.size
        val hours = pending.mapNotNull { it.estimatedAt }.filter { it.isAfter(moment) }.maxOrNull()?.let {
            ((java.time.Duration.between(moment, it).toMinutes() + 59) / 60).toInt().coerceAtLeast(1)
        }
        val hoursPhrase = hours?.let { if (it == 1) stringResource(R.string.brink_p15_next_hour)
            else resources.getQuantityString(R.plurals.brink_p15_next_hours, it, it) }
        val body = when {
            released > 0 && pending.isNotEmpty() -> if (hoursPhrase != null)
                resources.getQuantityString(R.plurals.brink_p15_briefing_mixed_hours, total, total, released, pending.size, hoursPhrase)
                else resources.getQuantityString(R.plurals.brink_p15_briefing_mixed, total, total, released, pending.size)
            pending.isNotEmpty() -> if (hoursPhrase != null)
                resources.getQuantityString(R.plurals.brink_p15_briefing_pending_hours, total, total, hoursPhrase)
                else resources.getQuantityString(R.plurals.brink_p15_briefing_pending, total, total)
            else -> resources.getQuantityString(R.plurals.brink_p15_briefing_all_out, total, total)
        }
        return greeting to body
    }
    val earliest = day.rows.mapNotNull { it.estimatedAt }.minOrNull()?.let(format::format)
    if (offset == 1) {
        val body = if (earliest != null) resources.getQuantityString(R.plurals.brink_p15_briefing_tomorrow_time, total, total, earliest)
            else resources.getQuantityString(R.plurals.brink_p15_briefing_tomorrow, total, total)
        return stringResource(R.string.brink_p15_tomorrow) to body
    }
    val weekday = day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, locale)
    val body = if (earliest != null) resources.getQuantityString(R.plurals.brink_p15_briefing_day_time, total, total, weekday, earliest)
        else resources.getQuantityString(R.plurals.brink_p15_briefing_day, total, total, weekday)
    return weekday to body
}

@Composable
internal fun BrinkExpectedReleasesPage(releases: BrinkExpectedReleaseState, hasFollows: Boolean, onBack: () -> Unit,
    openShow: (String) -> Unit, openEpisode: (String) -> Unit, play: (Episode) -> Unit,
    enqueue: (Episode, Boolean) -> Unit, playlistEntry: @Composable (String, () -> Unit) -> BrinkMenuEntry) {
    val schedule = releases.schedule
    BrinkPushedPage(stringResource(R.string.brink_p15_your_schedule), onBack, pinTopInset = true, large = true) { page ->
        val padding = brinkPageContentPadding(horizontal = BrinkSpacing.space200)
        if (schedule == null) {
            LazyColumn(page.fillMaxWidth(), contentPadding = padding) { item {
                val retry = releases.retry
                if (retry == null) BrinkRowSkeletons(episode = true, horizontal = BrinkSpacing.space0)
                else EmptyCollection(stringResource(R.string.brink_inbox_schedule_unavailable), "",
                    icon = BrinkSymbols.CalendarToday, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), BrinkSymbols.Refresh, retry)
                }
            } }
            return@BrinkPushedPage
        }
        val week = schedule.week.ifEmpty { listOf(BrinkReleaseDay(schedule.day,
            BrinkExpectedReleasePolicy.clockOrder(schedule.releasedToday + schedule.expectedToday))) }
        if (week.all { it.rows.isEmpty() }) {
            LazyColumn(page.fillMaxWidth(), contentPadding = padding) { item {
                EmptyCollection(stringResource(R.string.brink_empty_expected_releases),
                    stringResource(if (hasFollows) R.string.brink_inbox_expected_empty else R.string.brink_inbox_expected_no_follows),
                    icon = BrinkSymbols.CalendarToday, centerInList = true)
            } }
            return@BrinkPushedPage
        }
        val locale = LocalConfiguration.current.locales[0]
        val format = rememberReleaseTimeFormatter(releases.now.zone)
        var selected by rememberSaveable(schedule.day) { mutableIntStateOf(0) }
        val offset = selected.coerceIn(0, week.lastIndex)
        val day = week[offset]
        var releasedOpen by rememberSaveable(schedule.day) { mutableStateOf(false) }
        val compact = brinkWindowSizeDp().width < 600
        val released = remember(day) { day.rows.filterNot { it.pending } }
        // On a phone a busy morning folds what already came out, so the list opens on what is still to come.
        val fold = offset == 0 && compact && released.size > 3
        val listed = remember(day, fold) { if (fold) day.rows.filter { it.pending } else day.rows }
        val moment = releases.now.toInstant()
        val nowIndex = if (offset != 0) -1 else listed.indexOfFirst { it.sortTime?.isAfter(moment) != false }
            .let { if (it < 0) listed.size else it }
        val effects = rememberBrinkDeviceProfile().decorativeEffects
        LazyColumn(page.fillMaxWidth(), contentPadding = padding,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            item(key = "week") {
                ReleaseWeek(week, offset, locale) { selected = it }
            }
            if (day.rows.isEmpty()) item(key = "empty-$offset") {
                val weekday = day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, locale)
                EmptyCollection(stringResource(R.string.brink_p15_nothing_expected),
                    stringResource(R.string.brink_p15_nothing_expected_on, weekday), icon = BrinkSymbols.CalendarToday, centerInList = true)
            } else {
                item(key = "briefing-$offset") {
                    val (greeting, body) = releaseBriefing(day, offset, releases.now, format, locale)
                    val (panel, ink) = brinkPastelPanel(0)
                    val (badge, badgeInk) = brinkPastelPair(4)
                    Surface(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space150),
                        shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = ink) {
                        Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                                BrinkMorphingBadge(MaterialShapes.Circle, MaterialShapes.Cookie9Sided, badge, size = 48.dp) {
                                    Icon(BrinkSymbols.CalendarToday, null, tint = badgeInk)
                                }
                                Column(Modifier.weight(1f)) {
                                    val dateFormat = remember(locale) {
                                        DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)
                                    }
                                    Text(dateFormat.format(day.date), style = MaterialTheme.typography.labelLargeEmphasized)
                                    Text(greeting, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
                                }
                            }
                            Text(body, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                // The time marker separates two independently rounded groups.
                fun group(rows: List<BrinkReleaseRow>, section: String) {
                    itemsIndexed(rows, key = { _, row -> "$offset:$section:${row.kind}:${row.showId}" }) { index, row ->
                        ReleaseScheduleRow(row, moment, format, openShow, openEpisode, play, enqueue, playlistEntry,
                            ListItemDefaults.segmentedShapes(index, rows.size), if (effects) Modifier.animateItem() else Modifier)
                    }
                }
                if (nowIndex >= 0 && listed.isNotEmpty()) {
                    group(listed.subList(0, nowIndex), "past")
                    item(key = "now") { ReleaseNowDivider(format.format(moment)) }
                    group(listed.subList(nowIndex, listed.size), "upcoming")
                } else group(listed, "day")
                if (fold) {
                    item(key = "released-fold") {
                        val feedback = LocalBrinkFeedback.current
                        val (color, ink) = brinkPastelPair(2)
                        val expansion = stringResource(if (releasedOpen) R.string.brink_p15_group_expanded else R.string.brink_p15_group_collapsed)
                        SegmentedListItem(onClick = { feedback(BrinkHaptic.Press); releasedOpen = !releasedOpen },
                            shapes = ListItemDefaults.segmentedShapes(0, 1),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = BrinkSpacing.space100).semantics { stateDescription = expansion },
                            leadingContent = {
                                Surface(shape = MaterialTheme.shapes.large, color = color, contentColor = ink) {
                                    Text(released.size.toString(), Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
                                        style = MaterialTheme.typography.titleMediumEmphasized)
                                }
                            },
                            trailingContent = { Icon(if (releasedOpen) BrinkSymbols.KeyboardArrowUp else BrinkSymbols.KeyboardArrowDown, null) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        ) { Text(stringResource(R.string.brink_inbox_released_today), style = MaterialTheme.typography.titleMediumEmphasized) }
                    }
                    if (releasedOpen) group(released, "released")
                }
                item(key = "explanation") {
                    Text(stringResource(R.string.brink_inbox_expected_explanation), Modifier.padding(top = BrinkSpacing.space200),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ReleaseWeek(week: List<BrinkReleaseDay>, offset: Int, locale: java.util.Locale, select: (Int) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val colors = MaterialTheme.colorScheme
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL).withLocale(locale) }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space150)) {
        val cellWidth = (maxWidth - gap * (week.size - 1)) / week.size
        val compact = cellWidth < 40.dp * LocalDensity.current.fontScale
        val labelStyle = MaterialTheme.typography.labelMediumEmphasized
        val numberStyle = MaterialTheme.typography.headlineSmallEmphasized
        val labelFit = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = labelStyle.fontSize)
        val numberFit = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = numberStyle.fontSize)
        BrinkConnectedRow(week.size, Modifier.selectableGroup(), compression = (cellWidth - 48.dp).coerceIn(0.dp, 4.dp)) { index, segment ->
            val day = week[index]
            val checked = index == offset
            val weekday = day.date.dayOfWeek
            val short = if (index == 0) stringResource(R.string.brink_ui_today_2b065c)
                else weekday.getDisplayName(java.time.format.TextStyle.SHORT, locale)
            val label = if (compact || short.length > 5)
                weekday.getDisplayName(java.time.format.TextStyle.NARROW, locale) else short
            val count = resources.getQuantityString(R.plurals.brink_queue_episodes, day.rows.size, day.rows.size)
            FilledTonalToggleButton(checked, onCheckedChange = {
                if (!checked) { feedback(BrinkHaptic.Selection); select(index) }
            }, modifier = segment.modifier.semantics {
                role = Role.RadioButton
                selected = checked
                contentDescription = "${dateFormat.format(day.date)}, $count"
            }, interactionSource = segment.source, shapes = segment.shapes.copy(checkedShape = CircleShape), colors = FilledTonalToggleButtonDefaults.colors(
                containerColor = colors.surfaceContainerHigh,
                contentColor = colors.onSurface,
                checkedContainerColor = colors.inverseSurface, checkedContentColor = colors.inverseOnSurface,
            ), contentPadding = PaddingValues(vertical = BrinkSpacing.space150)) {
                Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(label, style = labelStyle, maxLines = 1, autoSize = labelFit)
                    Text(day.date.dayOfMonth.toString(), style = numberStyle, maxLines = 1, autoSize = numberFit)
                    Box(Modifier.size(width = if (checked) 16.dp else 6.dp, height = 6.dp)
                        .background(if (day.rows.isEmpty()) androidx.compose.ui.graphics.Color.Transparent
                            else LocalContentColor.current, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun ReleaseNowDivider(time: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        val (color, ink) = brinkPastelPair(1)
        Surface(shape = CircleShape, color = color, contentColor = ink) {
            Text(stringResource(R.string.brink_p15_now, time),
                Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space75),
                style = MaterialTheme.typography.labelLargeEmphasized)
        }
        HorizontalDivider(Modifier.weight(1f), thickness = 2.dp, color = color)
    }
}

@Composable
private fun ReleaseScheduleRow(row: BrinkReleaseRow, now: Instant, format: DateTimeFormatter,
    openShow: (String) -> Unit, openEpisode: (String) -> Unit, play: (Episode) -> Unit,
    enqueue: (Episode, Boolean) -> Unit, playlistEntry: @Composable (String, () -> Unit) -> BrinkMenuEntry,
    shapes: ListItemShapes, modifier: Modifier) {
    val feedback = LocalBrinkFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    var menu by remember { mutableStateOf(false) }
    val episode = row.episode
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val detail = when (row.kind) {
        BrinkReleaseKind.Comeback -> comebackSpan(row.silentDays)
        BrinkReleaseKind.Surprise -> stringResource(R.string.brink_p15_surprise_drop)
        BrinkReleaseKind.Released -> null
        BrinkReleaseKind.Expected -> when {
            row.estimatedAt != null && !row.estimatedAt.isAfter(now) -> stringResource(R.string.brink_p15_delayed)
            row.estimatedAt != null -> null
            row.cadence == BrinkReleaseCadence.Daily -> stringResource(R.string.brink_p15_new_daily)
            else -> row.weekday?.let { stringResource(R.string.brink_p15_usually_drops,
                it.getDisplayName(java.time.format.TextStyle.FULL, locale)) }
        }
    }
    val time = row.sortTime?.let(format::format)
    val supporting = buildList {
        if (!row.pending) add(row.title)
        if (row.durationSeconds > 0) add(brinkDuration(row.durationSeconds * 1000, locale, days = false))
        if (detail != null) add(detail)
    }.joinToString(" · ")
    Box(modifier.fillMaxWidth()) {
        SegmentedListItem(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            shapes = shapes,
            onClick = { feedback(BrinkHaptic.Press); if (row.episodeId != null) openEpisode(row.episodeId) else openShow(row.showId) },
            onLongClick = { feedback(BrinkHaptic.Selection); menu = true },
            leadingContent = { Cover(row.artwork, size = 56.dp, cornerRadius = 16.dp, artworkUrl = row.artworkUrl) },
            overlineContent = time?.let { { Text(it, style = MaterialTheme.typography.labelLargeEmphasized) } },
            supportingContent = if (supporting.isEmpty()) null else ({
                Text(supporting, maxLines = 2, overflow = TextOverflow.Ellipsis, color = secondary)
            }),
            trailingContent = if (episode != null) ({
                val (color, ink) = brinkPastelPair(2)
                FilledTonalIconButton(colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = color, contentColor = ink),
                    onClick = { feedback(BrinkHaptic.Press); play(episode) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.PlayArrow, stringResource(R.string.brink_ui_play_436e61))
                }
            }) else null,
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Text(if (row.pending) row.title else row.episodeTitle ?: row.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMediumEmphasized)
        }
        val close = { menu = false }
        if (menu) BrinkGroupedMenu(menu, close, listOf(
            if (episode == null) emptyList() else listOf(
                BrinkMenuEntry(stringResource(R.string.brink_ui_play_436e61), icon = BrinkSymbols.PlayArrow) { close(); play(episode) },
                BrinkMenuEntry(stringResource(R.string.brink_ui_play_next_994ffa), icon = BrinkSymbols.PlaylistPlay) { close(); enqueue(episode, true) },
                BrinkMenuEntry(stringResource(R.string.brink_ui_play_last_2b8d5b), icon = BrinkSymbols.PlaylistAdd) { close(); enqueue(episode, false) },
            ),
            listOfNotNull(
                row.episodeId?.let { playlistEntry(it, close) },
                row.episodeId?.let { id -> BrinkMenuEntry(stringResource(R.string.brink_ui_episode_info_fe6624), icon = BrinkSymbols.Info) { close(); openEpisode(id) } },
                BrinkMenuEntry(stringResource(R.string.brink_ui_go_to_show_7a36ae), icon = BrinkSymbols.Podcasts) { close(); openShow(row.showId) },
            ),
        ))
    }
}

/** The show page's rhythm label ("Every Monday", "Monthly"), or null below four dated release days. */
@Composable
internal fun brinkShowCadenceLabel(show: Show): String? {
    val locale = LocalConfiguration.current.locales[0]
    val info = remember(show.id, show.episodes) {
        BrinkExpectedReleasePolicy.cadence(show.episodes.asSequence(), ZoneId.systemDefault(), Instant.now())
    } ?: return null
    return when (info.cadence) {
        BrinkReleaseCadence.Daily -> stringResource(R.string.brink_p15_cadence_daily)
        BrinkReleaseCadence.Weekly -> info.weekday?.let { stringResource(R.string.brink_p15_cadence_every,
            it.getDisplayName(java.time.format.TextStyle.FULL, locale)) } ?: stringResource(R.string.brink_p15_cadence_weekly)
        BrinkReleaseCadence.Biweekly -> stringResource(R.string.brink_p15_cadence_biweekly)
        BrinkReleaseCadence.Monthly -> stringResource(R.string.brink_p15_cadence_monthly)
        BrinkReleaseCadence.Occasional -> stringResource(R.string.brink_p15_cadence_occasional)
    }
}
