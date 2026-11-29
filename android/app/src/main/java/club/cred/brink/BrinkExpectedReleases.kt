@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.TreeMap

internal data class BrinkReleaseRow(
    val showId: String,
    val title: String,
    val artwork: Int,
    val artworkUrl: String,
    val episodeId: String? = null,
    val episodeTitle: String? = null,
)

internal data class BrinkReleaseSchedule(
    val releasedToday: List<BrinkReleaseRow>,
    val expectedToday: List<BrinkReleaseRow>,
    val expectedTomorrow: List<BrinkReleaseRow>,
)

internal object BrinkExpectedReleasePolicy {
    private const val SAMPLE_SIZE = 8
    private const val MINIMUM_SAMPLE = 4

    fun schedule(shows: List<Show>, followed: Set<String>, now: Instant, zone: ZoneId,
        checkActive: () -> Unit = {}): BrinkReleaseSchedule {
        val today = now.atZone(zone).toLocalDate()
        val tomorrow = today.plusDays(1)
        val historyStart = today.minusDays(120).atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMs = now.toEpochMilli()
        val released = mutableListOf<BrinkReleaseRow>()
        val expected = mutableListOf<BrinkReleaseRow>()
        val next = mutableListOf<BrinkReleaseRow>()
        for (show in shows) {
            checkActive()
            if (show.id !in followed || show.id == "local-files") continue
            val recent = recentReleases(show.episodes, zone, historyStart, nowMs)
            val latest = recent.lastEntry() ?: continue
            val row = BrinkReleaseRow(show.id, show.title, show.artwork, show.artworkUrl)
            if (latest.key == today) {
                val episode = latest.value
                released += row.copy(artwork = episode.artwork, artworkUrl = episode.artworkUrl.ifBlank { show.artworkUrl },
                    episodeId = episode.id, episodeTitle = episode.title)
            }
            val weekdays = expectedWeekdays(recent.navigableKeySet().toList(), today)
            if (latest.key != today && today.dayOfWeek in weekdays) expected += row
            if (tomorrow.dayOfWeek in weekdays) next += row
        }
        val byName = compareBy<BrinkReleaseRow, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.showId }
        return BrinkReleaseSchedule(released.sortedWith(byName), expected.sortedWith(byName), next.sortedWith(byName))
    }

    /** Recent civil days only. Keep one episode per day and discard older rows as we go. */
    private fun recentReleases(episodes: List<Episode>, zone: ZoneId, start: Long, now: Long): TreeMap<LocalDate, Episode> {
        val days = TreeMap<LocalDate, Episode>()
        var cutoff = start
        for (episode in episodes) {
            if (episode.publishedAt !in cutoff..now || episode.publishedAt <= 0L) continue
            val day = Instant.ofEpochMilli(episode.publishedAt).atZone(zone).toLocalDate()
            val earlier = days[day]
            if (earlier == null || episode.publishedAt > earlier.publishedAt) days[day] = episode
            if (days.size > SAMPLE_SIZE) days.pollFirstEntry()
            if (days.size == SAMPLE_SIZE) cutoff = days.firstKey().atStartOfDay(zone).toInstant().toEpochMilli()
        }
        return days
    }

    private fun expectedWeekdays(dates: List<LocalDate>, today: LocalDate): Set<DayOfWeek> {
        if (dates.size < MINIMUM_SAMPLE) return emptySet()
        val gaps = dates.zipWithNext { earlier, later -> ChronoUnit.DAYS.between(earlier, later) }.sorted()
        val median = (gaps[(gaps.size - 1) / 2] + gaps[gaps.size / 2]) / 2.0
        val daysSinceLast = ChronoUnit.DAYS.between(dates.last(), today)
        val weekdays = dates.map { it.dayOfWeek }
        if (median <= 2 && daysSinceLast <= 4) {
            // Weekend episodes need evidence so weekday news does not appear on Saturday and Sunday.
            return DayOfWeek.values().filter { it.value <= 5 || it in weekdays }.toSet()
        }
        if (median !in 5.0..10.0 || daysSinceLast > 14) return emptySet()
        val dominant = weekdays.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return emptySet()
        return if (dominant.value * 4 >= dates.size * 3) setOf(dominant.key) else emptySet()
    }
}

@Composable
internal fun BrinkExpectedReleasesSheet(shows: List<Show>, followed: Set<String>, catalogVersion: Long, model: BrinkViewModel, onDismiss: () -> Unit,
    openShow: (String) -> Unit, openEpisode: (String) -> Unit) {
    // The last schedule for these follows opens the sheet at its full height; starting empty grew it mid-open.
    val scheduleMemory = BrinkPageMemory.key("releases:${followed.size}:${followed.hashCode()}")
    val schedule by produceState(BrinkPageMemory.get<BrinkReleaseSchedule>(scheduleMemory), shows, followed, catalogVersion) {
        try {
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            val since = now.atZone(zone).toLocalDate().minusDays(120).atStartOfDay(zone).toInstant().toEpochMilli()
            val recent = model.recentShowPreviews(shows, followed, since, includeUndated = false)
            value = BrinkPageMemory.remember(scheduleMemory, withContext(Dispatchers.Default) {
                BrinkExpectedReleasePolicy.schedule(recent, followed, now, zone) { ensureActive() }
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A changed catalog restarts the calculation. */ }
    }
    BrinkSheet(onDismiss, closeOnFold = true) { dismiss ->
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brink_inbox_expected_releases), Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = dismiss) { Text(brinkUiLabel("Done")) }
                }
            }
            val current = schedule
            if (current == null) item {
                BrinkRowSkeletons(artworkSize = 44.dp, trailing = true)
            } else {
                val sections = listOf(
                    R.string.brink_inbox_expected_today to current.expectedToday,
                    R.string.brink_inbox_released_today to current.releasedToday,
                    R.string.brink_inbox_expected_tomorrow to current.expectedTomorrow,
                )
                if (sections.all { it.second.isEmpty() }) item {
                    EmptyCollection(stringResource(R.string.brink_empty_expected_releases),
                        stringResource(if (followed.isEmpty()) R.string.brink_inbox_expected_no_follows else R.string.brink_inbox_expected_empty),
                        Icons.Default.CalendarToday, compact = true)
                } else {
                    item {
                        Text(stringResource(R.string.brink_inbox_expected_explanation), Modifier.padding(bottom = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    sections.filter { it.second.isNotEmpty() }.forEach { (heading, rows) ->
                        item(key = heading) {
                            Text(stringResource(heading), Modifier.padding(top = 12.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
                        }
                        items(rows, key = { "$heading:${it.showId}" }) { row ->
                            ListItem(
                                leadingContent = { Cover(row.artwork, size = 44.dp, artworkUrl = row.artworkUrl) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                supportingContent = row.episodeTitle?.let { title ->
                                    { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                onClick = { if (row.episodeId != null) openEpisode(row.episodeId) else openShow(row.showId) },
                            ) { Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
}
