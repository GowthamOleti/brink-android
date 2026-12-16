@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Adapted from Automattic/pocket-casts-android, revision
 * 154161cf16c31208406043d6fcf6c0188cb13bc8 (Pocket Casts contributors):
 * modules/services/compose/.../components/PodcastItem.kt
 * modules/services/compose/.../episode/EpisodeRow.kt
 * modules/services/compose/.../podcast/PodcastSelectGrid.kt
 * modules/features/player/.../view/nowplaying/PlayerControls.kt
 * modules/features/player/.../view/MiniPlayer.kt
 * modules/features/podcasts/.../view/podcast/PodcastHeader.kt
 *
 * Brink adaptations: slot-based APIs, Material 3, Android system icons,
 * accessible explicit actions, Material 3 Expressive play/pause shape morph,
 * no Pocket Casts models/services/assets.
 * Modifications copyright (c) 2026 Gowtham Oleti.
 * Exact modified source is bundled in assets/licenses/pocketcasts/sources.
 */
package club.cred.brink.thirdparty

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import club.cred.brink.BrinkSymbols
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import club.cred.brink.BrinkBottomSheet
import club.cred.brink.BrinkChromeHeight
import club.cred.brink.BrinkChromeInset
import club.cred.brink.BrinkSpacing
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import club.cred.brink.BrinkChangingText
import club.cred.brink.BrinkPlaybackGlyph
import club.cred.brink.BrinkControlLoadingIndicator
import club.cred.brink.R
import club.cred.brink.rememberBrinkConnectedPlayPauseShape
import club.cred.brink.brinkFrostedSurface
import club.cred.brink.brinkFloatingContainerColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Adapted from PodcastItem: 56dp artwork, weighted title/author, inset divider. */
@Composable
internal fun PocketPodcastRow(title: String, author: String, artwork: @Composable () -> Unit, onClick: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150)) {
            Box(Modifier.size(56.dp)) { artwork() }
            Column(Modifier.padding(start = BrinkSpacing.space150, end = BrinkSpacing.space200).weight(1f)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMediumEmphasized)
                Text(author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = BrinkSpacing.space50))
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(Modifier.padding(start = 84.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .28f))
    }
}

/** Adapted from EpisodeRow and its header/title/status composition. */
@Composable
internal fun PocketEpisodeRow(title: String, header: String, status: String,
    artwork: @Composable () -> Unit, trailing: @Composable () -> Unit,
    onClick: () -> Unit, active: Boolean = false, inQueue: Boolean = false,
    downloaded: Boolean = false, completed: Boolean = false, enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null, selected: Boolean = false, statusLines: Int = 1,
    footer: (@Composable () -> Unit)? = null, showDivider: Boolean = true) {
    val largeType = LocalDensity.current.fontScale >= 1.4f
    Column(Modifier.fillMaxWidth()
        .background(when {
            selected -> MaterialTheme.colorScheme.secondaryContainer
            active -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = .35f)
            else -> Color.Transparent
        })) {
        ListItem(onClick = onClick, enabled = enabled, onLongClick = onLongClick,
            onLongClickLabel = if (onLongClick != null) stringResource(R.string.brink_ui_select_episode_1060cc) else null,
            content = { Text(title, style = MaterialTheme.typography.titleMedium,
                maxLines = if (largeType) 4 else 2, overflow = TextOverflow.Ellipsis) },
            overlineContent = if (header.isBlank()) null else { { Text(header, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            supportingContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    if (inQueue) Icon(BrinkSymbols.UpNext, stringResource(R.string.brink_ui_in_up_next_102205), Modifier.size(16.dp))
                    if (downloaded) Icon(Icons.Default.Check, stringResource(R.string.brink_ui_downloaded_c61970), Modifier.size(16.dp))
                    if (completed) Icon(Icons.Default.CheckCircle, stringResource(R.string.brink_ui_played_900b1e), Modifier.size(16.dp))
                    Text(status, maxLines = if (largeType) statusLines + 1 else statusLines, overflow = TextOverflow.Ellipsis)
                }
            },
            leadingContent = { Box(Modifier.size(56.dp)) { artwork() } },
            trailingContent = trailing,
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent,
                contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                overlineContentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                supportingContentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant),
        )
        if (footer != null) footer()
        else if (showDivider) HorizontalDivider(Modifier.padding(start = 88.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .28f))
    }
}

/** Adapted from PodcastSelectGrid; header spans the grid instead of a selection footer. */
@Composable
internal fun <T> PocketPodcastGrid(podcasts: List<T>, key: (T) -> Any,
    header: @Composable () -> Unit,
    contentPadding: PaddingValues = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space300),
    minCellSize: androidx.compose.ui.unit.Dp = 96.dp,
    footer: (@Composable () -> Unit)? = null,
    item: @Composable (T) -> Unit) {
    LazyVerticalGrid(columns = GridCells.Adaptive(minSize = minCellSize),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
        modifier = Modifier.fillMaxSize()) {
        item(span = { GridItemSpan(maxLineSpan) }) { header() }
        items(items = podcasts, key = key) { podcast -> item(podcast) }
        if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) { footer() }
    }
}

