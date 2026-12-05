@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    DropdownMenuPopup(expanded && count > 0, onDismissRequest) {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            if (header != null) {
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, count)) { header() }
                if (shown.isNotEmpty()) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            }
            val offset = if (header != null) 1 else 0
            shown.forEachIndexed { groupIndex, entries ->
                if (groupIndex > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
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
