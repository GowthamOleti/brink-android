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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val canDelete: Boolean get() = saved != null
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

internal fun LazyGridScope.libraryFolderRows(
    folders: List<BrinkLibraryFolder>,
    columns: Int,
    constrained: Boolean,
    sharing: Boolean,
    open: (BrinkLibraryFolder) -> Unit,
    edit: (BrinkLibraryFolder) -> Unit,
    share: (BrinkLibraryFolder) -> Unit,
    requestDelete: ((BrinkLibraryFolder) -> Unit)? = null,
) {
    items((folders.size + columns - 1) / columns, key = { "folders:${folders[it * columns].key}" },
        span = { GridItemSpan(maxLineSpan) }, contentType = { "folder-row" }) { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space250), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            repeat(columns) { column ->
                val folder = folders.getOrNull(row * columns + column)
                if (folder == null) Spacer(Modifier.weight(1f))
                else key(folder.key) {
                    BrinkFolderTile(folder, constrained, sharing, { open(folder) }, { edit(folder) }, { share(folder) },
                        Modifier.weight(1f), requestDelete = requestDelete?.let { request -> { request(folder) } })
                }
            }
        }
    }
}

internal data class BrinkFolderCover(val artwork: Int, val artworkUrl: String)

@Composable
private fun BrinkFolderTile(
    folder: BrinkLibraryFolder,
    constrained: Boolean,
    sharing: Boolean,
    open: () -> Unit,
    edit: () -> Unit,
    share: () -> Unit,
    modifier: Modifier = Modifier,
    requestDelete: (() -> Unit)? = null,
) {
    val previews = remember(folder.shows, constrained) {
        folder.shows.asSequence().filter { it.artworkUrl.isNotBlank() }.distinctBy { it.artworkUrl }
            .take(if (constrained) 1 else 3).map { BrinkFolderCover(it.artwork, it.artworkUrl) }.toList()
    }
    val canShare = folder.shows.isNotEmpty()
    BrinkFolderTile(
        title = folder.name,
        subtitle = pluralStringResource(R.plurals.brink_library_podcast_count, folder.shows.size, folder.shows.size),
        previews = previews,
        constrained = constrained,
        accent = folder.color?.let { Color(BrinkFolderColors.palette[it]) },
        onOpen = open,
        modifier = modifier,
        actions = if (!canShare && !folder.canEdit) null else ({ dismiss ->
            if (folder.canEdit) DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_edit_folder)) },
                leadingIcon = { Icon(BrinkSymbols.Edit, null) }, onClick = { dismiss(); edit() })
            if (canShare) DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_share_shows)) },
                enabled = !sharing, leadingIcon = { Icon(BrinkSymbols.Share, null) }, onClick = { dismiss(); share() })
            if (folder.canDelete && requestDelete != null) DropdownMenuItem(
                text = { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) },
                leadingIcon = { Icon(BrinkSymbols.Delete, null) },
                onClick = { dismiss(); requestDelete() },
            )
        }),
    )
}

