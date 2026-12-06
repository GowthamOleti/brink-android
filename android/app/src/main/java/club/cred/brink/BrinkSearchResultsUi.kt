package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
            Row(Modifier.padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(show.artwork, size = 104.dp, artworkUrl = show.artworkUrl)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    Text(rememberBrinkSearchHighlight(show.title, query), style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyMedium, color = soft,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (show.category.isNotBlank()) Text(brinkUiLabel(show.category), style = MaterialTheme.typography.labelLarge,
                        color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BrinkDiscoverFollow(show, actions, size = 48.dp,
                    containerColor = palette?.primaryContainer ?: MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        }
    }
}

/**
 * The top result's footprint while the directory answers: the same heading line, then a card with the same padding
 * around a 104 dp cover and a 48 dp follow button. A top result that arrives takes its place without moving the
 * rows below. Its height is the cover's, as for any top result whose title fits beside it.
 */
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
            Row(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200),
                verticalAlignment = Alignment.CenterVertically) {
                BrinkSkeletonBlock(Modifier.size(104.dp), RoundedCornerShape(8.dp), artwork = true)
                Column(Modifier.weight(1f)) {
                    BrinkSkeletonLine(.82f, 20.dp)
                    BrinkSkeletonLine(.56f, 14.dp)
                    BrinkSkeletonLine(.38f, 12.dp)
                }
                BrinkSkeletonBlock(Modifier.size(48.dp))
            }
        }
    }
}
