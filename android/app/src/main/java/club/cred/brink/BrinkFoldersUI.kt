@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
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
    onSave: (String, List<String>) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(folder?.id) { mutableStateOf(folder?.name.orEmpty()) }
    var selected by rememberSaveable(folder?.id) { mutableStateOf(folder?.showIds.orEmpty()) }
    val selectedSet = remember(selected) { selected.toHashSet() }
    val candidates = remember(shows, followed) { shows.filter { it.id in followed }.sortedBy { it.title.lowercase() } }
    val feedback = LocalBrinkFeedback.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = BrinkElevation.level1) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).imePadding().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (folder == null) "New folder" else "Edit folder", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name, { name = it.take(80) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Folder name") })
            Text("Choose shows · ${selected.size} selected", style = MaterialTheme.typography.titleMedium)
            Text("Moving a show here removes it from its previous folder.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                if (candidates.isEmpty()) item { Text("Follow a show to add it to this folder.", style = MaterialTheme.typography.bodyMedium) }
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
                clickableItem(onClick = onDismiss, label = "Cancel", weight = 1f)
                clickableItem(onClick = { feedback(BrinkHaptic.Confirm); onSave(name.trim(), selected) }, label = "Save folder", weight = 1f,
                    enabled = name.isNotBlank())
            }
        }
    }
}
