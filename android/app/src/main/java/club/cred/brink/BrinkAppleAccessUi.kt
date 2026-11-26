package club.cred.brink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
internal fun BrinkAppleAccessControls(modifier: Modifier = Modifier, enabled: Boolean = true) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val state by apple.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { apple.refresh() }
    val status = state.message ?: when {
        state.waitingForBrowser -> R.string.brink_apple_sign_in_waiting
        state.active == true -> R.string.brink_apple_access_active
        state.active == false -> R.string.brink_apple_access_no_purchase
        state.busy -> R.string.brink_apple_access_checking
        else -> R.string.brink_apple_access_detail
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
        Text(stringResource(R.string.brink_apple_access_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(status), style = MaterialTheme.typography.bodyMedium,
            color = if (state.message == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Button(
            onClick = {
                if (state.signedIn || state.waitingForBrowser) apple.refresh() else apple.signIn(context::openBrinkAppleSignIn)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled && !state.busy,
        ) {
            Text(stringResource(if (state.signedIn || state.waitingForBrowser) R.string.brink_apple_access_check else R.string.brink_apple_sign_in))
        }
        if (state.waitingForBrowser) {
            TextButton(onClick = { apple.cancelSignIn() }, enabled = !state.busy) {
                Text(stringResource(R.string.brink_ui_cancel_19766e))
            }
        } else if (state.signedIn) {
            TextButton(onClick = { apple.signOut() }, enabled = enabled && !state.busy) {
                Text(stringResource(R.string.brink_apple_access_sign_out))
            }
        }
    }
}
