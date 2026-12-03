@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

internal fun brinkDuration(ms: Long, locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val minutes = ms.coerceAtLeast(0) / 60_000
    val hours = minutes / 60; val days = hours / 24
    // English keeps Brink's own compact forms ("1h 41m", "18m"); other languages use ICU's narrow units.
    if (locale.language != "en") BrinkDurationFormats.format(locale, ms, minutes)?.let { return it }
    return when {
        days > 0 -> "${days}d ${hours % 24}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        minutes == 0L && ms > 0 -> {
            val seconds = (ms / 1_000).coerceAtLeast(1)
            if (seconds == 1L) "1 second" else "$seconds seconds"
        }
        else -> "${minutes}m"
    }
}

/** ICU unit formats for [brinkDuration] in languages other than English, kept for the last locale used. */
private object BrinkDurationFormats {
    private class Formats(val locale: java.util.Locale, val narrow: android.icu.text.MeasureFormat, val wide: android.icu.text.MeasureFormat)
    @Volatile private var cached: Formats? = null

    fun format(locale: java.util.Locale, ms: Long, minutes: Long): String? = runCatching {
        val formats = cached?.takeIf { it.locale == locale } ?: android.icu.util.ULocale.forLocale(locale).let { icu ->
            Formats(locale, android.icu.text.MeasureFormat.getInstance(icu, android.icu.text.MeasureFormat.FormatWidth.NARROW),
                android.icu.text.MeasureFormat.getInstance(icu, android.icu.text.MeasureFormat.FormatWidth.WIDE))
        }.also { cached = it }
        val hours = minutes / 60; val days = hours / 24
        fun measure(value: Long, unit: android.icu.util.MeasureUnit) = android.icu.util.Measure(value, unit)
        when {
            days > 0 -> formats.narrow.formatMeasures(measure(days, android.icu.util.MeasureUnit.DAY), measure(hours % 24, android.icu.util.MeasureUnit.HOUR))
            hours > 0 -> formats.narrow.formatMeasures(measure(hours, android.icu.util.MeasureUnit.HOUR), measure(minutes % 60, android.icu.util.MeasureUnit.MINUTE))
            minutes == 0L && ms > 0 -> formats.wide.format(measure((ms / 1_000).coerceAtLeast(1), android.icu.util.MeasureUnit.SECOND))
            else -> formats.narrow.format(measure(minutes, android.icu.util.MeasureUnit.MINUTE))
        }
    }.getOrNull()
}

