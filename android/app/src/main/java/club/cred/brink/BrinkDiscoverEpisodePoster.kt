@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat

internal data class BrinkChartNumeralSpec(val leading: Int, val fontSize: Int)

internal fun brinkChartNumeral(rank: Int): BrinkChartNumeralSpec =
    if (rank < 10) BrinkChartNumeralSpec(44, 132) else BrinkChartNumeralSpec(84, 112)

internal fun brinkChartIsCurrent(row: BrinkRemoteEpisode, current: Episode?): Boolean =
    current != null && row.audio.isNotBlank() && row.audio == current.audio

@Composable
internal fun BoxScope.BrinkChartNumeral(rank: String, spec: BrinkChartNumeralSpec) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurface
    val dark = colors.surface.luminance() < .5f
    val stops = if (dark) listOf(.92f, .4f, .18f) else listOf(.42f, .22f, .12f)
    Text(rank, Modifier.align(Alignment.BottomStart).semantics { hideFromAccessibility() },
        style = MaterialTheme.typography.displayLargeEmphasized.brinkDiscoverDisplay(FontWeight.SemiBold).copy(
            brush = Brush.verticalGradient(stops.map { ink.copy(alpha = it) }),
            fontSize = spec.fontSize.sp, lineHeight = spec.fontSize.sp,
        ), maxLines = 1, softWrap = false)
}

@Composable
private fun BrinkEpisodeRank(rank: String, spec: BrinkChartNumeralSpec, artwork: Color?) {
    val foreground = MaterialTheme.colorScheme.onSurface
    val ink = artwork?.let { lerp(foreground, it, .6f) } ?: foreground
    val style = MaterialTheme.typography.displayLargeEmphasized.brinkDiscoverDisplay(FontWeight.SemiBold)
    val face by LocalFontFamilyResolver.current.resolve(style.fontFamily, FontWeight.SemiBold)
    // The card announces the rank. Fit and center the actual digit outlines, excluding
    // the font's side bearings and the space it reserves for descenders.
    Spacer(Modifier.width(spec.leading.dp).fillMaxHeight().drawWithCache {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face as Typeface
            textSize = spec.fontSize.sp.toPx()
            color = ink.toArgb()
        }
        val bounds = Rect()
        paint.getTextBounds(rank, 0, rank.length, bounds)
        val available = (size.width - BrinkSpacing.space50.toPx() * 2).coerceAtLeast(1f)
        val scale = minOf(1f, available / maxOf(bounds.width().toFloat(), paint.measureText("8".repeat(rank.length)), 1f),
            size.height / bounds.height().coerceAtLeast(1))
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            canvas.save()
            canvas.translate(center.x, center.y)
            canvas.scale(scale, scale)
            canvas.drawText(rank, -bounds.exactCenterX(), -bounds.exactCenterY(), paint)
            canvas.restore()
        }
    })
}

internal data class BrinkChartPosterGeometry(val width: Float, val rankSpace: Float, val overlap: Float) {
    fun numeral(rank: Int): BrinkChartNumeralSpec {
        val exposed = if (rank < 10) 44 else 92
        val leading = minOf(rankSpace, exposed.toFloat()).toInt().coerceAtLeast(1)
        return BrinkChartNumeralSpec(leading, (132 * leading / exposed).coerceAtLeast(1))
    }
}

internal fun brinkChartPosterGeometry(available: Float, accessibility: Boolean): BrinkChartPosterGeometry {
    val safe = available.coerceAtLeast(1f)
    val rankSpace = minOf(92f, safe * .22f)
    val width = minOf(safe - rankSpace, if (accessibility) 440f else 340f)
    return BrinkChartPosterGeometry(width, rankSpace, minOf(24f, width * .09f))
}

@Composable
private fun brinkPosterHeight(side: Dp, overlap: Dp) =
    side + (166 * LocalDensity.current.fontScale).dp - overlap

