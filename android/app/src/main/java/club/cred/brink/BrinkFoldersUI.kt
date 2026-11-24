@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Callback-only folder editing; the screen owns persistence and exclusive membership updates. */
@Composable
internal fun BrinkFolderEditor(folder: BrinkFolder?, shows: List<Show>, followed: Set<String>,
    color: Int? = null, onColor: ((Int?) -> Unit)? = null,
    onSave: (String, List<String>) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(folder?.id) { mutableStateOf(folder?.name.orEmpty()) }
    var selected by rememberSaveable(folder?.id) { mutableStateOf(folder?.showIds.orEmpty()) }
    val selectedSet = remember(selected) { selected.toHashSet() }
    val candidates = remember(shows, followed) { shows.filter { it.id in followed }.sortedBy { it.title.lowercase() } }
    val feedback = LocalBrinkFeedback.current
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).imePadding().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (folder == null) "New folder" else "Edit folder", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name, { name = it.take(80) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) })
            if (onColor != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.brink_ui_colour_3a9dfa), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(end = 4.dp))
                FilterChip(selected = color == null, onClick = { onColor(null) }, label = { Text(stringResource(R.string.brink_ui_none_dc937b)) })
                BrinkFolderColors.palette.forEachIndexed { index, value ->
                    Box(Modifier.size(28.dp).background(androidx.compose.ui.graphics.Color(value), androidx.compose.foundation.shape.CircleShape)
                        .clickable(role = androidx.compose.ui.semantics.Role.RadioButton) { feedback(BrinkHaptic.Selection); onColor(index) }
                        .semantics { contentDescription = BrinkFolderColors.names[index] + if (color == index) ", selected" else "" }) {
                        if (color == index) Icon(Icons.Default.Check, null, Modifier.align(Alignment.Center).size(16.dp), tint = androidx.compose.ui.graphics.Color.White)
                    }
                }
            }
            Text("Choose shows · ${selected.size} selected", style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.brink_ui_moving_a_show_here_removes_it_from_its_previous_fo_02a1b7), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                if (candidates.isEmpty()) item { Text(stringResource(R.string.brink_ui_follow_a_show_to_add_it_to_this_folder_9da620), style = MaterialTheme.typography.bodyMedium) }
                items(candidates, key = { it.id }) { show ->
                    fun toggle() {
                        feedback(BrinkHaptic.Selection)
                        selected = if (show.id in selectedSet) selected.filterNot { it == show.id } else selected + show.id
                    }
                    ListItem(content = { Text(show.title) }, supportingContent = { Text(show.publisher) },
                        onClick = ::toggle,
                        leadingContent = { Cover(show.artwork, size = 40.dp, artworkUrl = show.artworkUrl) },
                        trailingContent = { Checkbox(show.id in selectedSet, { toggle() }) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                }
            }
            ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                clickableItem(onClick = dismiss, label = "Cancel", weight = 1f)
                clickableItem(onClick = { feedback(BrinkHaptic.Confirm); onSave(name.trim(), selected) }, label = "Save folder", weight = 1f,
                    enabled = name.isNotBlank())
            }
        }
    }
}