@Composable
internal fun BrinkFolderTile(
    title: String,
    subtitle: String,
    previews: List<BrinkFolderCover>,
    constrained: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    actions: (@Composable (() -> Unit) -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val feedback = LocalBrinkFeedback.current
    val restingCorner = if (constrained || !pressed) 30.dp else 16.dp
    val corner = if (constrained) restingCorner else animateDpAsState(
        restingCorner, MaterialTheme.motionScheme.fastSpatialSpec(), label = "Folder corners",
    ).value
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    // A folder's chosen colour takes priority over the front cover's pastel.
    val front = previews.firstOrNull()
    val stackSwatch = if (accent == null && front != null) rememberCoverSwatch(front.artwork, front.artworkUrl) else null
    val (restingBody, restingSleeve) = remember(accent, stackSwatch) {
        val pastel = accent?.let { Color.hsv(BrinkArtworkTones.hue(it), .32f, .98f) }
            ?: stackSwatch?.background ?: Color(0xFFD8D8D8)
        lerp(pastel, Color.White, .22f) to lerp(pastel, Color.White, .44f)
    }
    val bodyColor = if (constrained) restingBody else animateColorAsState(restingBody, label = "Folder body").value
    val sleeveColor = if (constrained) restingSleeve else animateColorAsState(restingSleeve, label = "Folder sleeve").value
    // The sleeve blurs only the folder's own stack, so it needs RenderEffect (Android 12+), not
    // cross-window blur. Constrained devices and memory pressure keep a plain translucent sleeve.
    val blur = LocalBrinkBackdropBlur.current
    val frosted = !constrained && previews.isNotEmpty() && Build.VERSION.SDK_INT >= 31 && !blur.memoryPressure
    val stack = remember { HazeState() }

    Column(
        modifier.clip(RoundedCornerShape(24.dp))
            .brinkContextClick(onContextClick = actions?.let { { feedback(BrinkHaptic.Selection); menu = true } })
            .combinedClickable(interactionSource = interaction, indication = ripple(), role = Role.Button,
                onLongClickLabel = stringResource(R.string.brink_library_folder_actions),
                onLongClick = actions?.let { { feedback(BrinkHaptic.Selection); menu = true } }, onClick = onOpen)
            .padding(bottom = BrinkSpacing.space50),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 200.dp).fillMaxWidth().aspectRatio(1.08f)) {
            // Proportional geometry so 2- and 3-column grids keep the same folder: tab, back panel,
            // covers rising out of the back, and a sleeve hiding the lower half of the stack.
            val height = maxHeight
            val width = maxWidth
            // Fit both radii into the sleeve so neither layer scales its bottom corners independently.
            val bottomCorner = minOf(corner, height * .25f)
            val bodyShape = RoundedCornerShape(topStart = 17.dp, topEnd = 25.dp,
                bottomStart = bottomCorner, bottomEnd = bottomCorner)
            val sleeveShape = RoundedCornerShape(topStart = minOf(14.dp, height * .25f),
                topEnd = minOf(23.dp, height * .25f), bottomStart = bottomCorner, bottomEnd = bottomCorner)
            Box(Modifier.matchParentSize().then(if (frosted) Modifier.hazeSource(stack) else Modifier)) {
                Box(Modifier.align(Alignment.TopStart).padding(top = height * .1f).fillMaxWidth(.46f).height(height * .2f)
                    .background(bodyColor, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)))
                Box(Modifier.align(Alignment.BottomCenter).padding(top = height * .19f).fillMaxSize()
                    .background(bodyColor, bodyShape))
                if (previews.isEmpty()) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = height * .27f)) {
                        BrinkShapedIcon(BrinkSymbols.Folder, MaterialShapes.Cookie4Sided,
                            colors.secondaryContainer, colors.onSecondaryContainer, size = 48.dp)
                    }
                } else {
                    previews.asReversed().forEachIndexed { index, podcast ->
                        val depth = previews.lastIndex - index
                        val angle = when (depth) { 1 -> 10f; 2 -> -10f; else -> 0f }
                        val horizontalOffset = when (depth) { 1 -> width * .1f; 2 -> width * -.1f; else -> 0.dp }
                        val lift = if (depth == 0) 0.dp else height * .03f
                        Cover(podcast.artwork, Modifier.align(Alignment.TopCenter).padding(top = height * .19f - lift)
                            .offset(x = horizontalOffset).rotate(angle).brinkArtworkBorder(10.dp), size = width * .58f,
                            artworkUrl = podcast.artworkUrl, cornerRadius = 8.dp, sampleColorsFromImage = depth == 0 && accent == null)
                    }
                }
            }
            val sleeve = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.5f)
            Box(if (frosted) sleeve.frostedFolderSleeve(stack, sleeveShape, sleeveColor)
                else sleeve.clip(sleeveShape).background(sleeveColor.copy(alpha = .86f))
                    .border(1.dp, Color.White.copy(alpha = .45f), sleeveShape))
        }
        Column(Modifier.widthIn(max = 200.dp).fillMaxWidth().padding(start = BrinkSpacing.space75, end = BrinkSpacing.space75, top = BrinkSpacing.space100),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (actions != null) DropdownMenu(menu, onDismissRequest = { menu = false }) {
            actions { menu = false }
        }
    }
}

