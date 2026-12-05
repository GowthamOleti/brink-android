@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit) {
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth()) {
            BrinkSheetHeader(title, dismiss)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = BrinkSpacing.space200).padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space300)) {
                content(dismiss)
            }
        }
    }
}

/**
 * The one sheet header: emphasized title (wrapping to two lines for long show names), optional supporting line,
 * and a tonal close button. Sheets that apply changes immediately close with it instead of a "Done" text button.
 */
@Composable
internal fun BrinkSheetHeader(title: String, onClose: () -> Unit, subtitle: String? = null) {
    val feedback = LocalBrinkFeedback.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = BrinkSpacing.space300, end = BrinkSpacing.space200),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = !allowPartialExpansion)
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
            contentWindowInsets = contentWindowInsets) {
            BrinkModalWindowBlurBehind(blurBehind)
            content(dismiss)
        }
    }
}
