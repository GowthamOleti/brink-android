@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import android.graphics.Rect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** The bottom edge of the Up Next sheet title in window coordinates. */
internal val LocalBrinkGroupedMenuTitleBottom = staticCompositionLocalOf<Int?> { null }

internal fun brinkGroupedMenuTop(preferred: Int, titleBottom: Int, windowHeight: Int, menuHeight: Int, bottomInset: Int): Int {
    val latest = (windowHeight - bottomInset - menuHeight).coerceAtLeast(0)
    return preferred.coerceIn(titleBottom.coerceIn(0, latest), latest)
}

private class BrinkBelowTitleMenuPosition(
    private val original: DropdownMenuPopupPositionProvider,
    private val titleBottom: Int,
    private val bottomInset: Int,
) : DropdownMenuPopupPositionProvider by original {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val preferred = original.calculatePosition(anchorBounds, windowSize, layoutDirection, popupContentSize)
        val y = brinkGroupedMenuTop(preferred.y, titleBottom, windowSize.height, popupContentSize.height, bottomInset)
        return IntOffset(preferred.x, y)
    }
}

/** One row of a [BrinkGroupedMenu]. [content] replaces the plain [label] when a row needs a second line. */
internal class BrinkMenuEntry(
    val label: String,
    val enabled: Boolean = true,
    val content: (@Composable () -> Unit)? = null,
    val onClick: () -> Unit,
)

/**
 * An M3E menu: related actions sit in separate rounded groups, with the connected leading, middle and trailing item
 * shapes inside each group, so a long menu reads as a few short ones. Empty groups are dropped, and [header] (an
 * extra caller-supplied block) becomes its own group at the top.
 */
@Composable
internal fun BrinkGroupedMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    groups: List<List<BrinkMenuEntry>>,
    header: (@Composable () -> Unit)? = null,
) {
    val shown = groups.filter { it.isNotEmpty() }
    val count = shown.size + if (header != null) 1 else 0
    val titleBottom = LocalBrinkGroupedMenuTitleBottom.current
    val defaultPosition = MenuDefaults.rememberDropdownMenuPopupPositionProvider(MenuAnchorPosition.Below)
    val density = LocalDensity.current
    val shadowPadding = if (titleBottom == null) 0.dp else BrinkSpacing.space100
    val groupSpacing = if (titleBottom == null) MenuDefaults.GroupSpacing else maxOf(MenuDefaults.GroupSpacing, shadowPadding)
    val edgeMargin = with(density) { shadowPadding.roundToPx() }
    val position = remember(defaultPosition, titleBottom, edgeMargin) {
        if (titleBottom == null) defaultPosition else BrinkBelowTitleMenuPosition(defaultPosition, titleBottom, edgeMargin)
    }
    val maxHeight = if (titleBottom == null) 480.dp else {
        // Android positions a popup within the parent window’s visible display frame, which already excludes system bars.
        val frame = Rect().also(LocalView.current::getWindowVisibleDisplayFrame)
        val available = with(density) { (frame.height() - titleBottom).toDp() - BrinkSpacing.space200 }
        minOf(480.dp, available.coerceAtLeast(0.dp))
    }
    DropdownMenuPopup(expanded && count > 0, onDismissRequest, popupPositionProvider = position) {
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(shadowPadding)) {
            if (header != null) {
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, count)) { header() }
                if (shown.isNotEmpty()) Spacer(Modifier.height(groupSpacing))
            }
            val offset = if (header != null) 1 else 0
            shown.forEachIndexed { groupIndex, entries ->
                if (groupIndex > 0) Spacer(Modifier.height(groupSpacing))
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(groupIndex + offset, count)) {
                    entries.forEachIndexed { index, entry ->
                        DropdownMenuItem(
                            text = { entry.content?.invoke() ?: Text(entry.label) },
                            shape = when {
                                entries.size == 1 -> MenuDefaults.standaloneItemShape
                                index == 0 -> MenuDefaults.leadingItemShape
                                index == entries.lastIndex -> MenuDefaults.trailingItemShape
                                else -> MenuDefaults.middleItemShape
                            },
                            enabled = entry.enabled,
                            onClick = entry.onClick,
                        )
                    }
                }
            }
        }
    }
}