/** Profile → Listening stats, with a separate yearly recap and share card. */
@Composable
internal fun BrinkStatsScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var recap by rememberSaveable { mutableStateOf(false) }
    var thisYear by rememberSaveable { mutableStateOf(true) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    // The last stats seed the next visit and stay up while they are recalculated (a reset clears them first).
    val statsMemory = BrinkPageMemory.key("stats")
    val result by produceState(BrinkPageMemory.get<Result<BrinkListeningStats>>(statsMemory), refresh, state.restoring) {
        // Retry and reset clear first; only a plain visit keeps the last stats up.
        if (state.restoring || refresh > 0) value = null
        if (state.restoring) return@produceState
        value = try { Result.success(model.listeningStats()).also { BrinkPageMemory.remember(statsMemory, it) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure(failure) }
    }
    val stats = result?.getOrNull()
    val titles = remember(state.shows) { state.shows.associate { it.id to it.title } }
    androidx.activity.compose.BackHandler { if (recap) recap = false else onBack() }
    val year = LocalDate.now().year
    val yearly = remember(stats, year) { stats?.let { BrinkListeningStatsPolicy.recap(it, year) } }
    val listState = rememberLazyListState()
    val recapListState = rememberLazyListState()
    val enabled = state.loaded && !state.restoring && !state.loadFailed
    // One visit's entrances: rows that scroll away and back stay settled instead of replaying.
    val entrances = remember { BrinkListeningEntrances() }
    CompositionLocalProvider(LocalBrinkSettingsAccents provides true, LocalBrinkLiftedPastels provides true,
        LocalBrinkListeningEntrances provides entrances) {
        BrinkSubpageTransition(recap, depth = { if (it) 1 else 0 }, label = "Listening recap") { showingRecap ->
            LazyColumn(Modifier.fillMaxSize(), state = if (showingRecap) recapListState else listState,
                contentPadding = PaddingValues(start = BrinkSpacing.large, end = BrinkSpacing.large,
                    top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.gutter),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                item(key = "stats-toolbar") {
                    BrinkPageHeader(if (showingRecap) stringResource(R.string.brink_ui_your_in_podcasts_4af0f8, year) else brinkUiLabel("Listening stats"),
                        onBack = if (showingRecap) ({ recap = false }) else onBack)
                }
                if (!showingRecap) item(key = "stats-range") { BrinkStatsRange(thisYear) { thisYear = it } }
                if (stats == null || yearly == null) {
                    item(key = "stats-loading") {
                        if (result?.isFailure == true) {
                            Column(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.section), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.brink_stats_load_failed))
                                TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                            }
                        } else BrinkStatsSkeleton()
                    }
                    return@LazyColumn
                }
                if (showingRecap) {
                    item(key = "stats-recap") { BrinkRecap(yearly, titles, model) { recap = false } }
                    return@LazyColumn
                }
                val scope = year.takeIf { thisYear }
                item(key = "stats-hero") {
                    BrinkStatsHero(if (thisYear) yearly.listenedMs else stats.listenedMs, stats.since.takeUnless { thisYear })
                }
                item(key = "stats-highlights") {
                    BrinkStatsHighlights(stats, state.followed.count { it != "local-files" }, scope)
                }
                item(key = "stats-activity") { BrinkStatsLastDays(stats, scope) }
                if (yearly.topShows.isNotEmpty()) item(key = "stats-shows") {
                    BrinkStatsTopShows(stringResource(R.string.brink_ui_top_shows_this_year_400ee3), yearly.topShows, titles)
                }
                if (!thisYear) item(key = "stats-saved") { BrinkStatsTimeSaved(stats) }
                item(key = "stats-actions") {
                    val (container, ink) = brinkPastelPair(3)
                    val feedback = LocalBrinkFeedback.current
                    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); recap = true }, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = container, contentColor = ink)) {
                        Icon(BrinkSymbols.AutoAwesome, null)
                        Spacer(Modifier.width(BrinkSpacing.medium))
                        Text(brinkUiLabel("Your year"), style = MaterialTheme.typography.titleSmallEmphasized)
                    }
                }
                item(key = "stats-recording") {
                    BrinkSettingsSection(stringResource(R.string.brink_ui_recording_80e8dd), bottomSpacing = 0.dp) {
                        BrinkSettingsSwitch(stringResource(R.string.brink_ui_record_detailed_listening_stats_b548fc),
                            stringResource(R.string.brink_ui_track_time_saved_daily_listening_and_top_shows_on__77fd00),
                            state.librarySettings.collectDetailedStats, enabled) { collect ->
                            model.updateLibrarySettings { it.copy(collectDetailedStats = collect) }
                        }
                        BrinkSettingsAction(stringResource(R.string.brink_ui_reset_listening_stats_a6dc4f), "", BrinkSymbols.RestartAlt, enabled) {
                            confirmReset = true
                        }
                    }
                }
                item(key = "stats-about") {
                    Text(stringResource(R.string.brink_ui_listening_time_includes_this_phone_s_listening_his_fc4b25),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (confirmReset) BrinkAlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text(stringResource(R.string.brink_ui_reset_listening_stats_a6dc4f)) },
        text = { Text(stringResource(R.string.brink_ui_listening_totals_time_saved_and_your_yearly_recap__3854de)) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { confirmReset = false; model.resetListeningStats(); refresh++ }) {
                Text(stringResource(R.string.brink_ui_reset_daee76))
            }
        },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkStatsRange(thisYear: Boolean, onChange: (Boolean) -> Unit) {
    val (checkedColor, checkedInk) = brinkPastelPair(0)
    val feedback = LocalBrinkFeedback.current
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(true to R.string.brink_stats_this_year, false to R.string.brink_stats_all_time).forEach { (year, label) ->
            val checked = year == thisYear
            FilledTonalToggleButton(checked, onCheckedChange = {
                if (!checked) {
                    feedback(BrinkHaptic.Selection)
                    onChange(year)
                }
            }, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shapes = FilledTonalToggleButtonDefaults.shapesFor(52.dp).copy(
                    shape = if (year) ButtonGroupDefaults.connectedLeadingButtonShape else ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = if (year) ButtonGroupDefaults.connectedLeadingButtonPressShape else ButtonGroupDefaults.connectedTrailingButtonPressShape,
                    checkedShape = CircleShape,
                ), colors = FilledTonalToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = checkedColor,
                    checkedContentColor = checkedInk,
                ), contentPadding = PaddingValues(horizontal = BrinkSpacing.medium, vertical = BrinkSpacing.small)) {
                Text(stringResource(label), style = MaterialTheme.typography.titleSmallEmphasized, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun BrinkStatsSkeleton() {
    Column(Modifier.fillMaxWidth().brinkLoadingSemantics(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(BrinkSpacing.large)) {
                val compact = maxWidth < 252.dp || LocalDensity.current.fontScale >= 1.35f
                val metric: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        BrinkSkeletonLine(.58f, 14.dp)
                        BrinkSkeletonBlock(Modifier.fillMaxWidth(.82f).height(56.dp))
                        BrinkSkeletonLine(.66f, 10.dp)
                    }
                }
                if (compact) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    BrinkSkeletonBlock(Modifier.size(56.dp), artwork = true)
                    metric(Modifier.fillMaxWidth())
                } else Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                    metric(Modifier.weight(1f))
                    BrinkSkeletonBlock(Modifier.size(92.dp), artwork = true)
                }
            }
        }
        BoxWithConstraints {
            val tile: @Composable (Modifier) -> Unit = { modifier ->
                Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                        BrinkSkeletonBlock(Modifier.size(44.dp))
                        BrinkSkeletonLine(.45f, 18.dp)
                        BrinkSkeletonLine(.82f)
                    }
                }
            }
            if (maxWidth < 224.dp || LocalDensity.current.fontScale >= 1.4f) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                repeat(2) { tile(Modifier.fillMaxWidth()) }
            } else Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                repeat(2) { tile(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun BrinkStatsHero(listenedMs: Long, since: Long?) {
    val caption = since?.takeIf { it > 0 }?.let {
        stringResource(R.string.brink_stats_since, java.text.DateFormat.getDateInstance().format(java.util.Date(it)))
    }
    BrinkListeningHero(stringResource(R.string.brink_design_listening_time), brinkDuration(listenedMs), caption,
        BrinkSymbols.Headphones, BrinkShapes.StatsHero, accent = 0, valueOrder = listenedMs)
}

@Composable
private fun BrinkStatsHighlights(stats: BrinkListeningStats, followedCount: Int, year: Int?) {
    val values = listOf(
        Triple(followedCount.toString(), "Podcasts followed", BrinkSymbols.Podcasts),
        Triple(BrinkListeningStatsPolicy.daysListened(stats, year).toString(), "Days listened", BrinkSymbols.CalendarToday),
    )
    val tile: @Composable (Int, Modifier) -> Unit = { index, modifier ->
        val (value, label, icon) = values[index]
        val (color, ink) = brinkPastelPanel(index + 1)
        val (badge, badgeInk) = brinkPastelPair(index + 3)
        val shape = if (index == 0) MaterialShapes.Clover4Leaf else MaterialShapes.Cookie6Sided
        Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = color, contentColor = ink) {
            Column(Modifier.padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                BrinkShapedIcon(icon, shape, badge, badgeInk, size = 44.dp)
                BrinkListeningValue(value, MaterialTheme.typography.headlineMediumEmphasized)
                Text(brinkUiLabel(label), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 224.dp || LocalDensity.current.fontScale >= 1.4f) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                values.indices.forEach { tile(it, Modifier.fillMaxWidth()) }
            }
        } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            values.indices.forEach { tile(it, Modifier.weight(1f).fillMaxHeight()) }
        }
    }
}

