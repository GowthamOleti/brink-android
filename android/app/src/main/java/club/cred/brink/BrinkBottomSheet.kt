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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Native sheet owns drag/back dismissal; selections finish the hide animation before removal. */
@Composable
internal fun BrinkBottomSheet(title: String, onDismiss: () -> Unit,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit) {
    BrinkSheet(onDismiss, closeOnFold = true) { dismiss ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.gutter)) {
            Text(title, style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(bottom = BrinkSpacing.large))
            content(dismiss)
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
                    if (closeOnFold) IconButton(onClick = dismiss, modifier = Modifier.align(Alignment.End).padding(end = BrinkSpacing.large), shapes = IconButtonDefaults.shapes()) {
                        Icon(BrinkSymbols.Close, stringResource(R.string.brink_adaptive_close_sheet))
                    }
                    content(dismiss)
                }
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = !allowPartialExpansion)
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
            content(dismiss)
        }
    }
}
