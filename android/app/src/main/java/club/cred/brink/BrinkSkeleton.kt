@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A loading section is one accessibility node. The shapes inside are decorative. */
internal fun Modifier.brinkLoadingSemantics(): Modifier = clearAndSetSemantics {
    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
}

@Composable
internal fun BrinkSkeletonBlock(modifier: Modifier, shape: Shape = CircleShape, artwork: Boolean = false) {
    val ink = if (MaterialTheme.colorScheme.onSurface.luminance() > .5f) Color.White else Color.Black
    Spacer(modifier.background(ink.copy(alpha = if (artwork) .14f else .10f), shape))
}

@Composable
internal fun BrinkSkeletonLine(fraction: Float, height: Dp = 12.dp) {
    // Scale the line box with the loaded typography and center the shorter ink shape within it.
    val density = LocalDensity.current
    val barHeight = with(density) { height.value.sp.toDp() }
    val lineHeight = with(density) { (height.value + 6f).sp.toDp() }
    Box(Modifier.fillMaxWidth(fraction).height(lineHeight), contentAlignment = Alignment.CenterStart) {
        BrinkSkeletonBlock(Modifier.fillMaxWidth().height(barHeight))
    }
}

/** Bounded to a handful of rows, with no painters, animation clocks or per-row loading semantics. */
@Composable
internal fun BrinkRowSkeletons(
    modifier: Modifier = Modifier,
    count: Int = 4,
    artworkSize: Dp = 56.dp,
    rowHeight: Dp = 72.dp,
    episode: Boolean = false,
    card: Boolean = false,
    trailing: Boolean = episode,
    horizontal: Dp = BrinkSpacing.space200,
) {
    Column(modifier.fillMaxWidth().brinkLoadingSemantics()) {
        repeat(count) { index ->
            BrinkSkeletonRow(artworkSize, rowHeight, episode, card, trailing, horizontal, shortTitle = index % 3 == 1)
        }
    }
}

@Composable
internal fun BrinkSkeletonRow(
    artworkSize: Dp = 56.dp,
    rowHeight: Dp = 72.dp,
    episode: Boolean = false,
    card: Boolean = false,
    trailing: Boolean = episode,
    horizontal: Dp = BrinkSpacing.space200,
    shortTitle: Boolean = false,
) {
    val row: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = rowHeight).padding(horizontal = horizontal, vertical = BrinkSpacing.space100),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
            if (artworkSize > 0.dp) {
                BrinkSkeletonBlock(Modifier.size(artworkSize), RoundedCornerShape(8.dp), artwork = true)
            }
            Column(Modifier.weight(1f)) {
                if (episode) BrinkSkeletonLine(.36f, 8.dp)
                BrinkSkeletonLine(if (shortTitle) .67f else .88f)
                BrinkSkeletonLine(if (shortTitle) .45f else .54f, 9.dp)
            }
            if (trailing) BrinkSkeletonBlock(Modifier.size(if (episode) 40.dp else 24.dp))
        }
    }
    // The card is a plain clipped box rather than a Surface: Surface adds a semantics node (a traversal group), and a
    // show page fills a fast fling with these placeholders, each one an empty node that accessibility services and
    // content capture walked, sorted and compared on every scrolled frame. It draws the same.
    if (card) {
        Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)
            .clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.surfaceContainerLow)) { row() }
    } else row()
}

@Composable
internal fun BrinkTextSkeleton(modifier: Modifier = Modifier, paragraphs: Int = 1) {
    Column(modifier.fillMaxWidth().brinkLoadingSemantics(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        repeat(paragraphs) {
            Column {
                BrinkSkeletonLine(.96f, 10.dp)
                BrinkSkeletonLine(.88f, 10.dp)
                BrinkSkeletonLine(.65f, 10.dp)
            }
        }
    }
}

@Composable
internal fun BrinkFeedSkeleton(compact: Boolean, count: Int = 2, horizontal: Dp = BrinkSpacing.space200) {
    val spacing = if (compact) BrinkSpacing.space100 else BrinkSpacing.space200
    Column(Modifier.fillMaxWidth().brinkLoadingSemantics().padding(horizontal = horizontal),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        repeat(count) { index ->
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = spacing),
                    verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkSkeletonBlock(Modifier.size(if (compact) 48.dp else 64.dp),
                            RoundedCornerShape(if (compact) 12.dp else 20.dp), artwork = true)
                        Column(Modifier.weight(1f)) {
                            BrinkSkeletonLine(.43f, 9.dp)
                            BrinkSkeletonLine(if (index == 0) .91f else .77f)
                            BrinkSkeletonLine(.63f, 10.dp)
                        }
                        BrinkSkeletonBlock(Modifier.size(40.dp))
                    }
                    if (!compact) Column {
                        BrinkSkeletonLine(.93f, 10.dp)
                        BrinkSkeletonLine(.72f, 10.dp)
                    }
                    if (compact) BrinkSkeletonBlock(Modifier.fillMaxWidth().height(48.dp))
                    else Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                        BrinkSkeletonBlock(Modifier.weight(1f).height(56.dp), ButtonGroupDefaults.connectedLeadingButtonShape)
                        BrinkSkeletonBlock(Modifier.size(56.dp), MaterialTheme.shapes.small)
                        BrinkSkeletonBlock(Modifier.size(56.dp), ButtonGroupDefaults.connectedTrailingButtonShape)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkStartupSkeleton(destination: String, usePageInsets: Boolean = true) {
    LazyColumn(Modifier.fillMaxSize(),
        contentPadding = if (usePageInsets) brinkPageContentPadding(top = BrinkSpacing.space200)
            else PaddingValues(vertical = BrinkSpacing.space300)) {
        when (destination) {
            "tab:2" -> {
                item {
                    Column(Modifier.fillMaxWidth().brinkLoadingSemantics().padding(horizontal = BrinkSpacing.space200),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                        BrinkSkeletonBlock(Modifier.fillMaxWidth().height(56.dp))
                        if (LocalDensity.current.fontScale >= 1.5f) {
                            BrinkRowSkeletons(horizontal = 0.dp)
                        } else BoxWithConstraints {
                            val cells = ((maxWidth + BrinkSpacing.space200) / (128.dp + BrinkSpacing.space200)).toInt().coerceIn(1, 6)
                            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                                repeat(2) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                                        repeat(cells) {
                                            BrinkSkeletonBlock(Modifier.weight(1f).aspectRatio(1f),
                                                MaterialTheme.shapes.large, artwork = true)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            "tab:3" -> {
                item {
                    BrinkSkeletonBlock(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200)
                        .padding(bottom = BrinkSpacing.space200).height(56.dp))
                }
                item { BrinkChartShelfSkeleton(ranked = true) }
            }
            "tab:0" -> item { BrinkFeedSkeleton(compact = false) }
            "backup" -> item { BrinkRowSkeletons(artworkSize = 0.dp, trailing = true) }
            else -> item { BrinkRowSkeletons(episode = true) }
        }
    }
}