@Composable
private fun BrinkStatsTimeSaved(stats: BrinkListeningStats) {
    val scheme = MaterialTheme.colorScheme
    val parts = listOf(
        Triple("Variable speed", stats.speedSavedMs, BrinkSymbols.Speed),
        Triple("Trim silence", stats.trimSavedMs, BrinkSymbols.ContentCut),
        Triple("Skipping", stats.skippedMs, BrinkSymbols.FastForward),
        Triple("Intro and outro", stats.autoSkippedMs, BrinkSymbols.SkipNext))
    // Four pastels with ink icons; the bar segments reuse the same colours as a legend.
    val tones = listOf(brinkPastelPair(4), brinkPastelPair(1), brinkPastelPair(2), brinkPastelPair(3))
    BrinkSettingsSection(stringResource(R.string.brink_ui_time_saved_ae8bfe), stringResource(R.string.brink_ui_in_total_9fdc22, brinkDuration(stats.savedMs)), bottomSpacing = 0.dp) {
        val total = stats.savedMs
        val grow = rememberBrinkListeningEntrance(total)
        Row(Modifier.fillMaxWidth().padding(BrinkSpacing.large).height(14.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (total <= 0) Box(Modifier.fillMaxSize().background(scheme.surfaceContainerHighest, CircleShape))
            else parts.forEachIndexed { index, (_, ms, _) ->
                if (ms > 0) Box(Modifier.weight(ms.toFloat()).fillMaxHeight()
                    .graphicsLayer { scaleX = grow.value.coerceIn(0f, 1f) }.background(tones[index].first, CircleShape))
            }
        }
        parts.forEachIndexed { index, (label, ms, icon) ->
            val (container, ink) = tones[index]
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                BrinkShapedIcon(icon, BrinkShapes.TimeSaved[index], container, ink, size = 44.dp)
                Text(brinkUiLabel(label), Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized)
                Surface(shape = CircleShape, color = container, contentColor = ink) {
                    Text(brinkDuration(ms), Modifier.padding(horizontal = BrinkSpacing.medium, vertical = BrinkSpacing.small),
                        style = MaterialTheme.typography.labelLargeEmphasized)
                }
            }
        }
    }
}

