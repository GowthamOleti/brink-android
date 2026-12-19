@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Native sheet owns drag/back dismissal; selections finish the hide animation before removal. */
@Composable
internal fun BrinkBottomSheet(title: String, onDismiss: () -> Unit,
    headerIcon: ImageVector? = null,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit) {
    BrinkPlaybackModalSheet(title, onDismiss, headerIcon = headerIcon) { dismiss ->
        item { Column(Modifier.fillMaxWidth()) { content(dismiss) } }
    }
}

/** Navigation takes the leading slot on detail pages. Give long titles priority over decoration. */
@Composable
internal fun BrinkSheetHeader(title: String, onClose: () -> Unit, subtitle: String? = null,
    headerIcon: ImageVector? = null, onBack: (() -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    val window = brinkWindowSizeDp()
    val compact = window.height < 480 || window.width < 360 || LocalDensity.current.fontScale >= 1.3f
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 56.dp else 72.dp)
        .padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        if (onBack != null) {
            FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); onBack() }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
            }
        } else if (headerIcon != null && !compact) {
            BrinkMorphingBadge(MaterialShapes.Circle, MaterialShapes.Cookie6Sided, colors.inverseSurface, size = 48.dp) {
                Icon(headerIcon, null, Modifier.size(24.dp), tint = colors.inverseOnSurface)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            Text(title, style = if (compact) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant)
        }
        FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); onClose() }, shapes = IconButtonDefaults.shapes()) {
            Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_close_938641, title))
        }
    }
}

/** A centered platform sheet can cross a separating hinge. Use the single-pane page host there.
 * [contentWindowInsets] pads the platform sheet's content; an edge-to-edge list passes only the top and pads its own end. */
@Composable
internal fun BrinkSheet(onDismiss: () -> Unit, tonalElevation: Dp = BrinkElevation.level1, closeOnFold: Boolean = false,
    allowPartialExpansion: Boolean = false,
    canHide: () -> Boolean = { true },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit) {
    val color = MaterialTheme.colorScheme.surfaceContainerLow
    if (LocalBrinkFoldingFeature.current != null) {
        BrinkFullScreen(onDismiss = onDismiss) { dismiss ->
            Surface(Modifier.fillMaxSize(), color = color) {
                Column(Modifier.fillMaxSize().padding(top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current)) {
                    if (closeOnFold) IconButton(onClick = dismiss, modifier = Modifier.align(Alignment.End).padding(end = BrinkSpacing.space200), shapes = IconButtonDefaults.shapes()) {
                        Icon(BrinkSymbols.Close, stringResource(R.string.brink_adaptive_close_sheet))
                    }
                    content(dismiss)
                }
            }
        }
    } else {
        val allowHide by rememberUpdatedState(canHide)
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = !allowPartialExpansion,
            confirmValueChange = { it != SheetValue.Hidden || allowHide() })
        // Read here: the sheet's own window has no backdrop source, but the policy is the app's.
        val blurBehind = brinkWindowBlurBehindRadius()
        val scope = rememberCoroutineScope()
        var closing by remember { mutableStateOf(false) }
        val dismiss: () -> Unit = {
            if (!closing) {
                closing = true
                scope.launch { sheetState.hide(); onDismiss() }
            }
        }
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = color, tonalElevation = tonalElevation,
            shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp), bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
            dragHandle = {
                if (brinkWindowSizeDp().height >= 480 || !WindowInsets.isImeVisible) {
                    BottomSheetDefaults.DragHandle()
                }
            },
            contentWindowInsets = contentWindowInsets) {
            BrinkModalWindowBlurBehind(blurBehind)
            content(dismiss)
        }
    }
}

/** Single-choice rows stay lazy, including when search changes the first and last corners. */
@Composable
internal fun BrinkSheetChoice(label: String, selected: Boolean, index: Int, count: Int,
    detail: String? = null, onClick: () -> Unit) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index, count),
        selected = selected, onClick = onClick,
        content = { Text(label, style = if (selected) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.bodyLarge) },
        supportingContent = detail?.let { { Text(it) } },
        trailingContent = { RadioButton(selected, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
internal fun BrinkSheetPrimaryButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

@Composable
internal fun BrinkSheetOrderButtons(label: String, index: Int, lastIndex: Int, enabled: Boolean,
    extra: BrinkIconAction? = null, move: (Int) -> Unit) {
    BrinkIconActionGroup(listOfNotNull(
        BrinkIconAction(BrinkSymbols.KeyboardArrowUp, stringResource(R.string.brink_player_move_earlier, label),
            enabled && index > 0) { move(-1) },
        BrinkIconAction(BrinkSymbols.KeyboardArrowDown, stringResource(R.string.brink_player_move_later, label),
            enabled && index < lastIndex) { move(1) },
        extra,
    ))
}
