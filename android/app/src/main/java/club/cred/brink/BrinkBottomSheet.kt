@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch

/** Native sheet owns drag/back dismissal; selections finish the hide animation before removal. */
@Composable
internal fun BrinkBottomSheet(title: String, onDismiss: () -> Unit,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = { scope.launch { state.hide(); onDismiss() } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = BrinkElevation.level1) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = BrinkSpacing.gutter).padding(bottom = BrinkSpacing.gutter)) {
            Text(title, style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(bottom = BrinkSpacing.large))
            content(dismiss)
        }
    }
}
