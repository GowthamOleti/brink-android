@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs

@Composable
internal fun BrinkBookmarkHeader(subtitle: String?, onClose: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            Text(stringResource(R.string.brink_ui_bookmarks_96316f),
                Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized)
            if (onClose != null) {
                FilledTonalIconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Close, stringResource(R.string.brink_ui_close_bookmarks_da0800))
                }
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun BrinkBookmarkEpisodeContext(episode: Episode, modifier: Modifier = Modifier, time: String? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        val decodeSize = with(LocalDensity.current) { 44.dp.roundToPx().coerceIn(1, 176) }
        Cover(episode.artwork, size = 44.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
            decodeSizePx = decodeSize, showPlaceholder = true, cornerRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (episode.showTitle.isNotBlank()) {
                Text(episode.showTitle, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(episode.title, style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (time != null) Text(time, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun BrinkBookmarkListHeading(count: Int, sort: BrinkBookmarkSort, onSort: (BrinkBookmarkSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically) {
        Text(if (count == 1) stringResource(R.string.brink_ui_saved_moment_e55f78)
            else stringResource(R.string.brink_label_saved_moments, count),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
        Box {
            TextButton(onClick = { feedback(BrinkHaptic.Press); expanded = true }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.brink_label_sort), Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(brinkUiLabel(sort.label))
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(ButtonDefaults.IconSize))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                BrinkBookmarkSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(brinkUiLabel(option.label)) },
                        onClick = {
                            expanded = false
                            if (option != sort) {
                                feedback(BrinkHaptic.Selection)
                                onSort(option)
                            }
                        },
                        trailingIcon = if (option == sort) ({ Icon(Icons.Default.Check, null) }) else null,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BrinkBookmarkCard(
    bookmark: Bookmark,
    episode: Episode?,
    playbackAvailable: Boolean,
    writable: Boolean,
    onPlay: (Long) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    showEpisode: Boolean = false,
    stackEpisodeActions: Boolean = false,
    onOpenEpisode: (() -> Unit)? = null,
    onOpenShow: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = LocalBrinkFeedback.current
    val position = bookmarkPlaybackTimeMs(bookmark.positionMs)
    val time = timestamp(position)
    var menu by remember { mutableStateOf(false) }
    val shareAvailable = remember(episode) { BrinkBookmarkSharing.canShare(episode) }
    val optionsEnabled = writable || shareAvailable || onOpenEpisode != null || onOpenShow != null
    val bookmarkMenu: @Composable () -> Unit = {
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2)) },
                leadingIcon = { Icon(Icons.Default.EditNote, null) }, enabled = writable,
                onClick = { menu = false; onEdit() })
            if (shareAvailable) {
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
                    leadingIcon = { Icon(Icons.Default.Share, null) }, enabled = writable,
                    onClick = { menu = false; feedback(BrinkHaptic.Press); onShare() })
            }
            if (onOpenEpisode != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_episode_details_8476bd)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Notes, null) },
                    onClick = { menu = false; onOpenEpisode() })
            }
            if (onOpenShow != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) },
                    leadingIcon = { Icon(Icons.Default.Podcasts, null) },
                    onClick = { menu = false; onOpenShow() })
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                leadingIcon = { Icon(Icons.Default.DeleteOutline, null) }, enabled = writable,
                onClick = { menu = false; onDelete() },
            )
        }
    }
    Surface(modifier.fillMaxWidth(), shape = if (showEpisode) MaterialTheme.shapes.large else MaterialTheme.shapes.extraLarge,
        color = if (showEpisode) colors.surfaceContainerLow else colors.surfaceContainer) {
        Column(Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(if (showEpisode) BrinkSpacing.small else BrinkSpacing.medium)) {
            if (showEpisode) {
                val episodeDetails: @Composable (Modifier) -> Unit = { detailsModifier ->
                    if (episode != null) BrinkBookmarkEpisodeContext(episode, detailsModifier, time = time)
                    else Column(detailsModifier) {
                        Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                            style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(stringResource(R.string.brink_label_saved_at, time), style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant)
                    }
                }
                val actions: @Composable (Modifier) -> Unit = { actionsModifier ->
                    BrinkIconActionGroup(
                        listOfNotNull(
                            if (episode != null) BrinkIconAction(Icons.Default.PlayArrow,
                                stringResource(R.string.brink_episode_play_from, time), playbackAvailable) {
                                feedback(BrinkHaptic.Press)
                                onPlay(position)
                            } else null,
                            BrinkIconAction(Icons.Default.MoreVert, stringResource(R.string.brink_ui_more_actions_f8d46c),
                                optionsEnabled) { feedback(BrinkHaptic.Press); menu = true },
                        ),
                        modifier = actionsModifier,
                        lastMenu = bookmarkMenu,
                    )
                }
                if (stackEpisodeActions) {
                    Column(Modifier.fillMaxWidth()) {
                        episodeDetails(Modifier.fillMaxWidth())
                        actions(Modifier.align(Alignment.End))
                    }
                } else Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                    episodeDetails(Modifier.weight(1f))
                    actions(Modifier)
                }
            } else if (episode == null) {
                Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                    Modifier.padding(horizontal = BrinkSpacing.small), style = MaterialTheme.typography.titleMediumEmphasized)
            }
            if (bookmark.note.isNotBlank()) {
                Text(bookmark.note, Modifier.padding(horizontal = BrinkSpacing.small), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (showEpisode && bookmark.excerpt.isNotBlank()) {
                Text("“${bookmark.excerpt}”", Modifier.padding(horizontal = BrinkSpacing.small),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            } else if (bookmark.excerpt.isNotBlank()) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainerHigh, contentColor = colors.onSurfaceVariant) {
                    Text("“${bookmark.excerpt}”", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!showEpisode) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (episode != null) {
                    FilledTonalButton(
                        onClick = { feedback(BrinkHaptic.Press); onPlay(position) },
                        enabled = playbackAvailable,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                            pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.brink_episode_play_from, time))
                    }
                } else {
                    Text(stringResource(R.string.brink_label_saved_at, time),
                        Modifier.weight(1f).padding(horizontal = BrinkSpacing.small), style = MaterialTheme.typography.labelLarge)
                }
                Box {
                    FilledTonalIconButton(
                        onClick = { feedback(BrinkHaptic.Press); menu = true },
                        enabled = optionsEnabled,
                        modifier = Modifier.size(48.dp),
                        shapes = if (episode == null) IconButtonDefaults.shapes() else IconButtonDefaults.shapes(
                            shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                            pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                    ) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.brink_ui_more_actions_f8d46c))
                    }
                    bookmarkMenu()
                }
            }
        }
    }
}

