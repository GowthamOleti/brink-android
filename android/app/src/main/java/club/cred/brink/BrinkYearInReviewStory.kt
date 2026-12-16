@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Story backdrops: lifted pastels (tone 80) with black ink for the number pages; artwork pages take the top cover. */
private fun BrinkYearInReview.Page.pastel(): Int = when (this) {
    BrinkYearInReview.Page.Intro, BrinkYearInReview.Page.ListenerType -> 0
    BrinkYearInReview.Page.Time, BrinkYearInReview.Page.Weekday -> 2
    BrinkYearInReview.Page.BusiestMonth, BrinkYearInReview.Page.Streak -> 3
    BrinkYearInReview.Page.BiggestDay -> 1
    else -> 4
}

/** A library shape behind each page's hero: an M3 Expressive accent that morphs in from a circle. */
private fun BrinkYearInReview.Page.shape(): RoundedPolygon = when (this) {
    BrinkYearInReview.Page.Intro -> androidx.compose.material3.MaterialShapes.SoftBurst
    BrinkYearInReview.Page.Time -> androidx.compose.material3.MaterialShapes.Cookie12Sided
    BrinkYearInReview.Page.BusiestMonth -> androidx.compose.material3.MaterialShapes.Flower
    BrinkYearInReview.Page.Weekday -> androidx.compose.material3.MaterialShapes.Clover8Leaf
    BrinkYearInReview.Page.BiggestDay -> androidx.compose.material3.MaterialShapes.Sunny
    BrinkYearInReview.Page.Streak -> androidx.compose.material3.MaterialShapes.Cookie9Sided
    BrinkYearInReview.Page.ListenerType -> androidx.compose.material3.MaterialShapes.Puffy
    else -> androidx.compose.material3.MaterialShapes.Cookie6Sided
}

private fun BrinkYearInReview.Page.usesArtwork(review: BrinkYearInReview): Boolean = when (this) {
    BrinkYearInReview.Page.TopShow, BrinkYearInReview.Page.Shows, BrinkYearInReview.Page.Outro -> review.topShows.isNotEmpty()
    BrinkYearInReview.Page.ListenerType -> review.listenerType == BrinkYearInReview.ListenerType.Loyalist && review.topShows.isNotEmpty()
    else -> false
}

/** Android's animator duration scale at 0 is the system "Remove animations" switch. */
@Composable
private fun rememberBrinkReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

private data class YearShowInfo(val title: String, val artwork: Int, val artworkUrl: String)

/**
 * The full-screen Year in Review story. Stats are read once and the year built off the main thread; pages compose
 * one at a time in a pager, so at most a page or two of small covers is held, and all of it goes when it closes.
 */
