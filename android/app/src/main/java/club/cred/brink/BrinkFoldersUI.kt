@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import android.os.Build
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceRetention
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.Normalizer
import java.util.Locale

internal data class BrinkLibraryFolder(
    val key: String,
    val name: String,
    val shows: List<Show>,
    val saved: BrinkFolder? = null,
    val color: Int? = null,
) {
    val canEdit: Boolean get() = saved != null || key.startsWith("genre:")
}

private val LibrarySearchMarks = Regex("\\p{M}+")

internal fun brinkLibrarySearchKey(value: String): String =
    LibrarySearchMarks.replace(Normalizer.normalize(value, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

/** Show titles and publishers are re-matched on every keystroke; fold each one (NFD + regex) once. */
private val LibrarySearchKeys = java.util.concurrent.ConcurrentHashMap<String, String>()
private fun cachedLibrarySearchKey(value: String): String = LibrarySearchKeys[value] ?: brinkLibrarySearchKey(value).also {
    if (LibrarySearchKeys.size >= 4_096) LibrarySearchKeys.clear()
    LibrarySearchKeys[value] = it
}

internal fun Show.matchesLibrarySearch(key: String): Boolean =
    cachedLibrarySearchKey(title).contains(key) || cachedLibrarySearchKey(publisher).contains(key)

internal fun LazyListScope.libraryFolderRows(
    folders: List<BrinkLibraryFolder>,
    columns: Int,
    constrained: Boolean,
    sharing: Boolean,
    open: (BrinkLibraryFolder) -> Unit,
    edit: (BrinkLibraryFolder) -> Unit,
    share: (BrinkLibraryFolder) -> Unit,
) {
    items((folders.size + columns - 1) / columns, key = { "folders:${folders[it * columns].key}" }, contentType = { "folder-row" }) { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(columns) { column ->
                val folder = folders.getOrNull(row * columns + column)
                if (folder == null) Spacer(Modifier.weight(1f))
                else key(folder.key) {
                    BrinkFolderTile(folder, constrained, sharing, { open(folder) }, { edit(folder) }, { share(folder) },
                        Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BrinkFolderTile(
    folder: BrinkLibraryFolder,
    constrained: Boolean,
    sharing: Boolean,
    open: () -> Unit,
    edit: () -> Unit,
    share: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val feedback = LocalBrinkFeedback.current
    val restingCorner = if (constrained || !pressed) 30.dp else 16.dp
    val corner = if (constrained) restingCorner else animateDpAsState(
        restingCorner, MaterialTheme.motionScheme.fastSpatialSpec(), label = "Folder corners",
    ).value
    var menu by remember { mutableStateOf(false) }
    val canShare = folder.shows.isNotEmpty()
    val colors = MaterialTheme.colorScheme
    val previewLimit = if (constrained) 1 else 3
    val previews = remember(folder.shows, previewLimit) {
        folder.shows.asSequence().filter { it.artworkUrl.isNotBlank() }.distinctBy { it.artworkUrl }
            .take(previewLimit).toList()
    }
    // Pastel family: a colour the owner picked wins, otherwise the front cover's pastel.
    val accent = folder.color?.let { Color(BrinkFolderColors.palette[it]) }
    val front = previews.firstOrNull()
    val stackSwatch = if (accent == null && front != null) rememberFolderStackSwatch(front.artwork, front.artworkUrl) else null
    val tones = remember(accent, stackSwatch) {
        when {
            accent != null -> BrinkArtworkTones.hue(accent).let { Color.hsv(it, .32f, .98f) to Color.hsv(it, .45f, .30f) }
            stackSwatch != null -> stackSwatch.background to stackSwatch.stroke
            else -> null
        }
    }
    val restingSleeve = tones?.first ?: colors.surfaceContainerHighest
    val restingBody = tones?.let { lerp(it.first, it.second, .14f) } ?: colors.surfaceContainerHigh
    val bodyColor = if (constrained) restingBody else animateColorAsState(restingBody, label = "Folder body").value
    val sleeveColor = if (constrained) restingSleeve else animateColorAsState(restingSleeve, label = "Folder sleeve").value
    val tagColor = tones?.second ?: colors.onSurfaceVariant
    // The sleeve blurs only the folder's own stack, so it needs RenderEffect (Android 12+), not
    // cross-window blur. Constrained devices and memory pressure keep a plain translucent sleeve.
    val blur = LocalBrinkBackdropBlur.current
    val frosted = !constrained && previews.isNotEmpty() && Build.VERSION.SDK_INT >= 31 && !blur.memoryPressure
    val stack = remember { HazeState() }
    val sleeveShape = RoundedCornerShape(topStart = 14.dp, topEnd = 23.dp, bottomStart = corner, bottomEnd = corner)

    Column(
        modifier.clip(RoundedCornerShape(24.dp))
            .combinedClickable(interactionSource = interaction, indication = ripple(), role = Role.Button,
                onLongClickLabel = stringResource(R.string.brink_library_folder_actions),
                onLongClick = { feedback(BrinkHaptic.Selection); menu = true }, onClick = open)
            .padding(bottom = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 200.dp).fillMaxWidth().aspectRatio(1.08f)) {
            // Proportional geometry so 2- and 3-column grids keep the same folder: tab, back panel,
            // covers rising out of the back, and a sleeve hiding the lower half of the stack.
            val height = maxHeight
            val width = maxWidth
            Box(Modifier.matchParentSize().then(if (frosted) Modifier.hazeSource(stack) else Modifier)) {
                Box(Modifier.align(Alignment.TopStart).padding(top = height * .1f).fillMaxWidth(.46f).height(height * .2f)
                    .background(bodyColor, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)))
                Box(Modifier.align(Alignment.BottomCenter).padding(top = height * .19f).fillMaxSize()
                    .background(bodyColor, RoundedCornerShape(topStart = 17.dp, topEnd = 25.dp, bottomStart = 26.dp, bottomEnd = 26.dp)))
                if (previews.isEmpty()) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = height * .27f)) {
                        BrinkShapedIcon(Icons.Default.Folder, MaterialShapes.Cookie4Sided,
                            colors.secondaryContainer, colors.onSecondaryContainer, size = 48.dp)
                    }
                } else {
                    previews.asReversed().forEachIndexed { index, podcast ->
                        val depth = previews.lastIndex - index
                        val angle = when (depth) { 1 -> 10f; 2 -> -10f; else -> 0f }
                        val horizontalOffset = when (depth) { 1 -> width * .1f; 2 -> width * -.1f; else -> 0.dp }
                        val lift = if (depth == 0) 0.dp else height * .03f
                        Cover(podcast.artwork, Modifier.align(Alignment.TopCenter).padding(top = height * .25f - lift)
                            .offset(x = horizontalOffset).rotate(angle).fillMaxWidth(.5f).aspectRatio(1f),
                            artworkUrl = podcast.artworkUrl, cornerRadius = 10.dp)
                    }
                }
            }
            val sleeve = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.5f)
            Box(if (frosted) sleeve.frostedFolderSleeve(stack, sleeveShape, sleeveColor)
                else sleeve.clip(sleeveShape).background(sleeveColor.copy(alpha = .8f))
                    .border(1.dp, Color.White.copy(alpha = .45f), sleeveShape)) {
                Text(pluralStringResource(R.plurals.brink_library_podcast_count, folder.shows.size, folder.shows.size),
                    Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 12.dp, bottom = 10.dp),
                    color = tagColor, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(folder.name, Modifier.widthIn(max = 200.dp).fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp),
            style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_edit_folder)) },
                leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; edit() })
            if (canShare) DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_share_shows)) },
                enabled = !sharing, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menu = false; share() })
        }
    }
}

