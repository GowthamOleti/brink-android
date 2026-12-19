@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat

internal val RankedCardHeight = 124.dp
internal fun brinkRankWidth(rank: Int) = if (rank < 10) 60 else 92

// The second child paints over the trailing edge of the first, including in RTL.
@Composable
internal fun BrinkRankedRow(rank: String, leading: Int, artwork: Color?, modifier: Modifier,
    content: @Composable RowScope.() -> Unit) {
    val overlap = BrinkSpacing.space150
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(-overlap), verticalAlignment = Alignment.CenterVertically) {
        BrinkChartNumeral(rank, leading.dp, overlap, artwork)
        content()
    }
}

internal fun brinkChartIsCurrent(row: BrinkRemoteEpisode, current: Episode?): Boolean =
    current != null && row.audio.isNotBlank() && row.audio == current.audio

// Rank is decorative artwork. Both charts announce it on the adjacent card.
internal data class BrinkRankScale(val x: Float, val y: Float)

internal fun brinkRankScale(width: Float, height: Float, inkWidth: Int, inkHeight: Int): BrinkRankScale {
    val vertical = height / inkHeight.coerceAtLeast(1)
    // A wide glyph or a second digit should never shrink the numeral vertically.
    return BrinkRankScale(minOf(vertical, width / inkWidth.coerceAtLeast(1)), vertical)
}

// Anchor the ink to the card edge, even for a narrow 1. Leave most of the last digit visible on 10.
internal fun brinkRankCenter(leading: Float, inkWidth: Float, overlap: Float, rtl: Boolean): Float {
    val covered = minOf(overlap, inkWidth * .17f)
    val distance = inkWidth / 2f - covered
    return if (rtl) overlap + distance else leading - distance
}

@Composable
private fun BrinkChartNumeral(rank: String, leading: Dp, overlap: Dp, artwork: Color?) {
    val scheme = MaterialTheme.colorScheme
    val ink = remember(artwork, scheme) {
        artwork?.let { BrinkArtworkTones.actionFill(scheme.background, it, 3f) } ?: scheme.onSurface
    }
    val family = brinkFlexFamily(BrinkOpticalTier.Display, emphasized = true, systemBold = LocalBrinkSystemBold.current)
    val face by LocalFontFamilyResolver.current.resolve(family, FontWeight.Black)
    Spacer(Modifier.width(leading + overlap).height(RankedCardHeight).drawWithCache {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face as Typeface
            textSize = 132.dp.toPx()
            color = ink.toArgb()
        }
        val bounds = Rect()
        paint.getTextBounds(rank, 0, rank.length, bounds)
        val available = (size.width - BrinkSpacing.space50.toPx()).coerceAtLeast(1f)
        val scale = brinkRankScale(available, minOf(size.height, 112.dp.toPx()), bounds.width(), bounds.height())
        val centerX = brinkRankCenter(leading.toPx(), bounds.width() * scale.x, overlap.toPx(),
            layoutDirection == LayoutDirection.Rtl)
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            canvas.save()
            canvas.translate(centerX, center.y)
            canvas.scale(scale.x, scale.y)
            canvas.drawText(rank, -bounds.exactCenterX(), -bounds.exactCenterY(), paint)
            canvas.restore()
        }
    })
}

internal data class BrinkChartPosterGeometry(val width: Float, val rankSpace: Float, val overlap: Float) {
    fun leading(rank: Int): Int = minOf(rankSpace.toInt(), brinkRankWidth(rank)).coerceAtLeast(1)
}

internal fun brinkChartPosterGeometry(available: Float, accessibility: Boolean): BrinkChartPosterGeometry {
    val safe = available.coerceAtLeast(1f)
    val rankSpace = minOf(92f, safe * .22f)
    val width = minOf(safe - rankSpace, if (accessibility) 440f else 340f)
    return BrinkChartPosterGeometry(width, rankSpace, minOf(24f, width * .09f))
}

@Composable
internal fun brinkPosterHeight(side: Dp, overlap: Dp) =
    side + (166 * LocalDensity.current.fontScale).dp - overlap

@Composable
internal fun BrinkDiscoverPosterSkeleton(geometry: BrinkChartPosterGeometry) {
    val side = geometry.width.dp
    Box(Modifier.padding(start = geometry.leading(1).dp)) {
        BrinkSkeletonBlock(Modifier.width(side).height(brinkPosterHeight(side, geometry.overlap.dp)), MaterialTheme.shapes.extraLarge)
    }
}

@Composable
internal fun BrinkDiscoverEpisodePoster(
    row: BrinkRemoteEpisode, rank: Int, rankText: String, geometry: BrinkChartPosterGeometry,
    playing: Boolean, open: () -> Unit, play: (() -> Unit)?,
) {
    val side = geometry.width.dp
    val overlap = geometry.overlap.dp
    val placeholder = R.drawable.brink_podcast_placeholder
    val swatch = rememberCoverSwatch(placeholder, row.artworkUrl)
    val dominant = swatch?.let(BrinkArtworkTones::dominantBackground)
    BrinkRankedRow(rankText, geometry.leading(rank), dominant, Modifier.height(brinkPosterHeight(side, overlap))) {
        BrinkEpisodePoster(row.title, row.showTitle, row.summary, row.publishedAt, row.durationMs, placeholder,
            row.artworkUrl, "", geometry, dominant, playing, open, play,
            modifier = Modifier.semantics { stateDescription = "#$rankText" })
    }
}

