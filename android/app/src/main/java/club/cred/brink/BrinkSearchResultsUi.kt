package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** [text] with the words that matched the search in bold, so a listener sees why a row is here. */
@Composable
internal fun rememberBrinkSearchHighlight(text: String, query: String?): AnnotatedString = remember(text, query) {
    val ranges = if (query.isNullOrBlank()) emptyList() else BrinkSearchUnderstanding.highlights(text, query)
    if (ranges.isEmpty()) AnnotatedString(text) else buildAnnotatedString {
        append(text)
        ranges.forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
    }
}

/** "Showing results for …" when the typed query was misspelled or padded; tapping puts the fix in the field. */
@Composable
internal fun BrinkSearchCorrectionBanner(correction: String, onUse: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100, top = BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Icon(BrinkSymbols.AutoAwesome, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.brink_search_showing_for, correction), Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onUse, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_search_use_spelling)) }
    }
}

/** The show the listener plainly meant: large artwork on an artwork-tinted panel, with follow at hand. */
@Composable
internal fun BrinkSearchTopResult(show: Show, query: String, actions: BrinkDiscoverActions, modifier: Modifier = Modifier) {
    val feedback = LocalBrinkFeedback.current
    val sampled = rememberInboxButtonColors(show.artwork, show.artworkUrl)
    val dark = LocalBrinkDarkTheme.current
    val palette = remember(sampled, dark) { if (dark) null else brinkSoftPastelColors(sampled) }
    val panel = palette?.surface ?: MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = palette?.onSurface ?: MaterialTheme.colorScheme.onSurface
    val soft = palette?.onSurfaceVariant ?: MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.padding(horizontal = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(stringResource(R.string.brink_search_top_result), Modifier.semantics { heading() }.padding(top = BrinkSpacing.space200),
            style = MaterialTheme.typography.titleLargeEmphasized)
        Surface(onClick = { feedback(BrinkHaptic.Press); actions.open(show) }, modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = ink) {
            BrinkTopResultLayout(
                cover = { side -> Cover(show.artwork, size = side, artworkUrl = show.artworkUrl, cornerRadius = 16.dp) },
                follow = {
                    BrinkDiscoverFollow(show, actions, size = 48.dp,
                        containerColor = palette?.primaryContainer ?: MaterialTheme.colorScheme.surfaceContainerHighest)
                },
            ) {
                Text(rememberBrinkSearchHighlight(show.title, query), style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyMedium, color = soft,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (show.category.isNotBlank()) Text(brinkUiLabel(show.category), style = MaterialTheme.typography.labelLarge,
                    color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Keep the artwork and Follow together above the title when a third column would squeeze the text. */
@Composable
private fun BrinkTopResultLayout(cover: @Composable (Dp) -> Unit, follow: @Composable () -> Unit,
    details: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
        val gap = Arrangement.spacedBy(BrinkSpacing.space200)
        val lines = Arrangement.spacedBy(BrinkSpacing.space50)
        if (maxWidth < 184.dp + 152.dp * LocalDensity.current.fontScale) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    cover(88.dp)
                    follow()
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = lines) { details() }
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            cover(104.dp)
            Column(Modifier.weight(1f), verticalArrangement = lines) { details() }
            follow()
        }
    }
}

@Composable
internal fun BrinkSearchTopResultSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = BrinkSpacing.space200).brinkLoadingSemantics(),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        // The heading's own text, drawn clear, so the line is as tall as the real one at every font size.
        Box(Modifier.padding(top = BrinkSpacing.space200), contentAlignment = Alignment.CenterStart) {
            Text(stringResource(R.string.brink_search_top_result), style = MaterialTheme.typography.titleLargeEmphasized,
                color = Color.Transparent)
            BrinkSkeletonLine(.36f, 20.dp)
        }
        Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
            BrinkTopResultLayout(
                cover = { side -> BrinkSkeletonBlock(Modifier.size(side), RoundedCornerShape(16.dp), artwork = true) },
                follow = { BrinkSkeletonBlock(Modifier.size(48.dp)) },
            ) {
                BrinkSkeletonLine(.82f, 20.dp)
                BrinkSkeletonLine(.56f, 14.dp)
                BrinkSkeletonLine(.38f, 12.dp)
            }
        }
    }
}

/**
 * The show-notes passage that matched, with the query's words in bold (iPhone episode results). Only for a match the
 * title doesn't already explain, and only from the bounded result's own short description.
 */
internal object BrinkSearchExcerpt {
    private val tags = Regex("<[^>]+>")
    private val spaces = Regex("\\s+")

    fun of(title: String, description: String, query: String, radius: Int = 48, length: Int = 160): String? {
        if (query.isBlank() || description.isBlank()) return null
        if (BrinkSearchUnderstanding.highlights(title, query).isNotEmpty()) return null
        val plain = description.replace(tags, " ").replace(spaces, " ").trim()
        val first = BrinkSearchUnderstanding.highlights(plain, query).firstOrNull() ?: return null
        val start = (first.first - radius).coerceAtLeast(0).let { from ->
            if (from == 0) 0 else plain.indexOf(' ', from).takeIf { it in from until first.first }?.plus(1) ?: from
        }
        val end = (start + length).coerceAtMost(plain.length).let { to ->
            if (to == plain.length) to else plain.lastIndexOf(' ', to).takeIf { it > first.last } ?: to
        }
        return (if (start > 0) "…" else "") + plain.substring(start, end).trim() + (if (end < plain.length) "…" else "")
    }
}

@Composable
internal fun BrinkSearchNotesExcerpt(title: String, description: String, query: String, modifier: Modifier = Modifier) {
    val excerpt = remember(title, description, query) { BrinkSearchExcerpt.of(title, description, query) } ?: return
    val label = stringResource(R.string.brink_p15_show_notes)
    Text(rememberBrinkSearchHighlight(excerpt, query),
        modifier.fillMaxWidth().padding(start = BrinkSpacing.space200 + 56.dp + BrinkSpacing.space200, end = BrinkSpacing.space200,
            bottom = BrinkSpacing.space100).semantics { contentDescription = "$label. $excerpt" },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3, overflow = TextOverflow.Ellipsis)
}