/** Translucent frosted sleeve: the stack behind stays readable as shapes and colour; the tag stays sharp. */
@Composable
private fun Modifier.frostedFolderSleeve(stack: HazeState, shape: Shape, tint: Color): Modifier {
    val input = remember(stack) { HazeInput.Sources(stack, retention = HazeSourceRetention.ClearWhenUnavailable) }
    val style = remember { HazeBlurStyle { blurRadius(9.dp); noiseFactor(0f) } }
    return clip(shape).hazeBlur(input, style, HazePerformanceMode.Performance)
        .background(tint.copy(alpha = .46f))
        .border(1.dp, Color.White.copy(alpha = .5f), shape)
}

@Composable
internal fun BrinkFolderEditor(
    folder: BrinkLibraryFolder?,
    shows: List<Show>,
    onSave: (String, List<String>, Int?) -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by rememberSaveable(folder?.key) { mutableStateOf(folder?.name.orEmpty()) }
    var selected by rememberSaveable(folder?.key) {
        mutableStateOf(ArrayList(folder?.saved?.showIds ?: folder?.shows?.map { it.id }.orEmpty()))
    }
    var color by rememberSaveable(folder?.key) { mutableStateOf(folder?.color) }
    var query by rememberSaveable(folder?.key) { mutableStateOf("") }
    val selectedSet = remember(selected) { selected.toHashSet() }
    val candidates = remember(shows) { shows.sortedBy { it.title.lowercase(Locale.ROOT) } }
    val matches = remember(candidates, query, selectedSet) {
        val key = brinkLibrarySearchKey(query.trim())
        if (key.isEmpty()) candidates else candidates.filter { it.id in selectedSet || it.matchesLibrarySearch(key) }
    }
    val feedback = LocalBrinkFeedback.current
    val isNew = folder?.saved == null
    val sheetTitle = stringResource(if (isNew) R.string.brink_ui_new_folder_cf28f4 else R.string.brink_library_edit_folder)
    val cancelText = stringResource(R.string.brink_ui_cancel_19766e)
    val saveText = stringResource(if (isNew) R.string.brink_library_create_folder else R.string.brink_ui_save_1509f5)
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).imePadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            Text(sheetTitle, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.padding(bottom = 12.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 12.dp)) {
                item {
                    TextField(name, { name = it.take(80) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        shape = RoundedCornerShape(18.dp), label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) })
                }
                item {
                    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.brink_ui_colour_3a9dfa), style = MaterialTheme.typography.titleMediumEmphasized)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
                            FilterChip(selected = color == null, onClick = { color = null }, label = { Text(stringResource(R.string.brink_ui_none_dc937b)) })
                            BrinkFolderColors.palette.forEachIndexed { index, value ->
                                val swatch = Color(value)
                                Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                    .selectable(color == index, onClick = { feedback(BrinkHaptic.Selection); color = index }, role = Role.RadioButton)
                                    .semantics { contentDescription = BrinkFolderColors.names[index] }, contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(30.dp).background(swatch, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                                        if (color == index) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = BrinkArtworkTones.ink(swatch))
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.brink_library_folder_selected_count, selected.size), style = MaterialTheme.typography.titleMediumEmphasized)
                        if (candidates.isNotEmpty()) {
                            Text(stringResource(R.string.brink_ui_moving_a_show_here_removes_it_from_its_previous_fo_02a1b7),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_shows_b67257)) { query = it }
                        }
                    }
                }
                if (candidates.isEmpty()) item {
                    Text(stringResource(R.string.brink_ui_follow_a_show_to_add_it_to_this_folder_9da620), style = MaterialTheme.typography.bodyMedium)
                } else if (matches.isEmpty()) item {
                    Text(stringResource(R.string.brink_library_no_matches), style = MaterialTheme.typography.bodyMedium)
                }
                items(matches, key = { it.id }) { show ->
                    val checked = show.id in selectedSet
                    val position = when (show.id) {
                        matches.first().id -> if (matches.size == 1) RoundedCornerShape(22.dp) else RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
                        matches.last().id -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 22.dp, bottomEnd = 22.dp)
                        else -> RoundedCornerShape(4.dp)
                    }
                    ListItem(supportingContent = { Text(show.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.clip(position).toggleable(checked, role = Role.Checkbox, onValueChange = {
                            feedback(BrinkHaptic.Selection)
                            selected = ArrayList(selected).apply { if (checked) remove(show.id) else add(show.id) }
                        }),
                        leadingContent = { Cover(show.artwork, size = 40.dp, artworkUrl = show.artworkUrl) },
                        trailingContent = { Checkbox(checked, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (onDelete != null) item {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) }
                }
            }
            ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                clickableItem(onClick = dismiss, label = cancelText, weight = 1f)
                clickableItem(onClick = { feedback(BrinkHaptic.Confirm); onSave(name.trim(), selected, color) },
                    label = saveText, weight = 1f, enabled = name.isNotBlank() && (!isNew || selected.isNotEmpty()))
            }
        }
    }
}
