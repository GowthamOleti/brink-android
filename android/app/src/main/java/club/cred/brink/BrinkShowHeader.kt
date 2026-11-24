@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkShowHeader(show: Show, actions: @Composable () -> Unit) {
    val height = LocalConfiguration.current.screenHeightDp.dp
    val pageColor = MaterialTheme.colorScheme.background
    val topColor = LocalBrinkCoverTop.current ?: pageColor
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        if (availableWidth >= 600.dp || availableWidth > height * 1.2f) {
            val coverWidth = (availableWidth * .42f).coerceAtMost(308.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(show.artwork, artworkUrl = show.artworkUrl, size = coverWidth,
                    modifier = Modifier.width(coverWidth).aspectRatio(1f), cornerRadius = 24.dp, contentScale = ContentScale.Fit)
                BrinkShowIdentity(show, Modifier.weight(1f), actions)
            }
        } else Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                Cover(show.artwork, artworkUrl = show.artworkUrl, modifier = Modifier.fillMaxSize(),
                    size = availableWidth, cornerRadius = 0.dp, contentScale = ContentScale.Crop)
                Spacer(Modifier.matchParentSize().drawWithCache {
                    val fade = Brush.verticalGradient(
                        0f to topColor, .025f to topColor.copy(alpha = .35f), .05f to topColor.copy(alpha = 0f),
                        .95f to pageColor.copy(alpha = 0f), .975f to pageColor.copy(alpha = .35f), 1f to pageColor,
                    )
                    onDrawBehind { drawRect(fade) }
                })
            }
            BrinkShowIdentity(show, Modifier.fillMaxWidth().padding(horizontal = 24.dp), actions)
        }
    }
}

@Composable
private fun BrinkShowIdentity(show: Show, modifier: Modifier, actions: @Composable () -> Unit) {
    var expanded by rememberSaveable(show.id) { mutableStateOf(false) }
    var overflows by remember(show.id, show.description) { mutableStateOf(false) }
    Column(modifier.padding(bottom = 16.dp).semantics { heading(); contentDescription = show.title },
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val byline = listOf(
                show.publisher.takeUnless { it.equals(show.title, ignoreCase = true) }.orEmpty(), show.category,
            ).filter(String::isNotBlank).distinct().joinToString(" · ")
            if (byline.isNotEmpty()) {
                Text(byline, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        actions()
        if (show.description.isNotBlank()) {
            Text(show.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow })
            if (expanded || overflows) TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.brink_design_hide_description else R.string.brink_design_about_show))
            }
        }
    }
}