@Composable
private fun BrinkStatsLastDays(stats: BrinkListeningStats, year: Int?) {
    val scheme = MaterialTheme.colorScheme
    val today = LocalDate.now()
    val days = remember(stats, year, today) {
        BrinkListeningStatsPolicy.lastDays(stats, today).filter { year == null || it.first.year == year }
    }
    // Same rule as Profile and the recap: only days the player measured playback, never mark-as-played dates.
    val active = remember(days, stats.playedDays) { days.count { (date, _) -> date.toString() in stats.playedDays } }
    val best = days.maxOfOrNull { it.second } ?: 0L
    if (best == 0L) {
        EmptyCollection(stringResource(R.string.brink_empty_recent_listening),
            stringResource(R.string.brink_empty_recent_listening_support), BrinkSymbols.Headphones, compact = true)
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale) }
    BrinkSettingsSection(stringResource(R.string.brink_ui_last_30_days_f8f03f), if (active == 0) stringResource(R.string.brink_ui_best_day_16161d, brinkDuration(best)) else
        pluralStringResource(R.plurals.brink_ui_days_listened_best_day_7164a5, active, active, brinkDuration(best)), bottomSpacing = 0.dp) {
        Column(Modifier.fillMaxWidth().padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            val grow = rememberBrinkListeningEntrance(days)
            val peak = best.coerceAtLeast(1).toFloat()
            val bar = scheme.primary
            // Other days sit between the pastel and the best day's ink; on dark the lifted pastel is dimmed instead.
            val sky = brinkPastelPair(2).first
            val quiet = if (LocalBrinkDarkTheme.current) lerp(sky, scheme.surfaceContainerHigh, .3f) else lerp(sky, scheme.onSurface, .35f)
            val empty = scheme.surfaceContainerHighest
            // One canvas for all 30 pills: empty days are dots, the best day is full strength. Growth reads only in draw.
            val chartDescription = stringResource(R.string.brink_ui_daily_listening_for_the_last_30_days_9b34da)
            Canvas(Modifier.fillMaxWidth().height(112.dp).semantics { contentDescription = chartDescription }) {
                val stride = size.width / days.size
                val width = minOf(12.dp.toPx(), stride * .68f, size.height)
                days.forEachIndexed { index, (_, ms) ->
                    val height = if (ms > 0) maxOf(width, size.height * (ms / peak) * grow.value.coerceIn(0f, 1.1f)).coerceAtMost(size.height) else width
                    drawRoundRect(if (ms <= 0) empty else if (ms == best) bar else quiet,
                        topLeft = Offset(index * stride + (stride - width) / 2, size.height - height), size = Size(width, height),
                        cornerRadius = CornerRadius(width / 2))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                if (days.size > 1) Text(days.first().first.format(dateFormat), style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.brink_ui_today_2b065c), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** Shows the content from the start edge up to [fraction] of its width. Reads [fraction] in draw only. */
private fun Modifier.brinkRevealFromStart(fraction: () -> Float): Modifier = drawWithContent {
    val shown = size.width * fraction().coerceIn(0f, 1f)
    if (shown >= size.width) { drawContent(); return@drawWithContent }
    // Generous vertical bounds: a wave may draw a little outside the indicator's own height.
    val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - shown
    clipRect(left, -size.height, left + shown, size.height * 2) { this@drawWithContent.drawContent() }
}

/** Ranked rows: each rank in its own library shape, with a wavy share-of-the-top bar (flat on low-RAM devices). */
@Composable
private fun BrinkStatsTopShows(heading: String, top: List<Pair<String, Long>>, titles: Map<String, String>) {
    val scheme = MaterialTheme.colorScheme
    val wavy = rememberBrinkDeviceProfile().decorativeEffects
    val grow = rememberBrinkListeningEntrance(top)
    val leader = top.first().second.coerceAtLeast(1).toFloat()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 288.dp || LocalDensity.current.fontScale >= 1.4f
        BrinkSettingsSection(heading, bottomSpacing = 0.dp) {
            top.forEachIndexed { index, (id, ms) ->
                val (container, content) = brinkPastelPair(index)
                Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                    BrinkShapedBadge(BrinkShapes.Ranks[index % BrinkShapes.Ranks.size], container, size = 44.dp) {
                        Text("${index + 1}", style = MaterialTheme.typography.titleMediumEmphasized, color = content)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        val title = titles[id] ?: stringResource(R.string.brink_ui2_stats_unfollowed_podcast)
                        val duration: @Composable () -> Unit = {
                            Text(brinkDuration(ms), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                        }
                        if (compact) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            duration()
                        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            duration()
                        }
                        val share = (ms / leader).coerceIn(0f, 1f)
                        // Material also reads progress in semantics, so it stays a plain value; the entrance wipes in at draw.
                        if (wavy) LinearWavyProgressIndicator(progress = { share }, Modifier.fillMaxWidth().brinkRevealFromStart { grow.value },
                            color = scheme.primary, trackColor = scheme.surfaceContainerHighest, amplitude = { 1f }, waveSpeed = 0.dp)
                        else LinearProgressIndicator(progress = { share }, Modifier.fillMaxWidth(), color = scheme.primary,
                            trackColor = scheme.surfaceContainerHighest)
                    }
                }
            }
        }
    }
}

private data class BrinkStatsAction(val label: String, val icon: ImageVector, val enabled: Boolean = true, val onClick: () -> Unit)

/** Tonal secondary action joined to a filled primary one, as a native connected button group. */
@Composable
private fun BrinkStatsActions(leading: BrinkStatsAction, trailing: BrinkStatsAction) {
    val sources = remember { List(2) { MutableInteractionSource() } }
    val feedback = LocalBrinkFeedback.current
    ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
        customItem(buttonGroupContent = {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); leading.onClick() }, enabled = leading.enabled, interactionSource = sources[0],
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[0], 4.dp)) {
                Icon(leading.icon, null); Spacer(Modifier.width(BrinkSpacing.medium)); Text(brinkUiLabel(leading.label))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(leading.label)) }, enabled = leading.enabled,
            onClick = { menu.dismiss(); leading.onClick() }) })
        customItem(buttonGroupContent = {
            Button(onClick = { feedback(BrinkHaptic.Press); trailing.onClick() }, enabled = trailing.enabled, interactionSource = sources[1],
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[1], 4.dp)) {
                Icon(trailing.icon, null); Spacer(Modifier.width(BrinkSpacing.medium)); Text(brinkUiLabel(trailing.label))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(trailing.label)) }, enabled = trailing.enabled,
            onClick = { menu.dismiss(); trailing.onClick() }) })
    }
}

