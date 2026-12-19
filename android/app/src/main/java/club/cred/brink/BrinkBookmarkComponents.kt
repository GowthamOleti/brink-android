@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
internal fun BrinkBookmarkEpisodeContext(episode: Episode, modifier: Modifier = Modifier, time: String? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        val decodeSize = with(LocalDensity.current) { 44.dp.roundToPx().coerceIn(1, 176) }
        Cover(episode.artwork, size = 44.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
            decodeSizePx = decodeSize, showPlaceholder = true, cornerRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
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
                Icon(BrinkSymbols.Sort, stringResource(R.string.brink_label_sort), Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(brinkUiLabel(sort.label))
                Icon(BrinkSymbols.ArrowDropDown, null, Modifier.size(ButtonDefaults.IconSize))
            }
            if (expanded) BrinkMoreMenu(true, onDismissRequest = { expanded = false }) {
                BrinkBookmarkSort.withinEpisode.forEachIndexed { index, option ->
                    BrinkMenuChoice(index, BrinkBookmarkSort.withinEpisode.size, option == sort,
                        text = { Text(brinkUiLabel(option.label)) },
                        onClick = {
                            expanded = false
                            if (option != sort) {
                                feedback(BrinkHaptic.Selection)
                                onSort(option)
                            }
                        },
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
    playlistEntry: @Composable (() -> Unit) -> BrinkMenuEntry,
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
        BrinkMoreMenu(menu, onDismissRequest = { menu = false }) {
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_bookmark_note_cefaf2)) },
                leadingIcon = { Icon(BrinkSymbols.EditNote, null) }, enabled = writable,
                onClick = { menu = false; onEdit() })
            if (shareAvailable) {
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
                    leadingIcon = { Icon(BrinkSymbols.Share, null) }, enabled = writable,
                    onClick = { menu = false; feedback(BrinkHaptic.Press); onShare() })
            }
            BrinkBookmarkPlaylistItem(playlistEntry { menu = false })
            if (onOpenEpisode != null) {
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_episode_details_8476bd)) },
                    leadingIcon = { Icon(BrinkSymbols.Notes, null) },
                    onClick = { menu = false; onOpenEpisode() })
            }
            if (onOpenShow != null) {
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) },
                    leadingIcon = { Icon(BrinkSymbols.Podcasts, null) },
                    onClick = { menu = false; onOpenShow() })
            }
            HorizontalDivider()
            BrinkMoreItem(
                text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                leadingIcon = { Icon(BrinkSymbols.DeleteOutline, null) }, enabled = writable,
                onClick = { menu = false; onDelete() },
            )
        }
    }
    Surface(modifier.fillMaxWidth(), shape = if (showEpisode) MaterialTheme.shapes.large else MaterialTheme.shapes.extraLarge,
        color = if (showEpisode) colors.surfaceContainerLow else colors.surfaceContainer) {
        Column(Modifier.padding(BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(if (showEpisode) BrinkSpacing.space50 else BrinkSpacing.space100)) {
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
                            if (episode != null) BrinkIconAction(BrinkSymbols.PlayArrow,
                                stringResource(R.string.brink_episode_play_from, time), playbackAvailable) {
                                feedback(BrinkHaptic.Press)
                                onPlay(position)
                            } else null,
                            BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_ui_more_actions_f8d46c),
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
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    episodeDetails(Modifier.weight(1f))
                    actions(Modifier)
                }
            } else if (episode == null) {
                Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe),
                    Modifier.padding(horizontal = BrinkSpacing.space50), style = MaterialTheme.typography.titleMediumEmphasized)
            }
            if (bookmark.title.isNotBlank()) {
                Text(bookmark.title, Modifier.padding(horizontal = BrinkSpacing.space50),
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (bookmark.note.isNotBlank()) {
                Text(bookmark.note, Modifier.padding(horizontal = BrinkSpacing.space50), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (showEpisode && bookmark.excerpt.isNotBlank()) {
                Text("“${bookmark.excerpt}”", Modifier.padding(horizontal = BrinkSpacing.space50),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            } else if (bookmark.excerpt.isNotBlank()) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainerHigh, contentColor = colors.onSurfaceVariant) {
                    Text("“${bookmark.excerpt}”", Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!showEpisode) BrinkConnectedRow(2, weight = { if (it == 0) 1f else 0f }) { index, segment ->
                if (index == 0 && episode != null) {
                    FilledTonalButton(
                        onClick = { feedback(BrinkHaptic.Press); onPlay(position) },
                        enabled = playbackAvailable,
                        modifier = segment.modifier.heightIn(min = 48.dp),
                        interactionSource = segment.source, shapes = segment.buttonShapes,
                    ) {
                        Icon(BrinkSymbols.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.brink_episode_play_from, time))
                    }
                } else if (index == 0) {
                    Text(stringResource(R.string.brink_label_saved_at, time),
                        segment.modifier.padding(horizontal = BrinkSpacing.space50), style = MaterialTheme.typography.labelLarge)
                } else Box(segment.modifier.width(56.dp)) {
                    FilledTonalIconButton(
                        onClick = { feedback(BrinkHaptic.Press); menu = true },
                        enabled = optionsEnabled,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        interactionSource = segment.source,
                        shapes = if (episode == null) IconButtonDefaults.shapes() else segment.iconShapes,
                    ) {
                        Icon(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_ui_more_actions_f8d46c))
                    }
                    bookmarkMenu()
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
        // "Delete %1$s?" with the list heading read "Delete Saved moment?".
        title = { Text(stringResource(R.string.brink_bookmark_delete_title)) },
        text = { Text(stringResource(R.string.brink_label_saved_at, time)) },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
        confirmButton = {
            TextButton(enabled = writable, onClick = { feedback(BrinkHaptic.Confirm); onDelete() }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_delete_e2d0a5))
            }
        },
    )
}


@Composable
internal fun BrinkBookmarkPlaylistItem(entry: BrinkMenuEntry) {
    BrinkMoreItem(text = { Text(entry.label) }, enabled = entry.enabled, onClick = entry.onClick,
        leadingIcon = { Icon(entry.icon ?: BrinkSymbols.PlaylistAdd, null) })
}