/** Adapted from PlayerControls.Content: large circular transport flanked by skip buttons. */
@Composable
internal fun PocketPlayerControls(playing: Boolean, buffering: Boolean, enabled: Boolean,
    onPlayPause: () -> Unit, onSkipBack: () -> Unit, onSkipForward: () -> Unit,
    leadingAction: (@Composable () -> Unit)? = null, trailingAction: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
        leadingAction?.invoke()
        IconButton(onClick = onSkipBack, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Replay30, stringResource(R.string.brink_strip_skip_back, 30), Modifier.size(34.dp))
        }
        FilledIconButton(onClick = onPlayPause, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(80.dp)) {
            if (buffering) CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
            else Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                stringResource(if (playing) R.string.brink_ui_pause_858e4b else R.string.brink_ui_play_436e61), Modifier.size(42.dp))
        }
        IconButton(onClick = onSkipForward, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Forward30, stringResource(R.string.brink_strip_skip_forward, 30), Modifier.size(34.dp))
        }
        trailingAction?.invoke()
    }
}

/** Compose adaptation of MiniPlayer's artwork, transport and Up Next action. */
@Composable
internal fun PocketMiniPlayer(title: String, subtitle: String, playing: Boolean, buffering: Boolean,
    queueCount: Int, artwork: @Composable () -> Unit,
    modifier: Modifier = Modifier, compact: Boolean = false, collapse: () -> Float = { 0f }, inset: Boolean = true, enabled: Boolean = true,
    skipForwardSeconds: Int = 30,
    onOpen: () -> Unit, onPlayPause: () -> Unit, onSkipForward: () -> Unit, onQueue: () -> Unit,
    onLongPress: (() -> Unit)? = null, zoomAnchor: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh
    val moreActions = stringResource(R.string.brink_strip_more_actions)
    // iPhone 12-12: one clear stop that names what's playing, says what a tap does and offers Close directly.
    val nowPlaying = stringResource(R.string.brink_p12_now_playing_label, title, subtitle)
    val openLabel = stringResource(R.string.brink_p12_open_full_player)
    val endLabel = stringResource(R.string.brink_ui_end_playback_021b5d)
    HorizontalFloatingToolbar(expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = brinkFloatingContainerColor(tint), toolbarContentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(BrinkSpacing.space0), expandedShadowElevation = 0.dp,
        modifier = modifier.fillMaxWidth().then(if (inset) Modifier.padding(horizontal = BrinkChromeInset, vertical = BrinkSpacing.space50) else Modifier)
            .height(BrinkChromeHeight)
            .then(zoomAnchor)
            .shadow(6.dp, FloatingToolbarDefaults.ContainerShape, clip = false)
            .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, tint)
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onOpen, onClickLabel = openLabel,
                onLongClick = onLongPress, onLongClickLabel = if (onLongPress != null) moreActions else null)
            .semantics {
                contentDescription = nowPlaying
                if (onClose != null && enabled) customActions = listOf(CustomAccessibilityAction(endLabel) { onClose(); true })
            }) {
        Row(Modifier.fillMaxWidth().height(BrinkChromeHeight).padding(horizontal = BrinkSpacing.space125),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).graphicsLayer {
                val scale = 1f - collapse() * (14f / 44f)
                scaleX = scale
                scaleY = scale
            }) { artwork() }
            Column(Modifier.weight(1f).padding(horizontal = BrinkSpacing.space100)) {
                BrinkChangingText(title, MaterialTheme.typography.labelLarge)
                if (!compact) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.layout { measurable, constraints ->
                        val line = measurable.measure(constraints)
                        layout(line.width, (line.height * (1f - collapse())).roundToInt()) {
                            line.placeRelativeWithLayer(0, 0) { alpha = (1f - 2f * collapse()).coerceAtLeast(0f) }
                        }
                    })
            }
            PocketMiniTransportGroup(playing, buffering, queueCount, compact, enabled,
                onPlayPause, onSkipForward, onQueue, skipForwardSeconds, collapse)
        }
    }
}

/** Connected native group for both mini placements. Android retains 48dp touch targets;
 * the compact placement deliberately omits Up Next, matching the inline iOS accessory. */