@Composable
internal fun BrinkYearInReviewStory(year: Int, state: BrinkState, model: BrinkViewModel, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val loaded by produceState<Pair<BrinkYearInReview, BrinkListeningStatsPolicy.Recap>?>(null, year) {
            value = try {
                val stats = model.listeningStats()
                withContext(Dispatchers.Default) {
                    BrinkYearInReviewBuilder.build(stats, year, LocalDate.now()) to BrinkListeningStatsPolicy.recap(stats, year)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
        val unknown = stringResource(R.string.brink_ui2_stats_unfollowed_podcast)
        val review = loaded?.first
        val shows = remember(review, state.shows) {
            val ids = review?.topShows?.mapTo(HashSet()) { it.first }.orEmpty()
            state.shows.asSequence().filter { it.id in ids }.associate { it.id to YearShowInfo(it.title, it.artwork, it.artworkUrl) }
        }
        fun info(id: String) = shows[id] ?: YearShowInfo(unknown, 0, "")
        if (review == null || !review.hasStory) {
            val (bg, ink) = brinkPastelAccent(0) to Color.Black
            Box(Modifier.fillMaxSize().background(bg).systemBarsPadding().padding(BrinkSpacing.space300)) {
                YearCloseButton(ink, Modifier.align(Alignment.TopEnd), onClose)
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    if (review == null) {
                        LoadingIndicator(color = ink)
                        Text(stringResource(R.string.brink_p15_yir_loading), style = MaterialTheme.typography.titleMedium, color = ink)
                    } else {
                        Text(stringResource(R.string.brink_p15_yir_empty_title), style = MaterialTheme.typography.headlineSmallEmphasized,
                            color = ink, textAlign = TextAlign.Center)
                        Text(stringResource(if (review.stillUpdating) R.string.brink_p15_yir_empty_updating else R.string.brink_p15_yir_empty_past),
                            style = MaterialTheme.typography.bodyLarge, color = ink.copy(alpha = .8f), textAlign = TextAlign.Center)
                    }
                }
            }
            return@Dialog
        }
        YearStory(review, ::info, onShare = {
            val recap = loaded?.second ?: return@YearStory
            model.shareRecap(recap, recap.topShows.map { info(it.first).title })
        }, onClose = onClose)
    }
}

@Composable
private fun YearStory(review: BrinkYearInReview, info: (String) -> YearShowInfo, onShare: () -> Unit, onClose: () -> Unit) {
    val pages = remember(review) { review.pages() }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    val reduced = rememberBrinkReducedMotion()
    val decorative = rememberBrinkDeviceProfile().decorativeEffects && !reduced
    var monthGuess by rememberSaveable { mutableStateOf<Int?>(null) }
    val page = pages[pager.currentPage]
    // The top cover's own colour for artwork pages, sampled once for the whole story.
    val top = review.topShows.firstOrNull()?.let { info(it.first) }
    val artworkTheme = rememberEdgeArtworkTheme(top?.artwork ?: 0, top?.artworkUrl.orEmpty())
    val artworkBg = artworkTheme.colors.background
    val targetBg = if (page.usesArtwork(review)) artworkBg else brinkPastelAccent(page.pastel())
    val background by animateColorAsState(targetBg, if (reduced) tween(0) else tween(450), label = "Year in Review backdrop")
    val ink = remember(background) { BrinkArtworkTones.ink(background) }
    LaunchedEffect(pager.currentPage) {
        if (pages[pager.currentPage] == BrinkYearInReview.Page.Outro) feedback(BrinkHaptic.Confirm) else feedback(BrinkHaptic.Selection)
    }
    fun go(index: Int) { scope.launch { if (reduced) pager.scrollToPage(index) else pager.animateScrollToPage(index) } }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(Modifier.fillMaxSize().background(background)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            YearHeader(pager.currentPage, pages.size, ink, onClose)
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().pointerInput(pages, rtl) {
                detectTapGestures { tap ->
                    val current = pages[pager.currentPage]
                    // The guess and the finale are tapped on, so the page itself doesn't turn there.
                    if (current == BrinkYearInReview.Page.BusiestMonth || current == BrinkYearInReview.Page.Outro) return@detectTapGestures
                    val leading = if (rtl) size.width - tap.x else tap.x
                    val target = pager.currentPage + if (leading < size.width * .3f) -1 else 1
                    if (target in pages.indices) go(target)
                }
            }, key = { pages[it].ordinal }) { index ->
                val item = pages[index]
                val active = pager.settledPage == index
                val entrance = remember { Animatable(if (reduced) 1f else 0f) }
                LaunchedEffect(active) {
                    if (reduced) return@LaunchedEffect
                    if (active) entrance.animateTo(1f, tween(520)) else entrance.snapTo(0f)
                }
                val pageInk = if (item.usesArtwork(review)) BrinkArtworkTones.ink(artworkBg) else Color.Black
                YearPage(entrance, pageInk, if (decorative) item.shape() else null, active && decorative) {
                    YearPageContent(item, review, info, pageInk, active, reduced, monthGuess) { guess ->
                        if (monthGuess == null) {
                            monthGuess = guess
                            val single = review.busiestMonthChoices.size <= 1
                            feedback(if (single || guess == review.busiestMonth) BrinkHaptic.Confirm else BrinkHaptic.Reject)
                        }
                    }
                }
            }
            YearFooter(page, pager.currentPage, ink, background, monthGuess,
                previous = { go(pager.currentPage - 1) }, share = onShare,
                next = {
                    if (page == BrinkYearInReview.Page.Outro) { monthGuess = null; go(0) } else go(pager.currentPage + 1)
                })
        }
    }
}

@Composable
private fun YearHeader(position: Int, count: Int, ink: Color, onClose: () -> Unit) {
    val label = stringResource(R.string.brink_p15_yir_page_of, position + 1, count)
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space100),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = label },
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            repeat(count) { index ->
                Box(Modifier.weight(1f).height(4.dp).clip(CircleShape)
                    .background(ink.copy(alpha = if (index <= position) .9f else .2f)))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("Brink", style = MaterialTheme.typography.titleMediumEmphasized, color = ink)
                Text(stringResource(R.string.brink_p15_yir_title), style = MaterialTheme.typography.labelMedium, color = ink.copy(alpha = .75f))
            }
            YearCloseButton(ink, onClick = onClose)
        }
    }
}

