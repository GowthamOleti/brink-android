package club.cred.brink

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

@Composable
internal fun BrinkAppleAccessControls(modifier: Modifier = Modifier, enabled: Boolean = true,
    showLibrary: Boolean = false, signInOnly: Boolean = false) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val state by apple.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmUnlink by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { apple.refresh(showLibrary) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The callback can finish just after the browser loses focus. Retry briefly only
    // while visible instead of requiring the user to know to tap Check.
    LaunchedEffect(lifecycle, state.waitingForBrowser, showLibrary) {
        if (state.waitingForBrowser) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            repeat(4) {
                delay(2_000)
                apple.refresh(showLibrary)
            }
        }
    }
    val status = if (showLibrary) when {
        state.waitingForBrowser -> R.string.brink_apple_sign_in_waiting
        state.busy -> R.string.brink_link_checking_apple
        state.signedIn -> R.string.brink_link_apple_signed_in
        else -> R.string.brink_link_sign_in_both
    } else if (signInOnly) when {
        state.waitingForBrowser -> R.string.brink_apple_sign_in_waiting
        state.signedIn -> R.string.brink_apple_signed_in
        state.message != null -> state.message
        state.busy -> R.string.brink_apple_checking_sign_in
        else -> null
    } else state.message ?: when {
        state.waitingForBrowser -> R.string.brink_apple_sign_in_waiting
        state.active == true -> R.string.brink_apple_access_active
        state.active == false -> R.string.brink_apple_access_no_purchase
        state.busy -> R.string.brink_apple_access_checking
        else -> R.string.brink_apple_access_detail
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
        if (!signInOnly) {
            Text(stringResource(if (showLibrary) R.string.brink_link_apple_account else R.string.brink_apple_access_title),
                style = MaterialTheme.typography.titleMedium)
        }
        status?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium,
                color = if (state.message == null || signInOnly && state.signedIn) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error)
        }
        if (!state.signedIn && !state.waitingForBrowser) {
            BrinkAppleSignInButton(enabled = enabled && !state.busy,
                onClick = { apple.signIn(context::openBrinkAppleSignIn) })
        } else if (!signInOnly || state.waitingForBrowser) {
            Button(onClick = { apple.refresh(showLibrary) }, modifier = Modifier.fillMaxWidth(),
                enabled = enabled && !state.busy) {
                Text(stringResource(when {
                    signInOnly -> R.string.brink_apple_check_sign_in
                    showLibrary -> R.string.brink_link_verify_apple
                    else -> R.string.brink_apple_access_check
                }))
            }
        }
        if (showLibrary) {
            Text(stringResource(state.libraryMessage ?: if (state.libraryLinkId == null)
                R.string.brink_link_sign_in_both else R.string.brink_link_open_iphone), style = MaterialTheme.typography.bodyMedium)
            if (!state.signedIn && state.message != null && !state.waitingForBrowser) {
                Text(stringResource(state.message!!), color = MaterialTheme.colorScheme.error)
            }
            if (state.libraryLinkId == null && state.signedIn) {
                TextButton(onClick = apple::linkLibrary, enabled = enabled && !state.busy) {
                    Text(stringResource(R.string.brink_link_accounts))
                }
            } else if (state.libraryLinkId != null) {
                TextButton(onClick = { confirmUnlink = true }, enabled = enabled && !state.busy) {
                    Text(stringResource(R.string.brink_link_disconnect))
                }
            }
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
    if (confirmUnlink) BrinkAlertDialog(
        onDismissRequest = { confirmUnlink = false },
        title = { Text(stringResource(R.string.brink_link_disconnect)) },
        text = { Text(stringResource(R.string.brink_link_disconnect_detail)) },
        confirmButton = {
            TextButton(onClick = { confirmUnlink = false; state.libraryLinkId?.let(apple::unlinkLibrary) }) {
                Text(stringResource(R.string.brink_link_disconnect))
            }
        },
        dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
    )
}


@Composable
private fun BrinkAppleSignInButton(enabled: Boolean, onClick: () -> Unit) {
    val darkCanvas = LocalBrinkDarkTheme.current
    val button = if (darkCanvas) Color.White else Color.Black
    val ink = if (darkCanvas) Color.Black else Color.White
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = button, contentColor = ink,
            disabledContainerColor = button.copy(alpha = .60f), disabledContentColor = ink.copy(alpha = .74f)),
    ) {
        if (enabled) Image(
            painter = painterResource(if (darkCanvas) R.drawable.brink_apple_sign_in_light else R.drawable.brink_apple_sign_in_dark),
            contentDescription = null, modifier = Modifier.size(width = (31f * 48f / 44f).dp, height = 48.dp),
        )
        Text(stringResource(R.string.brink_apple_sign_in), fontSize = 20.sp)
    }
}