@Composable
private fun PocketMiniTransportGroup(playing: Boolean, buffering: Boolean, queueCount: Int,
    compact: Boolean, enabled: Boolean, onPlayPause: () -> Unit, onSkipForward: () -> Unit, onQueue: () -> Unit,
    skipForwardSeconds: Int, collapse: () -> Float) {
    val count = if (compact) 2 else 3
    val sources = remember { List(3) { MutableInteractionSource() } }
    val queueLabel = stringResource(R.string.brink_ui_open_up_next_560237)
    val episodeCount = pluralStringResource(R.plurals.brink_queue_episodes, queueCount, queueCount)
    val loadingLabel = stringResource(R.string.brink_strip_loading)
    val labels = listOf(stringResource(if (playing) R.string.brink_ui_pause_858e4b else R.string.brink_ui_play_436e61),
        stringResource(R.string.brink_strip_skip_forward, skipForwardSeconds), "$queueLabel, $episodeCount")
    val callbacks = listOf(onPlayPause, onSkipForward, onQueue)
    // Keep each transport at its native width. Slide the queue action out through the end
    // of the group, then drop it from focus traversal when the motion has settled.
    val group = Modifier.clipToBounds().layout { measurable, constraints ->
        val full = 148.dp.roundToPx()
        val pair = 98.dp.roundToPx()
        val width = (full - (full - pair) * collapse()).roundToInt().coerceAtMost(constraints.maxWidth)
        val measured = if (compact) pair else full
        val buttons = measurable.measure(constraints.copy(minWidth = measured, maxWidth = measured))
        layout(width, buttons.height) { buttons.placeRelative(0, 0) }
    }
    ButtonGroup(modifier = group,
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it, enabled = enabled) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            customItem(buttonGroupContent = {
                val modifier = Modifier.weight(1f).fillMaxWidth().height(48.dp).animateWidth(sources[index], 4.dp)
                    .then(if (index == 2) Modifier.graphicsLayer { alpha = (1f - 2f * collapse()).coerceAtLeast(0f) } else Modifier)
                    .semantics {
                        contentDescription = labels[index]
                        if (index == 0 && buffering) stateDescription = loadingLabel
                    }
                val content: @Composable () -> Unit = {
                    when (index) {
                        0 -> if (buffering) BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onPrimary, size = 28.dp)
                            else BrinkPlaybackGlyph(playing)
                        1 -> if (skipForwardSeconds == 30) Icon(Icons.Default.Forward30, null)
                            else Text("${skipForwardSeconds}s", style = MaterialTheme.typography.labelMedium)
                        else -> BadgedBox(badge = { if (queueCount > 0) Badge { Text(queueCount.coerceAtMost(99).toString()) } }) {
                            Icon(BrinkSymbols.UpNext, null)
                        }
                    }
                }
                if (index == 0) {
                    val isPressed by sources[index].collectIsPressedAsState()
                    val playPauseShape = rememberBrinkConnectedPlayPauseShape(playing = playing, pressed = isPressed, height = 48.dp)
                    FilledIconButton(onClick = callbacks[index], enabled = enabled, modifier = modifier,
                        shapes = IconButtonDefaults.shapes(shape = playPauseShape, pressedShape = playPauseShape),
                        interactionSource = sources[index], content = content)
                }
                else if (index == 1) PocketMiniSkipButton(modifier, collapse, sources[index], enabled, onSkipForward, content)
                else FilledTonalIconButton(onClick = onQueue, enabled = enabled, modifier = modifier,
                    shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                    interactionSource = sources[index], content = content)
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(labels[index]) }, enabled = enabled,
                    onClick = { menu.dismiss(); callbacks[index]() })
            })
        }
    }
}

/** Use the transport's progress directly. An independent shape animation would lag on reversal. */
@Composable
private fun PocketMiniSkipButton(modifier: Modifier, collapse: () -> Float, source: MutableInteractionSource,
    enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val end = androidx.compose.ui.unit.lerp(8.dp, 24.dp, collapse())
    FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = modifier,
        shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = end, bottomEnd = end),
        interactionSource = source, content = content)
}

/** Adapted from PodcastHeader, PodcastControls and PodcastDetails. */
@Composable
internal fun PocketShowHeader(title: String, author: String, category: String, description: String,
    artwork: @Composable (androidx.compose.ui.unit.Dp) -> Unit,
    actions: @Composable () -> Unit) {
    var showDescription by androidx.compose.runtime.remember(title, description) { androidx.compose.runtime.mutableStateOf(false) }
    if (showDescription) BrinkBottomSheet(title = title, onDismiss = { showDescription = false }, headerIcon = BrinkSymbols.Info) { _ ->
        Text(description, style = MaterialTheme.typography.bodyLarge)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val coverSize = minOf(maxWidth * .48f, 192.dp)
        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space300),
            horizontalAlignment = Alignment.CenterHorizontally) {
            artwork(coverSize)
            Spacer(Modifier.height(BrinkSpacing.space300))
            Text("$author · $category", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(BrinkSpacing.space100))
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(BrinkSpacing.space200))
            actions()
            if (description.isNotBlank()) {
                Spacer(Modifier.height(BrinkSpacing.space200))
                Text(description, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.brink_ui_read_full_description_f1a188)) { showDescription = true })
            }
        }
    }
}
