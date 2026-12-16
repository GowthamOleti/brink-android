@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.graphics.createBitmap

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

/**
 * Compact listening time. [days] folds long spans into "3d 4h"; totals that are compared with each other (Listening
 * stats) pass false so every figure reads in hours ("76h 12m").
 */
internal fun brinkDuration(ms: Long, locale: java.util.Locale = java.util.Locale.getDefault(), days: Boolean = true): String {
    val minutes = ms.coerceAtLeast(0) / 60_000
    val hours = minutes / 60; val dayCount = if (days) hours / 24 else 0
    // English keeps Brink's own compact forms ("1h 41m", "18m"); other languages use ICU's narrow units.
    if (locale.language != "en") BrinkDurationFormats.format(locale, ms, minutes, days)?.let { return it }
    return when {
        dayCount > 0 -> "${dayCount}d ${hours % 24}h"
        hours > 0 -> "${if (hours >= 1_000) java.text.NumberFormat.getIntegerInstance(locale).format(hours) else hours}h ${minutes % 60}m"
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

    fun format(locale: java.util.Locale, ms: Long, minutes: Long, foldDays: Boolean = true): String? = runCatching {
        val formats = cached?.takeIf { it.locale == locale } ?: android.icu.util.ULocale.forLocale(locale).let { icu ->
            Formats(locale, android.icu.text.MeasureFormat.getInstance(icu, android.icu.text.MeasureFormat.FormatWidth.NARROW),
                android.icu.text.MeasureFormat.getInstance(icu, android.icu.text.MeasureFormat.FormatWidth.WIDE))
        }.also { cached = it }
        val hours = minutes / 60; val days = if (foldDays) hours / 24 else 0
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
    var yearInReview by rememberSaveable { mutableStateOf<Int?>(null) }
    yearInReview?.let { year -> BrinkYearInReviewStory(year, state, model) { yearInReview = null } }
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
    val locale = LocalConfiguration.current.locales[0]
    val firstDay = remember(locale) { java.time.temporal.WeekFields.of(locale).firstDayOfWeek }
    val genreOf = remember(state.shows) {
        state.shows.associate { show -> show.id to (show.genres.firstOrNull() ?: BrinkShowGenres.label(show.category)) }
    }
    val insights = remember(stats, thisYear, year, firstDay, genreOf) {
        stats?.let { BrinkStatsInsightsView.build(it, year.takeIf { thisYear }, LocalDate.now(), firstDay, genreOf) }
    }
    val listState = rememberLazyListState()
    val recapListState = rememberLazyListState()
    val enabled = state.loaded && !state.restoring && !state.loadFailed
    // One visit's entrances: rows that scroll away and back stay settled instead of replaying.
    val entrances = remember { BrinkListeningEntrances() }
    CompositionLocalProvider(LocalBrinkSettingsAccents provides true, LocalBrinkLiftedPastels provides true,
        LocalBrinkListeningEntrances provides entrances) {
        BrinkSubpageTransition(recap, depth = { if (it) 1 else 0 }, label = "Listening recap") { showingRecap ->
            // Back floats over the list and stays below the status bar. With the collapsing pushed-page bar, a scrolled
            // page left Back up under the status bar where it could not be tapped; only system Back worked.
            val pageList = if (showingRecap) recapListState else listState
            val pageTitle = if (showingRecap) stringResource(R.string.brink_ui_your_in_podcasts_4af0f8, year) else brinkUiLabel("Listening stats")
            val pageBack = if (showingRecap) ({ recap = false }) else onBack
            BrinkFloatingTopBarPage(rememberBrinkScrollEdge(pageList), Modifier.fillMaxSize(), bar = {
                Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) { BrinkDetailTopBar(pageTitle, pageBack, floating = true) }
            }) { listModifier, barHeight ->
            LazyColumn(Modifier.fillMaxSize().then(listModifier), state = pageList,
                contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                    top = barHeight + BrinkSpacing.space50, bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300),
                verticalArrangement = Arrangement.spacedBy(if (showingRecap) BrinkSpacing.space200 else BrinkSpacing.space300)) {
                if (!showingRecap) item(key = "stats-range") { BrinkStatsRange(thisYear) { thisYear = it } }
                if (stats == null || yearly == null) {
                    item(key = "stats-loading") {
                        if (result?.isFailure == true) {
                            Column(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space400), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.brink_stats_load_failed))
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = { refresh++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                            }
                        } else BrinkStatsSkeleton()
                    }
                    return@LazyColumn
                }
                if (showingRecap) {
                    item(key = "stats-recap") { BrinkRecap(yearly, titles, model) { recap = false } }
                    return@LazyColumn
                }
                val view = insights ?: return@LazyColumn
                // Order: the total, when you listened, what, which shows, then the rhythm of it.
                item(key = "stats-hero") { BrinkStatsHeroCard(view, stats.since.takeUnless { thisYear }) }
                if (view.hasListening) item(key = "stats-recent") {
                    val week = remember(stats, thisYear, year) { BrinkListeningInsights.recentActivity(stats, LocalDate.now(), year.takeIf { thisYear }) }
                    BrinkStatsRecentActivityCard(week)
                }
                if (view.hasListening) item(key = "stats-heatmap") { BrinkStatsHeatmapCard(stats, view) }
                if (view.genres.isNotEmpty()) item(key = "stats-genres") { BrinkStatsGenresCard(view.genres) }
                val topShows = if (thisYear) yearly.topShows else view.shows.take(5)
                if (topShows.isNotEmpty()) item(key = "stats-shows") {
                    BrinkStatsTopShows(stringResource(if (thisYear) R.string.brink_ui_top_shows_this_year_400ee3 else R.string.brink_stats_top_shows),
                        topShows, titles, subtitle = if (thisYear) null else stringResource(R.string.brink_stats_top_shows_kept))
                }
                if (view.hasListening) item(key = "stats-rhythm") { BrinkStatsRhythmCard(view) }
                if (!thisYear) item(key = "stats-saved") { BrinkStatsTimeSavedCard(stats) }
                view.persona?.let { persona -> item(key = "stats-pattern") { BrinkStatsPatternCard(persona, titles) } }
                item(key = "stats-actions") {
                    // iPhone "Share stats": the share card is this year's recap (time listened and top shows).
                    val unknownTitle = stringResource(R.string.brink_ui2_stats_a_podcast)
                    // iPhone: "Your year" opens the Year in Review story once a year has one (January still
                    // offers last year's); before that it keeps the plain recap page.
                    val storyYear = remember(stats) {
                        BrinkYearInReviewBuilder.featuredYear(LocalDate.now()) { BrinkYearInReviewBuilder.countedMs(stats, it) }
                    }
                    BrinkStatsActions(
                        BrinkStatsAction(stringResource(R.string.brink_ui_your_year_b1a186), BrinkSymbols.AutoAwesome) {
                            if (storyYear != null) yearInReview = storyYear else recap = true
                        },
                        BrinkStatsAction(stringResource(R.string.brink_p15_stats_share), BrinkSymbols.Share, enabled = yearly.listenedMs > 0) {
                            model.shareRecap(yearly, yearly.topShows.map { titles[it.first] ?: unknownTitle })
                        })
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
    }
    if (confirmReset) BrinkAlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text(stringResource(R.string.brink_ui_reset_listening_stats_a6dc4f)) },
        text = { Text(stringResource(R.string.brink_ui_listening_totals_time_saved_and_your_yearly_recap__3854de)) },
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled, onClick = { confirmReset = false; model.resetListeningStats(); refresh++ }) {
                Text(stringResource(R.string.brink_ui_reset_daee76))
            }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmReset = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkStatsRange(thisYear: Boolean, onChange: (Boolean) -> Unit) {
    BrinkStatsToggle(listOf(stringResource(R.string.brink_stats_this_year), stringResource(R.string.brink_stats_all_time)),
        if (thisYear) 0 else 1) { onChange(it == 0) }
}

@Composable
private fun BrinkStatsSkeleton() {
    Column(Modifier.fillMaxWidth().brinkLoadingSemantics(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
                val compact = maxWidth < 252.dp || LocalDensity.current.fontScale >= 1.35f
                val metric: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkSkeletonLine(.58f, 14.dp)
                        BrinkSkeletonBlock(Modifier.fillMaxWidth(.82f).height(56.dp))
                        BrinkSkeletonLine(.66f, 10.dp)
                    }
                }
                if (compact) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkSkeletonBlock(Modifier.size(56.dp), artwork = true)
                    metric(Modifier.fillMaxWidth())
                } else Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
                    metric(Modifier.weight(1f))
                    BrinkSkeletonBlock(Modifier.size(92.dp), artwork = true)
                }
            }
        }
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkSkeletonLine(.4f, 16.dp)
                BrinkSkeletonBlock(Modifier.fillMaxWidth().height(88.dp))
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
    ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
        customItem(buttonGroupContent = {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); leading.onClick() }, enabled = leading.enabled, interactionSource = sources[0],
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[0], 4.dp)) {
                Icon(leading.icon, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(brinkUiLabel(leading.label))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(leading.label)) }, enabled = leading.enabled,
            onClick = { menu.dismiss(); leading.onClick() }) })
        customItem(buttonGroupContent = {
            Button(onClick = { feedback(BrinkHaptic.Press); trailing.onClick() }, enabled = trailing.enabled, interactionSource = sources[1],
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[1], 4.dp)) {
                Icon(trailing.icon, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(brinkUiLabel(trailing.label))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(trailing.label)) }, enabled = trailing.enabled,
            onClick = { menu.dismiss(); trailing.onClick() }) })
    }
}

@Composable
private fun BrinkRecap(recap: BrinkListeningStatsPolicy.Recap, titles: Map<String, String>, model: BrinkViewModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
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
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    metrics.forEachIndexed { index, (value, label, polygon) ->
                        val (container, _) = brinkPastelPair(index)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                            BrinkShapedBadge(polygon, container, size = 48.dp) {}
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                Text(value, style = MaterialTheme.typography.titleLargeEmphasized)
                                Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                metrics.forEachIndexed { index, (value, label, polygon) ->
                    val (container, content) = brinkPastelPair(index)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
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
        val bitmap = createBitmap(1080, 1920)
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