/** Translucent frosted sleeve that lets the shapes and colours of the stack show through. */
@Composable
private fun Modifier.frostedFolderSleeve(stack: HazeState, shape: Shape, tint: Color): Modifier {
    val input = remember(stack) { HazeInput.Sources(stack, retention = HazeSourceRetention.ClearWhenUnavailable) }
    val style = remember { HazeBlurStyle { blurRadius(9.dp); noiseFactor(0f) } }
    return clip(shape).hazeBlur(input, style, HazePerformanceMode.Performance)
        .background(tint.copy(alpha = .72f))
        .border(1.dp, Color.White.copy(alpha = .5f), shape)
}

/** The shared folder palette. A cleared selection restores the artwork-derived tint. */
@Composable
internal fun BrinkFolderColorPicker(selected: Int?, onSelect: (Int?) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
        verticalArrangement = Arrangement.Center,
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { feedback(BrinkHaptic.Selection); onSelect(null) },
            label = { Text(stringResource(R.string.brink_ui_none_dc937b)) },
            shapes = FilterChipDefaults.shapes(),
        )
        BrinkFolderColors.palette.forEachIndexed { index, value ->
            val swatch = Color(value)
            Box(
                Modifier.size(48.dp).clip(MaterialTheme.shapes.medium)
                    .selectable(selected == index, onClick = {
                        feedback(BrinkHaptic.Selection)
                        onSelect(index)
                    }, role = Role.RadioButton)
                    .semantics { contentDescription = BrinkFolderColors.names[index] },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(30.dp).background(swatch, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                    if (selected == index) Icon(BrinkSymbols.Check, null, Modifier.size(18.dp), tint = BrinkArtworkTones.ink(swatch))
                }
            }
        }
    }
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
    // Only followed shows are listed here; an unfollowed one stayed selected, counted in "N selected" but impossible
    // to see or uncheck, and rejoined the folder if followed again.
    var selected by rememberSaveable(folder?.key) {
        val listed = shows.mapTo(HashSet()) { it.id }
        mutableStateOf(ArrayList((folder?.saved?.showIds ?: folder?.shows?.map { it.id }.orEmpty()).filter { it in listed }))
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
        BrinkSheetHeader(sheetTitle, dismiss)
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).imePadding().padding(horizontal = BrinkSpacing.space300).padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space200)) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
                contentPadding = PaddingValues(bottom = BrinkSpacing.space150)) {
                item {
                    TextField(name, { name = it.take(80) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        shape = RoundedCornerShape(18.dp), label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) })
                }
                item {
                    Column(Modifier.padding(vertical = BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        Text(stringResource(R.string.brink_ui_colour_3a9dfa), style = MaterialTheme.typography.titleMediumEmphasized)
                        BrinkFolderColorPicker(color) { color = it }
                    }
                }
                item {
                    Column(Modifier.padding(bottom = BrinkSpacing.space125), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        Text(stringResource(R.string.brink_library_folder_selected_count, selected.size), style = MaterialTheme.typography.titleMediumEmphasized)
                        if (candidates.isNotEmpty()) {
                            Text(stringResource(R.string.brink_ui_moving_a_show_here_removes_it_from_its_previous_fo_02a1b7),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_shows_b67257)) { query = it }
                        }
                    }
                }
                if (candidates.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_follows),
                        stringResource(R.string.brink_ui_follow_a_show_to_add_it_to_this_folder_9da620), BrinkSymbols.Folder, compact = true)
                } else if (matches.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_matches), stringResource(R.string.brink_empty_search_support),
                        BrinkSymbols.Search, BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
                    }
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
                    TextButton(onClick = onDelete, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) }
                }
            }
            ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                clickableItem(onClick = dismiss, label = cancelText, weight = 1f)
                clickableItem(onClick = { feedback(BrinkHaptic.Confirm); onSave(name.trim(), selected, color) },
                    label = saveText, weight = 1f, enabled = name.isNotBlank() && (!isNew || selected.isNotEmpty()))
            }
        }
    }
}

/**
 * A white frame around a cover with outer corners [corner] (Library folders, shortcut tiles and shows). Drawn as a
 * white backing with the image inset by [width], so the cover's own anti-aliased edge can't show outside the frame;
 * give the Cover `corner - width` so the inner corners follow the outer ones.
 */
internal fun Modifier.brinkArtworkBorder(corner: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp = 2.dp): Modifier =
    background(Color.White, RoundedCornerShape(corner)).padding(width)
