@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle as DateTextStyle

/** Everything the stats cards draw, derived once per stats record and range. */
internal data class BrinkStatsInsightsView(
    val year: Int?,
    val today: LocalDate,
    val firstDay: DayOfWeek,
    val listenedMs: Long,
    val shows: List<Pair<String, Long>>,
    val daysListened: Int,
    val dailyAverageMs: Long,
    val streaks: BrinkListeningInsights.Streaks,
    val heatYears: List<Int>,
    val months: List<Pair<YearMonth, Long>>,
    val weekdays: List<Pair<DayOfWeek, Long>>,
    val genres: List<BrinkListeningInsights.Genre>,
    val persona: BrinkListeningInsights.Persona?,
) {
    val hasListening: Boolean get() = months.any { it.second > 0 } || weekdays.any { it.second > 0 }

    companion object {
        fun build(stats: BrinkListeningStats, year: Int?, today: LocalDate, firstDay: DayOfWeek,
            genreOf: Map<String, String?>): BrinkStatsInsightsView {
            val shows = BrinkListeningInsights.shows(stats, year)
            val listened = if (year == null) stats.listenedMs else BrinkListeningStatsPolicy.recap(stats, year).listenedMs
            val streaks = BrinkListeningInsights.streaks(stats, today)
            val weekdays = BrinkListeningInsights.weekdays(stats, year, firstDay)
            val genres = BrinkListeningInsights.genres(shows) { genreOf[it] }
            return BrinkStatsInsightsView(year, today, firstDay, listened, shows, BrinkListeningStatsPolicy.daysListened(stats, year),
                BrinkListeningInsights.dailyAverageMs(stats, today, year), streaks,
                BrinkListeningInsights.heatmapYears(stats, today).take(2), BrinkListeningInsights.months(stats, today, year),
                weekdays, genres, BrinkListeningInsights.persona(listened, shows, genres, weekdays, streaks))
        }
    }
}

/**
 * The one card style on the page: a quiet heading (with an optional trailing control) over a single low container.
 * No per-row segments or tinted headings, so each card reads as one object.
 */
@Composable
internal fun BrinkStatsCard(title: String, modifier: Modifier = Modifier, subtitle: String? = null,
    action: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            action?.invoke()
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200), content = content)
        }
    }
}

/**
 * Connected toggle buttons; the checked one rounds into a pill. [compact] wraps its content for a card's trailing
 * slot instead of filling the row.
 */
@Composable
internal fun BrinkStatsToggle(labels: List<String>, selected: Int, accent: Int = 0, compact: Boolean = false, onSelect: (Int) -> Unit) {
    val (checkedColor, checkedInk) = brinkPastelPair(accent)
    val feedback = LocalBrinkFeedback.current
    val height: Dp = if (compact) 36.dp else 48.dp
    BrinkConnectedRow(labels.size, Modifier.selectableGroup(), scrollable = compact) { index, segment ->
        val label = labels[index]
        val checked = index == selected
        FilledTonalToggleButton(checked, onCheckedChange = {
            if (!checked) { feedback(BrinkHaptic.Selection); onSelect(index) }
        }, modifier = segment.modifier.heightIn(min = height),
            interactionSource = segment.source, shapes = segment.shapes.copy(checkedShape = CircleShape),
            colors = FilledTonalToggleButtonDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = checkedColor,
                checkedContentColor = checkedInk,
            ), contentPadding = PaddingValues(horizontal = if (compact) BrinkSpacing.space150 else BrinkSpacing.space100,
                vertical = BrinkSpacing.space50)) {
            Text(label, style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmallEmphasized,
                textAlign = TextAlign.Center, maxLines = 1)
        }
    }
}

/** Every stats figure reads in hours, so totals compare at a glance ("76h 12m", never "3d 4h"). */
internal fun brinkStatsDuration(ms: Long, locale: java.util.Locale = java.util.Locale.getDefault()) =
    brinkDuration(ms, locale, days = false)

/**
 * A figure whose digits carry the weight and whose units ("h", "m", "days", "%") step down in size and tone, so
 * "76h 12m" reads as two numbers rather than one run of text. Works on any locale's digits and unit words.
 */