@Composable
private fun YearCloseButton(ink: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier, shapes = IconButtonDefaults.shapes(),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = ink.copy(alpha = .12f), contentColor = ink)) {
        Icon(BrinkSymbols.Close, stringResource(R.string.brink_p15_yir_close))
    }
}

@Composable
private fun YearFooter(page: BrinkYearInReview.Page, position: Int, ink: Color, background: Color, monthGuess: Int?,
    previous: () -> Unit, share: () -> Unit, next: () -> Unit) {
    val canShare = when (page) {
        BrinkYearInReview.Page.Intro -> false
        // The card would give the month away before it is guessed.
        BrinkYearInReview.Page.BusiestMonth -> monthGuess != null
        else -> true
    }
    val tonal = IconButtonDefaults.filledTonalIconButtonColors(containerColor = ink.copy(alpha = .12f), contentColor = ink)
    val nextIndex = (if (position > 0) 1 else 0) + if (canShare) 1 else 0
    BrinkConnectedRow(nextIndex + 1, Modifier.padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space150),
        weight = { if (it == nextIndex) 1f else 0f }) { index, segment ->
        if (index != nextIndex) {
            val back = index == 0 && position > 0
            FilledTonalIconButton(onClick = if (back) previous else share, modifier = segment.modifier.size(56.dp),
                interactionSource = segment.source, shapes = segment.iconShapes, colors = tonal) {
                Icon(if (back) BrinkSymbols.ArrowBack else BrinkSymbols.Share,
                    stringResource(if (back) R.string.brink_ui2_previous else R.string.brink_ui_share_29887a))
            }
        } else Button(onClick = next, modifier = segment.modifier.heightIn(min = 56.dp),
            interactionSource = segment.source, shapes = segment.buttonShapes,
            colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = background)) {
            Text(stringResource(when {
                page == BrinkYearInReview.Page.Intro -> R.string.brink_p15_yir_continue
                page == BrinkYearInReview.Page.Outro -> R.string.brink_p15_yir_watch_again
                page == BrinkYearInReview.Page.BusiestMonth && monthGuess == null -> R.string.brink_p15_yir_skip
                else -> R.string.brink_p15_yir_next
            }), style = MaterialTheme.typography.titleMediumEmphasized)
        }
    }
}

/** One page: centred when short, scrolling when long, rising in when it settles; a morphing shape sits behind. */
@Composable
private fun YearPage(entrance: Animatable<Float, *>, ink: Color, shape: RoundedPolygon?, morphing: Boolean,
    content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (shape != null) {
            val morph = remember(shape) { Morph(androidx.compose.material3.MaterialShapes.Circle, shape) }
            val progress = remember(shape) { Animatable(if (morphing) 0f else 1f) }
            LaunchedEffect(morphing) { if (morphing) { progress.snapTo(0f); progress.animateTo(1f, tween(900)) } }
            Box(Modifier.align(Alignment.TopEnd).offset(x = maxWidth * .28f, y = -maxWidth * .12f).size(maxWidth * .9f)
                .graphicsLayer {
                    this.shape = BrinkMorphShape(morph, progress.value)
                    clip = true
                    rotationZ = 18f * progress.value
                }.background(ink.copy(alpha = .07f)))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight).padding(horizontal = BrinkSpacing.space400, vertical = BrinkSpacing.space300)
            .graphicsLayer { alpha = entrance.value; translationY = (1f - entrance.value) * 48.dp.toPx() },
            verticalArrangement = Arrangement.Center) { content() }
    }
}

