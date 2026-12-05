@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow

internal fun LazyListScope.brinkYouTubeDirectory(channels: List<BrinkYouTubeDirectory.Channel>, expanded: Boolean,
    toggleExpanded: () -> Unit, open: (BrinkYouTubeDirectory.Channel) -> Unit) {
    if (channels.isEmpty()) return
    item(key = "youtube-heading") {
        Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space300, end = BrinkSpacing.space200, top = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brink_youtube_podcasts), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (channels.size > 4) TextButton(onClick = toggleExpanded, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (expanded) R.string.brink_youtube_show_less else R.string.brink_youtube_see_all))
            }
        }
    }
    items(if (expanded) channels else channels.take(4), key = { "youtube:${it.sourceId}" }) { channel ->
        ListItem(onClick = { open(channel) }, content = { Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(BrinkSymbols.PlayCircleOutline, null) })
    }
}