@Composable
internal fun BrinkDiscoverPosterSkeleton(geometry: BrinkChartPosterGeometry) {
    val side = geometry.width.dp
    Box(Modifier.padding(start = geometry.numeral(1).leading.dp)) {
        BrinkSkeletonBlock(Modifier.width(side).height(brinkPosterHeight(side, geometry.overlap.dp)), MaterialTheme.shapes.extraLarge)
    }
}

@Composable
internal fun BrinkDiscoverEpisodePoster(
    row: BrinkRemoteEpisode, rank: Int, rankText: String, geometry: BrinkChartPosterGeometry,
    playing: Boolean, open: () -> Unit, play: (() -> Unit)?,
) {
    val spec = geometry.numeral(rank)
    val side = geometry.width.dp
    val overlap = geometry.overlap.dp
    val placeholder = R.drawable.brink_podcast_placeholder
    val swatch = rememberCoverSwatch(placeholder, row.artworkUrl)
    val dominant = swatch?.let(BrinkArtworkTones::dominantBackground)
    val surface = dominant ?: MaterialTheme.colorScheme.surfaceContainer
    val ink = BrinkArtworkTones.ink(surface)
    val accessibility = LocalDensity.current.fontScale >= 1.6f
    val summary = if (accessibility) "" else remember(row.summary) {
        HtmlCompat.fromHtml(row.summary, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
            .replace(Regex("\\s+"), " ").trim()
    }
    val density = LocalDensity.current
    val titleStyle = MaterialTheme.typography.titleSmallEmphasized
    val measurer = rememberTextMeasurer()
    val copyWidth = with(density) { (side - BrinkSpacing.space150 * 2).roundToPx().coerceAtLeast(1) }
    val titleLines = remember(row.title, copyWidth, titleStyle, measurer, summary) {
        if (summary.isNotEmpty() && !measurer.measure(AnnotatedString(row.title), titleStyle, maxLines = 1,
                constraints = Constraints(maxWidth = copyWidth)).hasVisualOverflow) 1 else 2
    }
    val locale = LocalConfiguration.current.locales[0]
    val meta = remember(row.publishedAt, row.durationMs, locale) {
        listOfNotNull(row.publishedAt.takeIf { it > 0 }?.let {
            android.text.format.DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), android.text.format.DateUtils.DAY_IN_MILLIS).toString()
        }, row.durationMs.takeIf { it > 0 }?.let { brinkDuration(it, locale, days = false) }).joinToString(" · ")
    }
    val feedback = LocalBrinkFeedback.current
    val shape = MaterialTheme.shapes.extraLarge
    Row(Modifier.height(brinkPosterHeight(side, overlap))) {
        BrinkEpisodeRank(rankText, spec, dominant)
        Box(Modifier.width(side).fillMaxHeight()
            .clip(shape).background(surface).semantics { stateDescription = "#$rankText" }
            .clickable(role = Role.Button) { feedback(BrinkHaptic.Selection); open() }) {
            Cover(placeholder, size = side, artworkUrl = row.artworkUrl, cornerRadius = 0.dp,
                blendInto = surface, showPlaceholder = true, sampleColorsFromImage = true)
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(horizontal = BrinkSpacing.space150).padding(bottom = BrinkSpacing.space150),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
            ) {
                Text(row.title, style = titleStyle, color = ink,
                    maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(alpha = .82f), maxLines = 4 - titleLines, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                        Text(row.showTitle, style = MaterialTheme.typography.labelMedium,
                            color = ink, maxLines = if (accessibility) 2 else 1, overflow = TextOverflow.Ellipsis)
                        if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall,
                            color = ink.copy(alpha = .82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (play != null) {
                        val label = stringResource(if (playing) R.string.brink_ui_pause_48f9cd else R.string.brink_ui_play_9507b9, row.title)
                        FilledTonalIconButton(shapes = IconButtonDefaults.shapes(), onClick = play, modifier = Modifier.size(48.dp)
                            .semantics { contentDescription = label },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = ink, contentColor = surface)
                        ) {
                            Icon(if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, null)
                        }
                    }
                }
            }
        }
    }
}
