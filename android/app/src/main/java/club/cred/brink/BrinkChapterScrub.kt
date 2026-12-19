package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The same filtered boundaries drive the cutouts and the magnets. */
internal class BrinkChapterScrub(val timeline: BrinkChapterTimeline, widthPx: Int, gapPx: Float) {
    private val duration = timeline.durationMs ?: 0L
    private val radius = if (widthPx > 0) (gapPx / widthPx).coerceAtMost(.012f) else 0f
    private val starts = buildList<Long> {
        if (duration <= 0 || widthPx <= 0) return@buildList
        var previous = Float.NEGATIVE_INFINITY
        for (chapter in timeline.chapters) {
            if (chapter.startMs == 0L) continue
            val x = (chapter.startMs.toDouble() / duration).toFloat() * widthPx
            if (x - previous >= gapPx * 2) {
                add(chapter.startMs)
                previous = x
            }
        }
    }
    val breaks = starts.map { (it.toDouble() / duration).toFloat() }

    fun magnet(value: Float, held: Long?, rate: Float = 1f): Long? {
        if (value <= 0f || value >= 1f || !value.isFinite() || breaks.isEmpty()) return null
        val result = breaks.binarySearch(value)
        if (result >= 0) return starts[result]
        val next = -result - 1
        val left = breaks.getOrNull(next - 1) ?: 0f
        val right = breaks.getOrNull(next) ?: 1f
        val nearest = if (value - left <= right - value) next - 1 else next
        val start = starts.getOrNull(nearest) ?: return null
        // Slightly wider release zone prevents a second pulse from small finger movements.
        return start.takeIf { abs(value - breaks[nearest]) <= radius * rate * (if (start == held) 1.5f else 1f) }
    }
}

private data class ScrubAnchor(val fraction: Float, val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
        val center = anchorBounds.left + (x * anchorBounds.width).roundToInt()
        val right = (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)
        val top = anchorBounds.top - popupContentSize.height - gap
        return IntOffset((center - popupContentSize.width / 2).coerceIn(gap, right), top.coerceAtLeast(gap))
    }
}

@Composable
internal fun BrinkChapterPreview(episode: Episode, timeline: BrinkChapterTimeline, position: Long, snapped: Boolean, rate: Float) {
    val duration = timeline.durationMs ?: return
    val progress = timeline.at(position)
    val chapter = progress.current
    if (chapter == null && rate == 1f) return
    val percent = (rate * 100).roundToInt().coerceAtMost(99)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val sensitivity = remember(percent, locale) {
        java.text.NumberFormat.getPercentInstance(locale).format(percent / 100.0)
    }
    val gap = with(LocalDensity.current) { BrinkSpacing.space200.roundToPx() }
    val cover = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player)
    val art = remember(timeline, chapter) {
        chapter?.let { BrinkChapterArtworkPolicy.artworkAt(timeline, progress.index) }
    }
    // Avoid starting requests for every thumbnail crossed in one fast sweep.
    var settled by remember(art) { mutableStateOf(false) }
    LaunchedEffect(art) { if (art != null) { delay(80); settled = true } }
    val time = remember(position / 1000) { timestamp(position) }
    Popup(popupPositionProvider = ScrubAnchor((position.toDouble() / duration).toFloat(), gap)) {
        Surface(Modifier.widthIn(max = 244.dp).clearAndSetSemantics { }, shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shadowElevation = 6.dp) {
            Row(Modifier.padding(BrinkSpacing.space100).padding(end = BrinkSpacing.space100),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
                if (chapter != null) Cover(episode.artwork, size = 48.dp, artworkUrl = if (settled) art ?: cover else cover,
                    cornerRadius = 14.dp, fallbackArtworkUrl = cover, decodeSizePx = 144)
                Column(Modifier.weight(1f, fill = false)) {
                    if (chapter != null) Text(chapter.title.ifBlank { stringResource(R.string.brink_ui_chapter_6c2961, progress.index + 1) },
                        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (rate < 1f) Text(stringResource(R.string.brink_scrub_sensitivity, sensitivity),
                        style = MaterialTheme.typography.labelSmall)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        if (snapped) Icon(BrinkSymbols.Check, null, Modifier.size(16.dp))
                        Text(time, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