@Composable
private fun YearPageContent(page: BrinkYearInReview.Page, review: BrinkYearInReview, info: (String) -> YearShowInfo,
    ink: Color, active: Boolean, reduced: Boolean, monthGuess: Int?, guess: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val soft = ink.copy(alpha = .78f)
    val hero = MaterialTheme.typography.displayLargeEmphasized
    when (page) {
        BrinkYearInReview.Page.Intro -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            Text(stringResource(R.string.brink_p15_yir_subtitle), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLargeEmphasized, color = soft, textAlign = TextAlign.Center)
            Text(review.year.toString(), style = hero.copy(fontSize = hero.fontSize * 1.9f, lineHeight = hero.lineHeight * 1.9f), color = ink, maxLines = 1)
            YearCoverStack(review.topShows.take(3).map { info(it.first) }, 132.dp)
            if (review.stillUpdating) Text(stringResource(R.string.brink_p15_yir_through,
                BrinkYearInReviewBuilder.lastCountedDay(review.year).format(dayMonthFormat(locale, wide = true))),
                style = MaterialTheme.typography.bodyMedium, color = soft, textAlign = TextAlign.Center)
        }
        BrinkYearInReview.Page.Time -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            YearTitle(stringResource(R.string.brink_p15_yir_time), ink)
            val minutes = wholeMinutes(review.totalMs)
            if (minutes == 0L) Text(stringResource(R.string.brink_p15_yir_less_minute), style = MaterialTheme.typography.headlineMediumEmphasized, color = ink)
            else {
                YearTally(minutes, active, reduced, hero.copy(fontSize = hero.fontSize * 1.4f, lineHeight = hero.lineHeight * 1.4f), ink, locale)
                Text(stringResource(R.string.brink_p15_yir_minutes_of_listening), style = MaterialTheme.typography.titleLarge, color = soft)
                daysAndHours(review.totalMs, locale)?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = soft) }
                val stats = buildList {
                    if (review.showCount > 1) add(count(review.showCount, locale) to stringResource(R.string.brink_p15_yir_shows))
                    if (review.episodesPlayed > 0) add(count(review.episodesPlayed, locale) to stringResource(R.string.brink_p15_yir_episodes_played))
                }
                if (stats.isNotEmpty()) YearStatRow(stats, ink)
            }
        }
        BrinkYearInReview.Page.TopShow -> review.topShows.firstOrNull()?.let { (id, ms) ->
            val show = info(id)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                YearTitle(stringResource(R.string.brink_p15_yir_top_show), ink, center = true)
                Cover(show.artwork, Modifier.padding(vertical = BrinkSpacing.space200), size = 232.dp, artworkUrl = show.artworkUrl,
                    cornerRadius = 40.dp, decodeSizePx = 512, label = show.title)
                Text(show.title, style = MaterialTheme.typography.headlineSmallEmphasized, color = ink, textAlign = TextAlign.Center,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                val minutes = wholeMinutes(ms)
                if (minutes > 0) {
                    Text(count(minutes, locale), style = hero, color = ink, maxLines = 1)
                    Text(stringResource(R.string.brink_p15_yir_minutes_of_listening), style = MaterialTheme.typography.titleMedium, color = soft)
                    if (review.showCount > 1 && review.topShowShare >= .01f) Text(stringResource(R.string.brink_p15_yir_share_of_year,
                        percent(review.topShowShare, locale)), style = MaterialTheme.typography.labelLarge, color = soft)
                } else Text(brinkDuration(ms), style = MaterialTheme.typography.titleMedium, color = soft)
            }
        }
        BrinkYearInReview.Page.Shows -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
            YearTitle(stringResource(R.string.brink_p15_yir_top_shows), ink)
            YearRanking(review.topShows.map { (id, ms) -> info(id) to minutesLabel(ms, locale, wide = false) }, ink)
        }
        BrinkYearInReview.Page.BusiestMonth -> YearBusiestMonth(review, ink, monthGuess, locale, guess)
        BrinkYearInReview.Page.Weekday -> review.busiestWeekday?.let { best ->
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                YearTitle(stringResource(R.string.brink_p15_yir_weekday), ink)
                Text(weekdayName(best, locale, wide = true), style = hero, color = ink, maxLines = 1)
                val first = java.time.temporal.WeekFields.of(locale).firstDayOfWeek
                val order = (0L until 7L).map { first.plus(it) }
                YearBars(order.map { review.weekdayMs[it.ordinal] }, order.map { weekdayName(it, locale, wide = false) },
                    order.indexOf(best), ink, 170.dp)
            }
        }
        BrinkYearInReview.Page.BiggestDay -> review.biggestDay?.let { day ->
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                YearTitle(stringResource(R.string.brink_p15_yir_biggest_day), ink)
                Text(day.format(dayMonthFormat(locale, wide = true)), style = hero, color = ink, maxLines = 1)
                Text(brinkDuration(review.biggestDayMs, locale), style = MaterialTheme.typography.headlineSmallEmphasized, color = ink)
                review.usualDayMultiple?.let {
                    Text(stringResource(R.string.brink_p15_yir_usual_day, it), style = MaterialTheme.typography.titleMedium, color = soft)
                }
            }
        }
        BrinkYearInReview.Page.Streak -> review.longestStreak?.let { run ->
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                YearTitle(stringResource(R.string.brink_p15_yir_streak), ink)
                YearTally(review.longestStreakDays.toLong(), active, reduced, hero.copy(fontSize = hero.fontSize * 1.4f, lineHeight = hero.lineHeight * 1.4f), ink, locale)
                Text(stringResource(R.string.brink_p15_yir_days_in_row), style = MaterialTheme.typography.titleLarge, color = soft)
                YearDots(review, run, ink)
                dayRange(review.year, run, locale)?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = soft) }
            }
        }
        BrinkYearInReview.Page.ListenerType -> review.listenerType?.let { type ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Text(stringResource(R.string.brink_p15_yir_you_were), style = MaterialTheme.typography.titleLargeEmphasized, color = soft)
                Text(stringResource(when (type) {
                    BrinkYearInReview.ListenerType.Loyalist -> R.string.brink_p15_yir_loyalist
                    BrinkYearInReview.ListenerType.Explorer -> R.string.brink_p15_yir_explorer
                    BrinkYearInReview.ListenerType.Regular -> R.string.brink_p15_yir_regular
                    BrinkYearInReview.ListenerType.Marathoner -> R.string.brink_p15_yir_marathoner
                }), Modifier.semantics { heading() }, style = hero, color = ink, textAlign = TextAlign.Center)
                if (type == BrinkYearInReview.ListenerType.Loyalist) review.topShows.firstOrNull()?.let { (id, _) ->
                    val show = info(id)
                    Cover(show.artwork, size = 184.dp, artworkUrl = show.artworkUrl, cornerRadius = 32.dp, decodeSizePx = 400, label = show.title)
                } else YearCoverStack(review.topShows.take(3).map { info(it.first) }, 120.dp)
                Text(when (type) {
                    BrinkYearInReview.ListenerType.Loyalist -> stringResource(R.string.brink_p15_yir_loyalist_line, percent(review.topShowShare, locale))
                    BrinkYearInReview.ListenerType.Explorer -> pluralStringResource(R.plurals.brink_p15_yir_explorer_line, review.showCount, review.showCount)
                    BrinkYearInReview.ListenerType.Regular -> pluralStringResource(R.plurals.brink_p15_yir_regular_line, review.daysListened, review.daysListened)
                    BrinkYearInReview.ListenerType.Marathoner -> stringResource(R.string.brink_p15_yir_marathoner_line,
                        minutesLabel(review.totalMs / review.daysListened.coerceAtLeast(1), locale, wide = true))
                }, style = MaterialTheme.typography.bodyLarge, color = soft, textAlign = TextAlign.Center)
            }
        }
        BrinkYearInReview.Page.Outro -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
            Text(stringResource(if (review.stillUpdating) R.string.brink_p15_yir_summary_so_far else R.string.brink_p15_yir_summary),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized, color = soft)
            Text(review.year.toString(), style = hero.copy(fontSize = hero.fontSize * 1.4f, lineHeight = hero.lineHeight * 1.4f), color = ink, maxLines = 1)
            YearPanel(ink) {
                val minutes = wholeMinutes(review.totalMs)
                Column(Modifier.padding(BrinkSpacing.space250), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    if (minutes > 0) YearStat(count(minutes, locale), stringResource(R.string.brink_p15_yir_minutes), ink, MaterialTheme.typography.displayMediumEmphasized)
                    else YearStat(brinkDuration(review.totalMs, locale), stringResource(R.string.brink_p15_yir_time), ink, MaterialTheme.typography.headlineLargeEmphasized)
                    YearStatRow(buildList {
                        if (review.daysListened > 0) add(count(review.daysListened, locale) to stringResource(R.string.brink_p15_yir_listening_days))
                        if (review.episodesPlayed > 0) add(count(review.episodesPlayed, locale) to stringResource(R.string.brink_p15_yir_episodes_played))
                    }, ink, divider = false)
                }
            }
            if (review.topShows.isNotEmpty()) YearPanel(ink) {
                Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) {
                    review.topShows.take(3).forEachIndexed { index, (id, ms) ->
                        YearRankedRow(index + 1, info(id), minutesLabel(ms, locale, wide = false), ink, 48.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun YearTitle(text: String, ink: Color, center: Boolean = false) {
    Text(text, Modifier.fillMaxWidth().semantics { heading() }, style = MaterialTheme.typography.headlineMediumEmphasized,
        color = ink, textAlign = if (center) TextAlign.Center else TextAlign.Start)
}

/** Counts up once when the page settles; with animations off it shows the number at once. */
@Composable
private fun YearTally(target: Long, active: Boolean, reduced: Boolean, style: androidx.compose.ui.text.TextStyle, ink: Color, locale: Locale) {
    val shown = remember(target) { Animatable(if (reduced) target.toFloat() else 0f) }
    LaunchedEffect(active, target) {
        if (reduced) return@LaunchedEffect
        if (active) shown.animateTo(target.toFloat(), tween(1100)) else shown.snapTo(0f)
    }
    val text = count(shown.value.toLong(), locale)
    val final = count(target, locale)
    Text(text, Modifier.semantics { contentDescription = final }, style = style.brinkTabular(), color = ink, maxLines = 1)
}

@Composable
private fun YearStatRow(stats: List<Pair<String, String>>, ink: Color, divider: Boolean = true) {
    if (stats.isEmpty()) return
    Column(Modifier.padding(top = BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        if (divider) HorizontalDivider(color = ink.copy(alpha = .16f))
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            stats.forEach { (value, label) ->
                YearStat(value, label, ink, MaterialTheme.typography.headlineMediumEmphasized, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun YearStat(value: String, label: String, ink: Color, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
        Text(value, style = style.brinkTabular(), color = ink, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink.copy(alpha = .8f))
    }
}

@Composable
private fun YearPanel(ink: Color, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = ink.copy(alpha = .08f), contentColor = ink) { content() }
}

/** Three covers fanned like the Library tiles, the middle one forward. */
@Composable
private fun YearCoverStack(shows: List<YearShowInfo>, side: androidx.compose.ui.unit.Dp) {
    if (shows.isEmpty()) return
    Box(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space300), contentAlignment = Alignment.Center) {
        val order = when (shows.size) { 1 -> listOf(0); 2 -> listOf(1, 0); else -> listOf(1, 2, 0) }
        order.forEach { index ->
            val show = shows[index]
            val offset = when { shows.size == 1 -> 0f; index == 1 -> -.42f; index == 2 -> .42f; shows.size == 2 && index == 0 -> .21f; else -> 0f }
            val tilt = when (index) { 1 -> -8f; 2 -> 8f; else -> 0f }
            val scale = if (index == 0) 1f else .84f
            Box(Modifier.graphicsLayer {
                translationX = side.toPx() * (if (shows.size == 2 && index == 1) -.21f else offset)
                rotationZ = tilt; scaleX = scale; scaleY = scale
            }) {
                Cover(show.artwork, size = side, artworkUrl = show.artworkUrl, cornerRadius = 24.dp, decodeSizePx = 320, label = show.title)
            }
        }
    }
}

@Composable
private fun YearRanking(items: List<Pair<YearShowInfo, String>>, ink: Color) {
    val first = items.firstOrNull() ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
        modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Cover(first.first.artwork, size = 124.dp, artworkUrl = first.first.artworkUrl, cornerRadius = 24.dp, decodeSizePx = 320, label = first.first.title)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            val rank = stringResource(R.string.brink_p15_yir_rank, 1)
            Text("1", Modifier.semantics { contentDescription = rank }, style = MaterialTheme.typography.headlineLargeEmphasized, color = ink)
            Text(first.first.title, style = MaterialTheme.typography.titleLargeEmphasized, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(first.second, style = MaterialTheme.typography.titleMediumEmphasized, color = ink.copy(alpha = .85f))
        }
    }
    if (items.size > 1) YearPanel(ink) {
        Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) {
            items.drop(1).forEachIndexed { index, (show, metric) -> YearRankedRow(index + 2, show, metric, ink, 56.dp) }
        }
    }
}

@Composable
private fun YearRankedRow(rank: Int, show: YearShowInfo, metric: String, ink: Color, side: androidx.compose.ui.unit.Dp) {
    val rankLabel = stringResource(R.string.brink_p15_yir_rank, rank)
    Row(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space150).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text("$rank", Modifier.widthIn(min = 24.dp).semantics { contentDescription = rankLabel },
            style = MaterialTheme.typography.titleLargeEmphasized, color = ink.copy(alpha = .6f))
        Cover(show.artwork, size = side, artworkUrl = show.artworkUrl, cornerRadius = 12.dp, decodeSizePx = 160, label = show.title)
        Text(show.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized, color = ink, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        Text(metric, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = ink)
    }
}

/** Bars for the chart's shape only: no axis and no numbers, the highest lit in full ink. */
@Composable
private fun YearBars(values: List<Long>, labels: List<String>, lit: Int, ink: Color, height: androidx.compose.ui.unit.Dp) {
    val peak = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
    Row(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space200).clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space75), verticalAlignment = Alignment.Bottom) {
        values.forEachIndexed { index, value ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight((value / peak).coerceIn(.04f, 1f)).clip(MaterialTheme.shapes.medium)
                        .background(ink.copy(alpha = if (index == lit) 1f else .22f)))
                }
                Text(labels.getOrElse(index) { "" }, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = ink.copy(alpha = if (index == lit) 1f else .6f), maxLines = 1)
            }
        }
    }
}

