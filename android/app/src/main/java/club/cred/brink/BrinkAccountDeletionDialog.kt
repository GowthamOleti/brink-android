@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * Confirms Delete account for the accounts signed in on this phone. With both signed in, each is a checkbox and the
 * Apple account (shared with Brink on iPhone) starts unchecked; a single account is shown without one.
 */
@Composable
internal fun BrinkAccountDeletionDialog(googleEmail: String?, appleSignedIn: Boolean, busy: Boolean,
    onDismiss: () -> Unit, onDelete: (google: Boolean, apple: Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val (googleDefault, appleDefault) = BrinkAccountDeletionPolicy.preselected(googleEmail != null, appleSignedIn)
    var google by rememberSaveable { mutableStateOf(googleDefault) }
    var apple by rememberSaveable { mutableStateOf(appleDefault) }
    val choose = googleEmail != null && appleSignedIn
    val deleteGoogle = google && googleEmail != null
    val deleteApple = apple && appleSignedIn
    BrinkAlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.brink_account_delete_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Text(stringResource(R.string.brink_account_delete_body))
                if (googleEmail != null) BrinkAccountChoice(stringResource(R.string.brink_account_delete_google, googleEmail), null,
                    deleteGoogle, choose) { google = it }
                if (appleSignedIn) BrinkAccountChoice(stringResource(R.string.brink_account_delete_apple),
                    stringResource(R.string.brink_account_delete_apple_detail), deleteApple, choose) { apple = it }
                Text(stringResource(R.string.brink_account_delete_kept), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(enabled = BrinkAccountDeletionPolicy.canConfirm(deleteGoogle, deleteApple, busy),
                shapes = ButtonDefaults.shapes(),
                onClick = { feedback(BrinkHaptic.Confirm); onDelete(deleteGoogle, deleteApple) }) {
                Text(stringResource(R.string.brink_account_delete))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkAccountChoice(label: String, detail: String?, checked: Boolean, selectable: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (selectable) Modifier.heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
        else Modifier), verticalAlignment = Alignment.CenterVertically) {
        if (selectable) Checkbox(checked, onCheckedChange = null)
        Column(Modifier.weight(1f).padding(start = if (selectable) BrinkSpacing.space100 else 0.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