internal fun brinkStatsFigureText(value: String, unitColor: Color, unitScale: Float = .58f): AnnotatedString = buildAnnotatedString {
    val unit = SpanStyle(fontSize = unitScale.em, fontWeight = FontWeight.Medium, color = unitColor)
    fun numeric(index: Int): Boolean {
        val char = value[index]
        if (Character.isDigit(char)) return true
        // Grouping and decimal marks count as part of a number only between digits.
        return char in ",.'’  " && index > 0 && index < value.lastIndex &&
            Character.isDigit(value[index - 1]) && Character.isDigit(value[index + 1])
    }
    var index = 0
    while (index < value.length) {
        val digits = numeric(index)
        var end = index
        while (end < value.length && numeric(end) == digits) end++
        if (digits) append(value.substring(index, end)) else withStyle(unit) { append(value.substring(index, end)) }
        index = end
    }
}

@Composable
internal fun BrinkStatsNumber(value: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
    unitColor: Color = LocalContentColor.current.copy(alpha = .62f), unitScale: Float = .58f) {
    val text = remember(value, unitColor, unitScale) { brinkStatsFigureText(value, unitColor, unitScale) }
    Text(text, modifier, color = color, style = style.brinkTabular(), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

/**
 * Five-step ramp in one pastel hue for charts: empty track, light pastel, the tone-80 accent, a deeper accent, then
 * full ink for the peak. Light pages climb toward black, dark pages toward white, so the busiest moment always reads.
 */
@Composable
internal fun brinkStatsRamp(accent: Int): List<Color> {
    val scheme = MaterialTheme.colorScheme
    val hue = brinkPastelAccent(accent)
    val track = scheme.surfaceContainerHighest
    return if (LocalBrinkDarkTheme.current) listOf(track, lerp(track, hue, .38f), lerp(track, hue, .7f), hue, scheme.onSurface)
    else listOf(track, brinkPastelPair(accent).first, hue, lerp(hue, scheme.onSurface, .45f), scheme.onSurface)
}

/** A figure on a soft tile inside the hero: number on top, its label under it. */
@Composable
private fun BrinkStatsTile(value: String, label: String, tile: Color, modifier: Modifier = Modifier, wide: Boolean = false) {
    Surface(modifier.semantics(mergeDescendants = true) {}, shape = MaterialTheme.shapes.large, color = tile,
        contentColor = MaterialTheme.colorScheme.onSurface) {
        if (wide) Row(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrinkStatsNumber(value, MaterialTheme.typography.titleLargeEmphasized)
        } else Column(Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            BrinkStatsNumber(value, MaterialTheme.typography.titleLargeEmphasized)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The page's one bright moment: total listening large on a pastel panel, three figures on tiles beneath it. */
@Composable
internal fun BrinkStatsHeroCard(view: BrinkStatsInsightsView, since: Long?) {
    val (panel, ink) = brinkPastelPanel(0)
    val (badge, badgeInk) = brinkPastelPair(1)
    val dark = LocalBrinkDarkTheme.current
    val tile = if (dark) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface
    val caption = since?.takeIf { it > 0 }?.let {
        stringResource(R.string.brink_stats_since, java.text.DateFormat.getDateInstance().format(java.util.Date(it)))
    }
    val inkSoft = ink.copy(alpha = .7f)
    val locale = LocalConfiguration.current.locales[0]
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = ink) {
        Column(Modifier.padding(BrinkSpacing.space250), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(stringResource(R.string.brink_design_listening_time), style = MaterialTheme.typography.titleSmallEmphasized, color = inkSoft)
                    val compact = LocalDensity.current.fontScale >= 1.35f
                    BrinkStatsNumber(brinkStatsDuration(view.listenedMs, locale),
                        if (compact) MaterialTheme.typography.headlineLargeEmphasized else MaterialTheme.typography.displayMediumEmphasized,
                        unitColor = inkSoft, unitScale = .5f)
                    if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = inkSoft)
                }
                val glyph: @Composable () -> Unit = { Icon(BrinkSymbols.Headphones, null, Modifier.size(26.dp), tint = badgeInk) }
                if (rememberBrinkDeviceProfile().decorativeEffects) {
                    BrinkMorphingBadge(MaterialShapes.Square, BrinkShapes.StatsHero, badge, size = 56.dp, content = glyph)
                } else BrinkShapedBadge(BrinkShapes.StatsHero, badge, size = 56.dp, content = glyph)
            }
            val figures = listOf(
                view.shows.size.toString() to stringResource(R.string.brink_stats_shows_listened),
                view.daysListened.toString() to brinkUiLabel("Days listened"),
                brinkStatsDuration(view.dailyAverageMs, locale) to stringResource(R.string.brink_stats_daily_average),
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.3f) {
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                        figures.forEach { (value, label) -> BrinkStatsTile(value, label, tile, Modifier.fillMaxWidth(), wide = true) }
                    }
                } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                    figures.forEach { (value, label) -> BrinkStatsTile(value, label, tile, Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
}

/** Shows the content from the start edge up to [fraction] of its width. Reads [fraction] in draw only. */
private fun Modifier.brinkRevealFromStart(fraction: () -> Float): Modifier = drawWithContent {
    val shown = size.width * fraction().coerceIn(0f, 1f)
    if (shown >= size.width) { drawContent(); return@drawWithContent }
    val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - shown
    clipRect(left, -size.height, left + shown, size.height * 2) { this@drawWithContent.drawContent() }
}

/**
 * Ranked shows. Each rank sits in a library shape on its own pastel, and its bar is that pastel's accent, so the
 * list reads by colour as well as length; the leader's bar is full ink.
 */
@Composable
internal fun BrinkStatsTopShows(heading: String, top: List<Pair<String, Long>>, titles: Map<String, String>, subtitle: String? = null) {
    val scheme = MaterialTheme.colorScheme
    val grow = rememberBrinkListeningEntrance(top)
    val leader = top.first().second.coerceAtLeast(1).toFloat()
    val locale = LocalConfiguration.current.locales[0]
    val unfollowed = stringResource(R.string.brink_ui2_stats_unfollowed_podcast)
    BrinkStatsCard(heading, subtitle = subtitle) {
        top.forEachIndexed { index, (id, ms) ->
            val (fill, fillInk) = brinkPastelPair(index)
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkShapedBadge(BrinkShapes.Ranks[index % BrinkShapes.Ranks.size], fill, size = 40.dp) {
                    Text("${index + 1}", style = MaterialTheme.typography.titleSmallEmphasized.brinkTabular(), color = fillInk)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        Text(titles[id] ?: unfollowed, Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BrinkStatsNumber(brinkStatsDuration(ms, locale), MaterialTheme.typography.titleSmallEmphasized,
                            unitColor = scheme.onSurfaceVariant, unitScale = .78f)
                    }
                    val share = (ms / leader).coerceIn(0f, 1f)
                    // Material reads progress in semantics, so it stays a plain value; the entrance wipes in at draw.
                    LinearProgressIndicator(progress = { share }, Modifier.fillMaxWidth().height(8.dp).brinkRevealFromStart { grow.value },
                        color = if (index == 0) scheme.onSurface else brinkPastelAccent(index), trackColor = scheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {})
                }
            }
        }
    }
}

/** Streaks over a year of daily listening, scrolled to the newest week, with a year switch when last year has listening. */
@Composable
internal fun BrinkStatsHeatmapCard(stats: BrinkListeningStats, view: BrinkStatsInsightsView) {
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    var picked by rememberSaveable { mutableIntStateOf(view.heatYears.first()) }
    val year = if (picked in view.heatYears) picked else view.heatYears.first()
    val ordered = view.heatYears.sorted()
    val weeks = remember(stats, year, view.today, view.firstDay) { BrinkListeningInsights.heatmap(stats, year, view.today, view.firstDay) }
    val peak = remember(weeks) { weeks.maxOfOrNull { week -> week.filterNot { it.masked }.maxOfOrNull { it.ms } ?: 0 } ?: 0 }
    val levels = brinkStatsRamp(0)
    val months = remember(weeks, locale) {
        weeks.mapIndexedNotNull { index, week -> week.firstOrNull { !it.masked && it.date.dayOfMonth == 1 }?.let {
            index to it.date.month.getDisplayName(DateTextStyle.SHORT_STANDALONE, locale) } }
    }
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = scheme.onSurfaceVariant)
    val description = stringResource(R.string.brink_stats_heatmap_description, year)
    BrinkStatsCard(stringResource(R.string.brink_stats_activity), subtitle = year.toString().takeIf { ordered.size < 2 },
        action = if (ordered.size > 1) ({
            BrinkStatsToggle(ordered.map { it.toString() }, ordered.indexOf(year), accent = 0, compact = true) { picked = ordered[it] }
        }) else null) {
        if (view.streaks.best > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            listOf(view.streaks.current to R.string.brink_stats_current_streak, view.streaks.best to R.string.brink_stats_best_streak)
                .forEachIndexed { index, (days, label) ->
                    val (fill, fillInk) = brinkPastelPair(if (index == 0) 1 else 4)
                    Surface(Modifier.weight(1f).semantics(mergeDescendants = true) {}, shape = MaterialTheme.shapes.large, color = fill,
                        contentColor = fillInk) {
                        Column(Modifier.padding(BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                            BrinkStatsNumber(pluralStringResource(R.plurals.brink_stats_streak_days, days, days),
                                MaterialTheme.typography.headlineSmallEmphasized, unitColor = fillInk.copy(alpha = .7f), unitScale = .55f)
                            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = fillInk.copy(alpha = .78f))
                        }
                    }
                }
        }
        val cell = 12.dp; val gap = BrinkSpacing.space50; val header = 18.dp
        val scroll = rememberScrollState()
        // Land on the newest week, as the iPhone grid does.
        LaunchedEffect(year, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
            Canvas(Modifier.size(width = cell * weeks.size + gap * (weeks.size - 1).coerceAtLeast(0), height = header + cell * 7 + gap * 6)
                .semantics { contentDescription = description }) {
                val cellPx = cell.toPx(); val stride = cellPx + gap.toPx(); val top = header.toPx()
                val rtl = layoutDirection == LayoutDirection.Rtl
                fun x(column: Int) = (column * stride).let { if (rtl) size.width - it - cellPx else it }
                months.forEach { (column, name) ->
                    val layout = measurer.measure(name, labelStyle)
                    drawText(layout, topLeft = Offset(if (rtl) x(column) + cellPx - layout.size.width else x(column), 0f))
                }
                weeks.forEachIndexed { column, week ->
                    week.forEachIndexed { row, day ->
                        if (!day.masked) drawRoundRect(levels[BrinkListeningInsights.level(day.ms, peak)],
                            topLeft = Offset(x(column), top + row * stride), size = Size(cellPx, cellPx), cornerRadius = CornerRadius(cellPx * .3f))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brink_stats_heatmap_less), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            levels.forEach { Box(Modifier.size(cell).background(it, RoundedCornerShape(cell * .3f))) }
            Text(stringResource(R.string.brink_stats_heatmap_more), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** Months or weekdays behind one small switch; the busiest bar is ink and carries its own figure. */
@Composable
internal fun BrinkStatsRhythmCard(view: BrinkStatsInsightsView) {
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    var weekdays by rememberSaveable { mutableStateOf(false) }
    val values = if (weekdays) view.weekdays.map { it.second } else view.months.map { it.second }
    val labels = if (weekdays) view.weekdays.map { it.first.getDisplayName(DateTextStyle.NARROW_STANDALONE, locale) }
        else view.months.map { it.first.month.getDisplayName(DateTextStyle.NARROW_STANDALONE, locale) }
    val bestName = if (weekdays) view.weekdays.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first?.getDisplayName(DateTextStyle.FULL_STANDALONE, locale)
        else view.months.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first?.month?.getDisplayName(DateTextStyle.FULL_STANDALONE, locale)
    val description = stringResource(if (weekdays) R.string.brink_stats_by_weekday else R.string.brink_stats_by_month)
    BrinkStatsCard(stringResource(R.string.brink_stats_rhythm),
        subtitle = stringResource(R.string.brink_stats_last_12_months).takeIf { view.year == null && !weekdays }, action = {
        BrinkStatsToggle(listOf(stringResource(R.string.brink_stats_rhythm_months), stringResource(R.string.brink_stats_rhythm_weekdays)),
            if (weekdays) 1 else 0, accent = 2, compact = true) { weekdays = it == 1 }
    }) {
        val grow = rememberBrinkListeningEntrance(values)
        val peak = values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val best = values.indexOf(values.maxOrNull()).takeIf { values.getOrNull(it)?.let { ms -> ms > 0 } == true } ?: -1
        val ramp = brinkStatsRamp(2)
        if (best >= 0 && bestName != null) Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (weekdays) R.string.brink_stats_rhythm_top_day else R.string.brink_stats_rhythm_top_month),
                    style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Text(bestName, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BrinkStatsNumber(brinkStatsDuration(values[best], locale), MaterialTheme.typography.titleLargeEmphasized,
                unitColor = scheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = description }) {
                val stride = size.width / values.size
                val width = minOf(28.dp.toPx(), stride * .64f)
                val rtl = layoutDirection == LayoutDirection.Rtl
                values.forEachIndexed { index, ms ->
                    val height = if (ms > 0) maxOf(width * .5f, size.height * (ms.toFloat() / peak) * grow.value.coerceIn(0f, 1.1f))
                        .coerceAtMost(size.height) else width * .5f
                    val slot = if (rtl) values.lastIndex - index else index
                    drawRoundRect(when { ms <= 0 -> ramp[0]; index == best -> ramp[4]; else -> ramp[2] },
                        topLeft = Offset(slot * stride + (stride - width) / 2, size.height - height), size = Size(width, height),
                        cornerRadius = CornerRadius(minOf(width / 2, 10.dp.toPx())))
                }
            }
            Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                labels.forEachIndexed { index, label ->
                    Text(label, Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 1,
                        style = if (index == best) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
                        color = if (index == best) scheme.onSurface else scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Genre share as an M3 Expressive donut: rounded arcs with clear gaps, one accent per genre, a legend with time. */
@Composable
internal fun BrinkStatsGenresCard(genres: List<BrinkListeningInsights.Genre>) {
    val scheme = MaterialTheme.colorScheme
    val grow = rememberBrinkListeningEntrance(genres)
    val colors = genres.indices.map { brinkPastelAccent(it) }
    val percents = remember(genres) { BrinkListeningInsights.percents(genres.map { it.share }) }
    val track = scheme.surfaceContainerHighest
    val other = stringResource(R.string.brink_stats_genre_other)
    val description = stringResource(R.string.brink_stats_genres_description)
    val locale = LocalConfiguration.current.locales[0]
    BrinkStatsCard(stringResource(R.string.brink_stats_genres)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.4f
            val donut: @Composable () -> Unit = {
                Box(Modifier.size(136.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.matchParentSize().semantics { contentDescription = description }) {
                        val stroke = 18.dp.toPx()
                        val inset = stroke / 2
                        val arcSize = Size(size.width - stroke, size.height - stroke)
                        drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                        // Round caps reach past each arc's ends, so the gap allows for them.
                        val capDegrees = Math.toDegrees((stroke / (arcSize.width / 2)).toDouble()).toFloat()
                        val gap = if (genres.size > 1) capDegrees + 6f else 0f
                        val sweepTotal = 360f * grow.value.coerceIn(0f, 1f)
                        var start = -90f
                        genres.forEachIndexed { index, genre ->
                            val sweep = genre.share * sweepTotal
                            if (sweep > 0) drawArc(colors[index], start + gap / 2, (sweep - gap).coerceAtLeast(.1f), false,
                                Offset(inset, inset), arcSize, style = Stroke(stroke, cap = if (genres.size > 1) StrokeCap.Round else StrokeCap.Butt))
                            start += sweep
                        }
                    }
                    Column(Modifier.padding(horizontal = BrinkSpacing.space300), horizontalAlignment = Alignment.CenterHorizontally) {
                        BrinkStatsNumber(stringResource(R.string.brink_stats_genre_percent, percents.first()),
                            MaterialTheme.typography.headlineSmallEmphasized, unitColor = scheme.onSurfaceVariant, unitScale = .6f)
                        Text(genres.first().label ?: other, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
            val legend: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    genres.forEachIndexed { index, genre ->
                        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            Box(Modifier.size(12.dp).background(colors[index], RoundedCornerShape(4.dp)))
                            Column(Modifier.weight(1f)) {
                                Text(genre.label ?: other, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(brinkStatsDuration(genre.ms, locale), style = MaterialTheme.typography.bodySmall.brinkTabular(),
                                    color = scheme.onSurfaceVariant)
                            }
                            BrinkStatsNumber(stringResource(R.string.brink_stats_genre_percent, percents[index]),
                                MaterialTheme.typography.titleMediumEmphasized, unitColor = scheme.onSurfaceVariant, unitScale = .72f)
                        }
                    }
                }
            }
            if (stacked) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) { donut(); legend(Modifier.fillMaxWidth()) }
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
                donut(); legend(Modifier.weight(1f))
            }
        }
    }
}

/** Time saved as one segmented bar with a dot legend; colours match between bar and rows. */
/** Seven days of listening as bars, with the average over those days (iPhone "Recent activity"). */
@Composable
internal fun BrinkStatsRecentActivityCard(days: List<Pair<java.time.LocalDate, Long>>) {
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val average = BrinkListeningInsights.recentAverageMs(days)
    val peak = days.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1L
    val bar = brinkPastelAccent(2)
    val empty = scheme.surfaceContainerHighest
    val grow = rememberBrinkListeningEntrance(days.sumOf { it.second })
    val weekday = remember(locale) { java.time.format.DateTimeFormatter.ofPattern("EEEEE", locale) }
    val longDay = remember(locale) { java.time.format.DateTimeFormatter.ofPattern("EEEE", locale) }
    val summary = days.joinToString { (day, ms) -> "${day.format(longDay)} ${brinkStatsDuration(ms, locale)}" }
    BrinkStatsCard(stringResource(R.string.brink_p15_stats_recent_activity), action = {
        Column(horizontalAlignment = Alignment.End) {
            BrinkStatsNumber(brinkStatsDuration(average, locale), MaterialTheme.typography.titleLargeEmphasized, unitColor = scheme.onSurfaceVariant)
            Text(stringResource(R.string.brink_stats_daily_average), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }) {
        Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary },
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Canvas(Modifier.fillMaxWidth().height(96.dp)) {
                val count = days.size.coerceAtLeast(1)
                val gap = BrinkSpacing.space100.toPx()
                val width = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
                val radius = CornerRadius(width / 2, width / 2)
                days.forEachIndexed { index, (_, ms) ->
                    val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) index * (width + gap)
                        else size.width - (index + 1) * (width + gap) + gap
                    // Quiet days keep a short neutral stub so the week still reads as seven days.
                    val fraction = (ms.toFloat() / peak) * grow.value.coerceIn(0f, 1f)
                    val height = if (ms <= 0) width.coerceAtMost(size.height) else (size.height * fraction).coerceAtLeast(width.coerceAtMost(size.height))
                    drawRoundRect(if (ms <= 0) empty else bar, Offset(x, size.height - height), Size(width, height), radius)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                days.forEach { (day, _) ->
                    Text(day.format(weekday), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

@Composable
internal fun BrinkStatsTimeSavedCard(stats: BrinkListeningStats) {
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val parts = listOf("Variable speed" to stats.speedSavedMs, "Trim silence" to stats.trimSavedMs,
        "Skipping" to stats.skippedMs, "Intro and outro" to stats.autoSkippedMs)
    val tones = listOf(brinkPastelAccent(4), brinkPastelAccent(1), brinkPastelAccent(2), brinkPastelAccent(3))
    val total = stats.savedMs
    val grow = rememberBrinkListeningEntrance(total)
    BrinkStatsCard(stringResource(R.string.brink_ui_time_saved_ae8bfe), action = {
        BrinkStatsNumber(brinkStatsDuration(total, locale), MaterialTheme.typography.titleLargeEmphasized, unitColor = scheme.onSurfaceVariant)
    }) {
        Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            if (total <= 0) Box(Modifier.fillMaxSize().background(scheme.surfaceContainerHighest, CircleShape))
            else parts.forEachIndexed { index, (_, ms) ->
                if (ms > 0) Box(Modifier.weight(ms.toFloat()).fillMaxHeight()
                    .graphicsLayer { scaleX = grow.value.coerceIn(0f, 1f) }.background(tones[index], CircleShape))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            parts.forEachIndexed { index, (label, ms) ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Box(Modifier.size(12.dp).background(tones[index], RoundedCornerShape(4.dp)))
                    Text(brinkUiLabel(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    BrinkStatsNumber(brinkStatsDuration(ms, locale), MaterialTheme.typography.titleSmallEmphasized,
                        unitColor = scheme.onSurfaceVariant, unitScale = .78f)
                }
            }
        }
    }
}

/** The observed listening pattern as one slim card; hidden until there is enough listening to describe. */
@Composable
internal fun BrinkStatsPatternCard(persona: BrinkListeningInsights.Persona, titles: Map<String, String>) {
    val unfollowed = stringResource(R.string.brink_ui2_stats_unfollowed_podcast)
    val (name, detail, icon) = when (persona.pattern) {
        BrinkListeningInsights.Pattern.FamiliarVoice -> Triple(stringResource(R.string.brink_stats_pattern_familiar),
            stringResource(R.string.brink_stats_pattern_familiar_detail, persona.percent, persona.showId?.let { titles[it] } ?: unfollowed),
            BrinkSymbols.Favorite)
        BrinkListeningInsights.Pattern.WideRotation -> Triple(stringResource(R.string.brink_stats_pattern_wide),
            pluralStringResource(R.plurals.brink_stats_pattern_wide_detail, persona.count, persona.count), BrinkSymbols.Hub)
        BrinkListeningInsights.Pattern.SteadyHabit -> Triple(stringResource(R.string.brink_stats_pattern_steady),
            pluralStringResource(R.plurals.brink_stats_pattern_steady_detail, persona.count, persona.count), BrinkSymbols.WorkspacePremium)
        BrinkListeningInsights.Pattern.WeekendRhythm -> Triple(stringResource(R.string.brink_stats_pattern_weekend),
            stringResource(R.string.brink_stats_pattern_weekend_detail, persona.percent), BrinkSymbols.Schedule)
        BrinkListeningInsights.Pattern.AcrossTheWeek -> Triple(stringResource(R.string.brink_stats_pattern_week),
            pluralStringResource(R.plurals.brink_stats_pattern_week_detail, persona.count, persona.count), BrinkSymbols.CalendarToday)
        BrinkListeningInsights.Pattern.GenreFocus -> Triple(stringResource(R.string.brink_stats_pattern_genre, persona.genre.orEmpty()),
            stringResource(R.string.brink_stats_pattern_genre_detail, persona.percent, persona.genre.orEmpty()), BrinkSymbols.Interests)
        BrinkListeningInsights.Pattern.LongForm -> Triple(stringResource(R.string.brink_stats_pattern_long),
            stringResource(R.string.brink_stats_pattern_long_detail, brinkDuration(persona.listenedMs)), BrinkSymbols.Headphones)
        BrinkListeningInsights.Pattern.TakingShape -> Triple(stringResource(R.string.brink_stats_pattern_shape),
            pluralStringResource(R.plurals.brink_stats_pattern_shape_detail, persona.count, persona.count, brinkDuration(persona.listenedMs)),
            BrinkSymbols.AutoAwesome)
    }
    val (container, ink) = brinkPastelPair(3)
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(BrinkSpacing.space200).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            BrinkShapedIcon(icon, MaterialShapes.Cookie9Sided, container, ink, size = 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(stringResource(R.string.brink_stats_pattern), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(name, style = MaterialTheme.typography.titleMediumEmphasized)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
