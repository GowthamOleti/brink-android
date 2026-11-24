@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal fun brinkDuration(ms: Long): String {
    val minutes = ms.coerceAtLeast(0) / 60_000
    val hours = minutes / 60; val days = hours / 24
    return when {
        days > 0 -> "${days}d ${hours % 24}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        minutes == 0L && ms > 0 -> "<1m" // Some listening, just under a minute: never show a full bar beside "0m".
        else -> "${minutes}m"
    }
}

/** Profile → Listening stats: totals, time saved, last 30 days and this year's top shows, in M3 Expressive shapes. */
@Composable
internal fun BrinkStatsSheet(state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var recap by rememberSaveable { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val stats by produceState<BrinkListeningStats?>(null, refresh) { value = runCatching { model.listeningStats() }.getOrNull() }
    val titles = remember(state.shows) { state.shows.associate { it.id to it.title } }
    BrinkPlaybackModalSheet(if (recap) "Your ${LocalDate.now().year} in podcasts" else "Listening stats", onDismiss) { _ ->
        val value = stats
        if (value == null) {
            item { Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                BrinkControlLoadingIndicator(MaterialTheme.colorScheme.primary, size = 56.dp) } }
            return@BrinkPlaybackModalSheet
        }
        if (recap) { item { BrinkRecap(value, titles, model) { recap = false } }; return@BrinkPlaybackModalSheet }
        item { BrinkStatsHero(value) }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_recording_80e8dd)) {
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_record_detailed_listening_stats_b548fc), stringResource(R.string.brink_ui_track_time_saved_daily_listening_and_top_shows_on__77fd00),
                state.librarySettings.collectDetailedStats, state.loaded && !state.restoring && !state.loadFailed) { enabled ->
                model.updateLibrarySettings { it.copy(collectDetailedStats = enabled) }
            }
        } }
        item { BrinkStatsTimeSaved(value) }
        item { BrinkStatsLastDays(value) }
        val top = BrinkListeningStatsPolicy.recap(value, LocalDate.now().year).topShows
        if (top.isNotEmpty()) item { BrinkSettingsSection(stringResource(R.string.brink_ui_top_shows_this_year_400ee3)) { BrinkStatsTopShows(top, titles) } }
        item { BrinkStatsActions(
            BrinkStatsAction("Reset", Icons.Default.RestartAlt) { confirmReset = true },
            BrinkStatsAction("Your year", Icons.Default.AutoAwesome) { recap = true }) }
        item { Text(stringResource(R.string.brink_ui_listening_time_includes_this_phone_s_listening_his_fc4b25),
            Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (confirmReset) BrinkAlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(stringResource(R.string.brink_ui_reset_listening_stats_a6dc4f)) },
        text = { Text(stringResource(R.string.brink_ui_listening_totals_time_saved_and_your_yearly_recap__3854de)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; model.resetListeningStats(); refresh++ }) { Text(stringResource(R.string.brink_ui_reset_daee76)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

/** One-shot 0→1 entrance shared by bars and progress; settled immediately on low-RAM devices. */
@Composable
private fun rememberBrinkStatsEntrance(): Animatable<Float, AnimationVector1D> {
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    val value = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) { if (animate) value.animateTo(1f, spec) }
    return value
}

@Composable
private fun BrinkStatsHero(stats: BrinkListeningStats) {
    val scheme = MaterialTheme.colorScheme
    val (card, ink) = brinkPastelPair(0)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = card, contentColor = ink,
        modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            BrinkMorphingBadge(MaterialShapes.Circle, BrinkShapes.StatsHero, scheme.primary, size = 104.dp) {
                Icon(Icons.Default.Headphones, null, Modifier.size(44.dp), tint = scheme.onPrimary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.brink_ui_listened_320591), style = MaterialTheme.typography.labelLarge)
                Text(brinkDuration(stats.listenedMs), style = MaterialTheme.typography.displaySmallEmphasized, maxLines = 1)
                Text(if (stats.since > 0) "Since ${java.text.DateFormat.getDateInstance().format(java.util.Date(stats.since))}"
                    else "Start listening to collect stats", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun BrinkStatsTimeSaved(stats: BrinkListeningStats) {
    val scheme = MaterialTheme.colorScheme
    val parts = listOf(
        Triple("Variable speed", stats.speedSavedMs, Icons.Default.Speed),
        Triple("Trim silence", stats.trimSavedMs, Icons.Default.ContentCut),
        Triple("Skipping", stats.skippedMs, Icons.Default.FastForward),
        Triple("Intro and outro", stats.autoSkippedMs, Icons.Default.SkipNext))
    // Four pastels with ink icons; the bar segments reuse the same colours as a legend.
    val tones = listOf(brinkPastelPair(4), brinkPastelPair(1), brinkPastelPair(2), brinkPastelPair(3))
    BrinkSettingsSection(stringResource(R.string.brink_ui_time_saved_ae8bfe), "${brinkDuration(stats.savedMs)} in total") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Share of the total; each segment matches its badge colour below, so no separate legend is needed.
            val total = stats.savedMs
            Row(Modifier.fillMaxWidth().height(14.dp).semantics { contentDescription = "Time saved by source" },
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (total <= 0) Box(Modifier.fillMaxSize().background(scheme.surfaceContainerHighest, CircleShape))
                else parts.forEachIndexed { index, (_, ms, _) ->
                    if (ms > 0) Box(Modifier.weight(maxOf(ms, total / 40).toFloat()).fillMaxHeight().background(tones[index].first, CircleShape))
                }
            }
            parts.chunked(2).forEachIndexed { row, pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEachIndexed { column, (label, ms, icon) ->
                        val index = row * 2 + column
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            BrinkShapedIcon(icon, BrinkShapes.TimeSaved[index], tones[index].first, tones[index].second, size = 44.dp)
                            Column {
                                Text(brinkDuration(ms), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1)
                                Text(label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkStatsLastDays(stats: BrinkListeningStats) {
    val scheme = MaterialTheme.colorScheme
    val days = remember(stats) { BrinkListeningStatsPolicy.lastDays(stats, LocalDate.now()) }
    // Same rule as Profile and the recap: only days the player measured playback, never mark-as-played dates.
    val active = remember(stats) { days.count { (date, _) -> date.toString() in stats.playedDays } }
    val best = days.maxOf { it.second }
    BrinkSettingsSection(stringResource(R.string.brink_ui_last_30_days_f8f03f), if (best == 0L) "No listening yet" else if (active == 0) "Best day ${brinkDuration(best)}" else
        "$active ${if (active == 1) "day" else "days"} listened · best day ${brinkDuration(best)}") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val grow = rememberBrinkStatsEntrance()
            val peak = best.coerceAtLeast(1).toFloat()
            val bar = scheme.primary; val quiet = scheme.primary.copy(alpha = .45f); val empty = scheme.surfaceContainerHighest
            // One canvas for all 30 pills: empty days are dots, the best day is full strength. Growth reads only in draw.
            Canvas(Modifier.fillMaxWidth().height(112.dp).semantics { contentDescription = "Daily listening for the last 30 days" }) {
                val gap = 3.dp.toPx()
                val width = (size.width - gap * (days.size - 1)) / days.size
                days.forEachIndexed { index, (_, ms) ->
                    val height = if (ms > 0) maxOf(width, size.height * (ms / peak) * grow.value.coerceIn(0f, 1.1f)).coerceAtMost(size.height) else width
                    drawRoundRect(if (ms <= 0) empty else if (ms == best) bar else quiet,
                        topLeft = Offset(index * (width + gap), size.height - height), size = Size(width, height),
                        cornerRadius = CornerRadius(width / 2))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.brink_ui_30_days_ago_35197c), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.brink_ui_today_2b065c), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** Ranked rows: each rank in its own library shape, with a wavy share-of-the-top bar (flat on low-RAM devices). */
@Composable
private fun BrinkStatsTopShows(top: List<Pair<String, Long>>, titles: Map<String, String>) {
    val scheme = MaterialTheme.colorScheme
    val wavy = rememberBrinkDeviceProfile().decorativeEffects
    val grow = rememberBrinkStatsEntrance()
    val leader = top.first().second.coerceAtLeast(1).toFloat()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        top.forEachIndexed { index, (id, ms) ->
            val (container, content) = if (index == 0) scheme.primary to scheme.onPrimary else brinkPastelPair(index)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BrinkShapedBadge(BrinkShapes.Ranks[index % BrinkShapes.Ranks.size], container, size = 44.dp) {
                    Text("${index + 1}", style = MaterialTheme.typography.titleMediumEmphasized, color = content)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(titles[id] ?: "A podcast you no longer follow", style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(brinkDuration(ms), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                    }
                    val share = ms / leader
                    if (wavy) LinearWavyProgressIndicator(progress = { share * grow.value.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(),
                        color = scheme.primary, trackColor = scheme.surfaceContainerHighest, amplitude = { 1f }, waveSpeed = 0.dp)
                    else LinearProgressIndicator(progress = { share }, Modifier.fillMaxWidth(), color = scheme.primary,
                        trackColor = scheme.surfaceContainerHighest)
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
                Icon(leading.icon, null); Spacer(Modifier.width(8.dp)); Text(brinkUiLabel(leading.label), maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(leading.label)) }, enabled = leading.enabled,
            onClick = { menu.dismiss(); leading.onClick() }) })
        customItem(buttonGroupContent = {
            Button(onClick = { feedback(BrinkHaptic.Press); trailing.onClick() }, enabled = trailing.enabled, interactionSource = sources[1],
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).animateWidth(sources[1], 4.dp)) {
                Icon(trailing.icon, null); Spacer(Modifier.width(8.dp)); Text(brinkUiLabel(trailing.label), maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(trailing.label)) }, enabled = trailing.enabled,
            onClick = { menu.dismiss(); trailing.onClick() }) })
    }
}

@Composable
private fun BrinkRecap(stats: BrinkListeningStats, titles: Map<String, String>, model: BrinkViewModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val year = LocalDate.now().year
    val recap = remember(stats) { BrinkListeningStatsPolicy.recap(stats, year) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        BrinkMorphingBadge(MaterialShapes.Circle, BrinkShapes.RecapHero, scheme.primary, size = 184.dp) {
            Text("$year", style = MaterialTheme.typography.displaySmallEmphasized, color = scheme.onPrimary)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(brinkDuration(recap.listenedMs), style = MaterialTheme.typography.displayMediumEmphasized)
            Text(stringResource(R.string.brink_ui_of_listening_a4d615), style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
        }
        val bestDay = recap.topDay?.let { (day, _) -> java.time.format.DateTimeFormatter.ofPattern("d MMM").format(LocalDate.parse(day)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple(recap.daysListened.toString(), if (recap.daysListened == 1) "day" else "days", MaterialShapes.Cookie9Sided),
                Triple(recap.episodes.toString(), if (recap.episodes == 1) "episode" else "episodes", MaterialShapes.Clover4Leaf),
                Triple(bestDay ?: "–", recap.topDay?.let { "best · ${brinkDuration(it.second)}" } ?: "best day", MaterialShapes.Cookie6Sided))
                .forEachIndexed { index, (value, label, polygon) ->
                    val (container, content) = brinkPastelPair(index)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrinkShapedBadge(polygon, container, size = 88.dp) {
                            Text(value, style = MaterialTheme.typography.titleLargeEmphasized, color = content, maxLines = 1)
                        }
                        Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center, maxLines = 2)
                    }
                }
        }
        if (recap.topShows.isNotEmpty()) Column(Modifier.fillMaxWidth()) {
            BrinkSettingsSection(stringResource(R.string.brink_ui_your_top_shows_f81924)) { BrinkStatsTopShows(recap.topShows, titles) }
        } else Text(stringResource(R.string.brink_ui_listen_to_a_few_episodes_and_your_top_shows_will_a_97d1bf), color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        BrinkStatsActions(
            BrinkStatsAction("Back", Icons.AutoMirrored.Filled.ArrowBack, onClick = onBack),
            BrinkStatsAction("Share my year", Icons.Default.Share, enabled = recap.listenedMs > 0) {
                model.shareRecap(recap, recap.topShows.map { titles[it.first] ?: "A podcast" })
            })
    }
}

/** Story-format recap image: black and white, matching share cards. */
internal object BrinkRecapCard {
    fun render(recap: BrinkListeningStatsPolicy.Recap, topTitles: List<String>): Bitmap {
        val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap); canvas.drawColor(android.graphics.Color.BLACK)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        val grey = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8B8B8.toInt() }
        var y = 320f
        fun line(text: String, paint: Paint, size: Float, gap: Float, bold: Boolean = false) {
            paint.textSize = size; paint.isFakeBoldText = bold
            canvas.drawText(text.take(40), 96f, y, paint); y += gap
        }
        line("My ${recap.year} in podcasts", grey, 56f, 200f)
        line(brinkDuration(recap.listenedMs), white, 180f, 120f, bold = true)
        line("across ${recap.daysListened} days · ${recap.episodes} episodes", grey, 48f, 200f)
        if (topTitles.isNotEmpty()) { line("Top shows", grey, 52f, 96f)
            topTitles.take(5).forEachIndexed { index, title -> line("${index + 1}. $title", white, 56f, 92f) } }
        grey.textSize = 40f; canvas.drawText("Brink", 96f, 1820f, grey)
        return bitmap
    }
}