private val POSTER_WHITESPACE = Regex("\\s+")

internal fun BrinkEpisodePosterSummary(description: String): String {
    val plain = if (!description.contains('<') && !description.contains('&')) description
        else HtmlCompat.fromHtml(description, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
    return plain.replace(POSTER_WHITESPACE, " ").trim()
}

@Composable
internal fun BrinkEpisodePoster(
    title: String, showTitle: String, description: String, publishedAt: Long, durationMs: Long,
    artwork: Int, artworkUrl: String, fallbackUrl: String, geometry: BrinkChartPosterGeometry,
    dominant: Color?, playing: Boolean, open: () -> Unit, play: (() -> Unit)?,
    modifier: Modifier = Modifier, playEnabled: Boolean = true, openShow: (() -> Unit)? = null,
    extension: CarouselExtension? = null, playFill: Color? = null, playShape: androidx.compose.ui.graphics.Shape? = null,
    onLongClick: (() -> Unit)? = null, menu: (@Composable () -> Unit)? = null,
) {
    val side = geometry.width.dp
    val surface = dominant ?: MaterialTheme.colorScheme.surfaceContainer
    val ink = BrinkArtworkTones.ink(surface)
    val accessibility = LocalDensity.current.fontScale >= 1.6f
    val summary = if (accessibility) "" else remember(description) { BrinkEpisodePosterSummary(description) }
    val density = LocalDensity.current
    val titleStyle = MaterialTheme.typography.titleSmallEmphasized
    val measurer = rememberTextMeasurer()
    val copyWidth = with(density) { (side - BrinkSpacing.space150 * 2).roundToPx().coerceAtLeast(1) }
    val titleLines = remember(title, copyWidth, titleStyle, measurer, summary) {
        if (summary.isNotEmpty() && !measurer.measure(AnnotatedString(title), titleStyle, maxLines = 1,
                constraints = Constraints(maxWidth = copyWidth)).hasVisualOverflow) 1 else 2
    }
    val locale = LocalConfiguration.current.locales[0]
    val uploadTime = rememberUploadTime(publishedAt)
    val body = remember(summary, uploadTime) { if (summary.isBlank()) null else withUploadTime(uploadTime, summary) }
    val details = remember(publishedAt, durationMs, locale) {
        listOfNotNull(publishedAt.takeIf { it > 0 }?.let {
            android.text.format.DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), android.text.format.DateUtils.DAY_IN_MILLIS).toString()
        }, durationMs.takeIf { it > 0 }?.let { brinkDuration(it, locale, days = false) }).joinToString(" · ")
    }
    val meta = if (body == null) withUploadTime(uploadTime, details).orEmpty() else details
    val feedback = LocalBrinkFeedback.current
    val shape = MaterialTheme.shapes.extraLarge
    val height = brinkPosterHeight(side, geometry.overlap.dp)
    val origin = rememberEpisodeOrigin()
    Box(modifier.width(side).height(height).then(origin.modifier)
        .clip(shape).background(surface)
        .combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = { feedback(BrinkHaptic.Selection); origin.open(open) })) {
        Cover(artwork, size = side, artworkUrl = artworkUrl, fallbackArtworkUrl = fallbackUrl, cornerRadius = 0.dp,
            blendInto = surface, showPlaceholder = true, sampleColorsFromImage = true, onSampledCover = extension?.onCover)
        extension?.image?.let { image ->
            Spacer(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(height - side).carouselExtension(image))
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .padding(horizontal = BrinkSpacing.space150).padding(bottom = BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
        ) {
            Text(title, style = titleStyle, color = ink,
                maxLines = titleLines, overflow = TextOverflow.Ellipsis)
            if (body != null) Text(body, style = MaterialTheme.typography.bodySmall,
                color = ink.copy(alpha = .82f), maxLines = 4 - titleLines, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                    Text(showTitle, modifier = if (openShow == null) Modifier else Modifier.clickable(role = Role.Button, onClick = openShow),
                        style = MaterialTheme.typography.labelMedium,
                        color = ink, maxLines = if (accessibility) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall,
                        color = ink.copy(alpha = .82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (play != null) {
                    val label = stringResource(if (playing) R.string.brink_ui_pause_48f9cd else R.string.brink_ui_play_9507b9, title)
                    FilledTonalIconButton(
                        shapes = if (playShape == null) IconButtonDefaults.shapes()
                            else IconButtonDefaults.shapes(shape = playShape, pressedShape = MaterialTheme.shapes.medium),
                        onClick = play, enabled = playEnabled, modifier = Modifier.size(48.dp)
                        .semantics { contentDescription = label },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = playFill ?: ink, contentColor = playFill?.let(BrinkArtworkTones::ink) ?: surface)
                    ) {
                        Icon(if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, null)
                    }
                }
                menu?.invoke()
            }
        }
    }
}