/** The year as a dot per day, a week to a column; listening days solid and the streak in full ink. Drawn once. */
@Composable
private fun YearDots(review: BrinkYearInReview, streak: IntRange, ink: Color) {
    val start = LocalDate.of(review.year, 1, 1)
    val firstDay = java.time.temporal.WeekFields.of(LocalConfiguration.current.locales[0]).firstDayOfWeek
    val lead = Math.floorMod(start.dayOfWeek.value - firstDay.value, 7)
    val dayCount = start.lengthOfYear()
    val columns = (lead + dayCount + 6) / 7
    Canvas(Modifier.fillMaxWidth().aspectRatio(columns / 7f).padding(top = BrinkSpacing.space150).clearAndSetSemantics { }) {
        val pitch = size.width / columns
        val dot = pitch * .62f
        for (day in 0 until dayCount) {
            val slot = day + lead
            val color = when {
                day in streak -> ink
                day in review.listenedDayIndexes -> ink.copy(alpha = .45f)
                else -> ink.copy(alpha = .12f)
            }
            drawRoundRect(color, Offset((slot / 7) * pitch + (pitch - dot) / 2, (slot % 7) * pitch + (pitch - dot) / 2),
                Size(dot, dot), CornerRadius(dot / 2))
        }
    }
}

@Composable
private fun YearBusiestMonth(review: BrinkYearInReview, ink: Color, guess: Int?, locale: Locale, choose: (Int) -> Unit) {
    val answer = review.busiestMonth ?: return
    val game = review.busiestMonthChoices.size > 1
    fun name(month: Int) = monthName(month, locale, wide = true)
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
        YearTitle(stringResource(R.string.brink_p15_yir_busiest_month), ink)
        if (guess != null) {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(name(answer), Modifier.semantics { heading() }, style = MaterialTheme.typography.displayLargeEmphasized, color = ink, maxLines = 1)
                if (review.busiestMonthMs >= 60_000) Text(minutesLabel(review.busiestMonthMs, locale, wide = true),
                    style = MaterialTheme.typography.titleLarge, color = ink.copy(alpha = .85f))
            }
            val verdict = when {
                !game -> stringResource(R.string.brink_p15_yir_busiest_announce, name(answer))
                guess == answer -> stringResource(R.string.brink_p15_yir_guessed)
                else -> stringResource(R.string.brink_p15_yir_not_quite_guess, name(guess))
            }
            Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                if (game) Icon(if (guess == answer) BrinkSymbols.Check else BrinkSymbols.Close, null, tint = ink)
                Text(verdict, style = MaterialTheme.typography.titleMedium, color = ink)
            }
            if (review.monthMs.size == 12) YearBars(review.monthMs,
                (1..12).map { monthName(it, locale, wide = false) }, answer - 1, ink, 140.dp)
        } else if (game) {
            Text(stringResource(R.string.brink_p15_yir_take_guess), style = MaterialTheme.typography.titleMedium, color = ink.copy(alpha = .85f))
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                review.busiestMonthChoices.forEach { month ->
                    OutlinedButton(onClick = { choose(month) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.outlinedButtonColors(contentColor = ink),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, ink.copy(alpha = .4f))) {
                        Text(name(month), style = MaterialTheme.typography.titleMediumEmphasized)
                    }
                }
            }
        } else {
            OutlinedButton(onClick = { choose(answer) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.outlinedButtonColors(contentColor = ink),
                border = androidx.compose.foundation.BorderStroke(1.5.dp, ink.copy(alpha = .4f))) {
                Text(stringResource(R.string.brink_p15_yir_reveal_month), style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
    }
}

/** Standalone names from ICU: java.time's standalone styles fall back to digits for some locales on Android. */
private fun monthName(month: Int, locale: Locale, wide: Boolean): String =
    android.icu.text.DateFormatSymbols.getInstance(locale).getMonths(android.icu.text.DateFormatSymbols.STANDALONE,
        if (wide) android.icu.text.DateFormatSymbols.WIDE else android.icu.text.DateFormatSymbols.NARROW).getOrElse(month - 1) { "$month" }

private fun weekdayName(day: java.time.DayOfWeek, locale: Locale, wide: Boolean): String =
    // ICU numbers weekdays from Sunday = 1; java.time from Monday = 1.
    android.icu.text.DateFormatSymbols.getInstance(locale).getWeekdays(android.icu.text.DateFormatSymbols.STANDALONE,
        if (wide) android.icu.text.DateFormatSymbols.WIDE else android.icu.text.DateFormatSymbols.NARROW)
        .getOrElse(day.value % 7 + 1) { day.name }

private fun wholeMinutes(ms: Long): Long = if (ms > 0) ms / 60_000 else 0
private fun count(value: Long, locale: Locale): String = java.text.NumberFormat.getIntegerInstance(locale).format(value)
private fun count(value: Int, locale: Locale): String = count(value.toLong(), locale)
private fun percent(share: Float, locale: Locale): String =
    java.text.NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 0 }.format(share.toDouble())

/** "4,213 min", or "2,140 minutes" wide; under a minute falls back to the plain duration. */
private fun minutesLabel(ms: Long, locale: Locale, wide: Boolean): String {
    val minutes = wholeMinutes(ms)
    if (minutes <= 0) return brinkDuration(ms, locale)
    return runCatching {
        MeasureFormat.getInstance(locale, if (wide) MeasureFormat.FormatWidth.WIDE else MeasureFormat.FormatWidth.SHORT)
            .format(Measure(minutes, MeasureUnit.MINUTE))
    }.getOrElse { brinkDuration(ms, locale) }
}

/** "7 days, 21 hours": the year in its two largest units; null under an hour, where minutes already say it. */
private fun daysAndHours(ms: Long, locale: Locale): String? {
    if (ms < 3_600_000L) return null
    val hours = ms / 3_600_000L
    val days = hours / 24
    return runCatching {
        val format = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
        if (days == 0L) format.format(Measure(hours, MeasureUnit.HOUR))
        else if (hours % 24 == 0L) format.format(Measure(days, MeasureUnit.DAY))
        else format.formatMeasures(Measure(days, MeasureUnit.DAY), Measure(hours % 24, MeasureUnit.HOUR))
    }.getOrNull()
}

private fun dayMonthFormat(locale: Locale, wide: Boolean): DateTimeFormatter =
    DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, if (wide) "dMMMM" else "dMMM"), locale)

