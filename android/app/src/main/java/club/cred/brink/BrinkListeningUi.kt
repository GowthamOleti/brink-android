@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkListeningRow(
    title: String, detail: String, index: Int, count: Int,
    leading: @Composable () -> Unit, selected: Boolean = false, enabled: Boolean = true,
    trailing: @Composable () -> Unit = { Icon(if (selected) BrinkSymbols.Check else BrinkSymbols.KeyboardArrowRight, null) },
    onClick: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    SegmentedListItem(
        onClick = { feedback(BrinkHaptic.Press); onClick() },
        selected = selected, enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = leading,
        content = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (detail.isBlank()) null else ({
            Text(detail, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }),
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
internal fun BrinkListeningCover(episode: Episode) {
    Cover(episode.artwork, size = 48.dp, cornerRadius = 12.dp, showPlaceholder = true,
        artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists))
}

@Composable
internal fun BrinkListeningEpisode(episode: Episode, duration: String? = null) {
    Row(Modifier.fillMaxWidth().padding(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        BrinkListeningCover(episode)
        Column(Modifier.weight(1f)) {
            Text(episode.showTitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(episode.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (duration != null) Text(duration, style = MaterialTheme.typography.labelLarge.brinkTabular())
    }
}

@Composable
internal fun BrinkListeningHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space100),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