@Composable
private fun BrinkRecap(recap: BrinkListeningStatsPolicy.Recap, titles: Map<String, String>, model: BrinkViewModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
        BrinkListeningHero(stringResource(R.string.brink_design_listening_time), brinkDuration(recap.listenedMs),
            caption = null, BrinkSymbols.AutoAwesome, BrinkShapes.RecapHero, accent = 3, valueOrder = recap.listenedMs, recap = true)
        val bestDay = recap.topDay?.let { (day, _) -> java.time.format.DateTimeFormatter.ofPattern("d MMM").format(LocalDate.parse(day)) }
        val metrics = listOf(
            Triple(recap.daysListened.toString(), pluralStringResource(R.plurals.brink_ui2_stats_days_label, recap.daysListened), MaterialShapes.Cookie9Sided),
            Triple(recap.episodes.toString(), pluralStringResource(R.plurals.brink_ui2_stats_episodes_label, recap.episodes), MaterialShapes.Clover4Leaf),
            Triple(bestDay ?: "–", recap.topDay?.let { stringResource(R.string.brink_ui2_stats_best_day_value, brinkDuration(it.second)) }
                ?: stringResource(R.string.brink_ui2_stats_best_day), MaterialShapes.Cookie6Sided),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.4f) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    metrics.forEachIndexed { index, (value, label, polygon) ->
                        val (container, _) = brinkPastelPair(index)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                            BrinkShapedBadge(polygon, container, size = 48.dp) {}
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                                Text(value, style = MaterialTheme.typography.titleLargeEmphasized)
                                Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                metrics.forEachIndexed { index, (value, label, polygon) ->
                    val (container, content) = brinkPastelPair(index)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        BrinkShapedBadge(polygon, container, size = 88.dp) {
                            Text(value, style = MaterialTheme.typography.titleLargeEmphasized, color = content,
                                textAlign = TextAlign.Center)
                        }
                        Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        if (recap.topShows.isNotEmpty()) {
            BrinkStatsTopShows(stringResource(R.string.brink_ui_your_top_shows_f81924), recap.topShows, titles)
        } else Text(stringResource(R.string.brink_ui_listen_to_a_few_episodes_and_your_top_shows_will_a_97d1bf), color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        val unknownTitle = stringResource(R.string.brink_ui2_stats_a_podcast)
        BrinkStatsActions(
            BrinkStatsAction("Back", BrinkSymbols.ArrowBack, onClick = onBack),
            BrinkStatsAction("Share my year", BrinkSymbols.Share, enabled = recap.listenedMs > 0) {
                model.shareRecap(recap, recap.topShows.map { titles[it.first] ?: unknownTitle })
            })
    }
}

/** Story-format recap image: black and white, matching share cards. */
internal object BrinkRecapCard {
    fun render(context: android.content.Context, recap: BrinkListeningStatsPolicy.Recap, topTitles: List<String>): Bitmap {
        val resources = context.resources
        val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap); canvas.drawColor(android.graphics.Color.BLACK)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        val grey = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8B8B8.toInt() }
        var y = 320f
        fun line(text: String, paint: Paint, size: Float, gap: Float, bold: Boolean = false) {
            paint.textSize = size; paint.isFakeBoldText = bold
            canvas.drawText(text.take(40), 96f, y, paint); y += gap
        }
        line(resources.getString(R.string.brink_ui2_recap_card_title, recap.year), grey, 56f, 200f)
        line(brinkDuration(recap.listenedMs), white, 180f, 120f, bold = true)
        line(resources.getString(R.string.brink_ui2_recap_card_summary,
            resources.getQuantityString(R.plurals.brink_ui2_recap_days, recap.daysListened, recap.daysListened),
            resources.getQuantityString(R.plurals.brink_queue_episodes, recap.episodes, recap.episodes)), grey, 48f, 200f)
        if (topTitles.isNotEmpty()) { line(resources.getString(R.string.brink_ui2_recap_top_shows), grey, 52f, 96f)
            topTitles.take(5).forEachIndexed { index, title -> line("${index + 1}. $title", white, 56f, 92f) } }
        grey.textSize = 40f; canvas.drawText("Brink", 96f, 1820f, grey)
        return bitmap
    }
}