@Composable
internal fun BrinkBookmarkNoteDialog(bookmark: Bookmark, title: String?, writable: Boolean,
    onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var note by rememberSaveable(bookmark.episodeId, bookmark.positionMs) { mutableStateOf(bookmark.note) }
    var excerpt by rememberSaveable(bookmark.episodeId, bookmark.positionMs) { mutableStateOf(bookmark.excerpt) }
    val time = timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))
    val feedback = LocalBrinkFeedback.current
    BrinkDialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 440.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(BrinkSpacing.gutter),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                    Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2),
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
                    if (!title.isNullOrBlank()) {
                        Text(title, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text(stringResource(R.string.brink_label_saved_at, time), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(note, { note = it.take(20_000) }, Modifier.fillMaxWidth(), enabled = writable,
                    label = { Text(stringResource(R.string.brink_ui_what_stood_out_5803f2)) }, minLines = 2, maxLines = 5,
                    shape = MaterialTheme.shapes.large)
                OutlinedTextField(excerpt, { excerpt = it.take(20_000) }, Modifier.fillMaxWidth(), enabled = writable,
                    label = { Text(stringResource(R.string.brink_ui_transcript_excerpt_2eeff6)) }, maxLines = 5,
                    shape = MaterialTheme.shapes.large)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
                    Button(onClick = { feedback(BrinkHaptic.Confirm); onSave(note, excerpt) },
                        shapes = ButtonDefaults.shapes(), enabled = writable) {
                        Text(stringResource(R.string.brink_ui_save_1509f5))
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkBookmarkDeleteDialog(bookmark: Bookmark, writable: Boolean, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val time = timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))
    BrinkAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.brink_label_delete, stringResource(R.string.brink_ui_saved_moment_e55f78))) },
        text = { Text(stringResource(R.string.brink_label_saved_at, time)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
        confirmButton = {
            TextButton(enabled = writable, onClick = { feedback(BrinkHaptic.Confirm); onDelete() }) {
                Text(stringResource(R.string.brink_ui_delete_e2d0a5))
            }
        },
    )
}