private fun dayRange(year: Int, run: IntRange, locale: Locale): String? {
    val start = LocalDate.ofYearDay(year, run.first + 1)
    val end = LocalDate.ofYearDay(year, run.last + 1)
    val format = dayMonthFormat(locale, wide = false)
    return if (start == end) start.format(format) else "${start.format(format)} – ${end.format(format)}"
}

/** Library and Listening stats entry, as on iPhone: the year as its icon on a pastel tile. */
@Composable
internal fun BrinkYearInReviewEntryCard(year: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val (fill, fillInk) = brinkPastelPair(0)
    val label = stringResource(R.string.brink_p15_yir_entry_label, year.toString())
    Surface(onClick = { feedback(BrinkHaptic.Press); onClick() }, modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            BrinkShapedBadge(androidx.compose.material3.MaterialShapes.Cookie9Sided, fill, size = 48.dp) {
                Text(year.toString(), style = MaterialTheme.typography.labelMediumEmphasized, color = fillInk, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.brink_p15_yir_title), style = MaterialTheme.typography.titleMediumEmphasized)
                Text(stringResource(R.string.brink_p15_yir_subtitle), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(BrinkSymbols.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Which year, if any, the Library banner offers: December only, once the year has three hours. Outside December
 * nothing is read. In December the small stats record is read at most every 30 minutes per process (a year that
 * reached its story stays), never for each Library visit. */
internal object BrinkYearInReviewBanner {
    private data class Answer(val day: LocalDate, val year: Int?, val atMs: Long)
    private const val RECHECK_MS = 30 * 60_000L
    @Volatile private var cached: Answer? = null
    suspend fun year(model: BrinkViewModel, today: LocalDate = LocalDate.now()): Int? {
        if (today.month != java.time.Month.DECEMBER) return null
        val now = System.currentTimeMillis()
        cached?.takeIf { it.day == today && (it.year != null || now - it.atMs < RECHECK_MS) }?.let { return it.year }
        val stats = model.listeningStats()
        val year = withContext(Dispatchers.Default) {
            BrinkYearInReviewBuilder.libraryBannerYear(today) { BrinkYearInReviewBuilder.countedMs(stats, it) }
        }
        cached = Answer(today, year, now)
        return year
    }
}

/** The Library banner's year; null outside December or before there is a story. */
@Composable
internal fun rememberBrinkYearInReviewBannerYear(model: BrinkViewModel, restoring: Boolean): Int? {
    val today = LocalDate.now()
    val year by produceState<Int?>(null, today, restoring) {
        if (restoring) return@produceState
        value = try { BrinkYearInReviewBanner.year(model, today) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
    }
    return year
}
