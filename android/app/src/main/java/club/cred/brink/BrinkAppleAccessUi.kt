@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.Image
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

/**
 * Apple sign-in in three places, each saying why it is there: Welcome (keep Brink+ from iPhone), Profile → Account
 * (Brink+ and the iPhone library), and Library Backup → Sync with iPhone (linking Apple to this Google account).
 */
@Composable
internal fun BrinkAppleAccessControls(modifier: Modifier = Modifier, enabled: Boolean = true,
    showLibrary: Boolean = false, signInOnly: Boolean = false, transferModel: BrinkViewModel? = null,
    transferEnabled: Boolean = true, signInButtonShapes: ButtonShapes? = null, onSignInStarted: () -> Unit = {}) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val state by apple.state.collectAsStateWithLifecycle()
    if (!BuildConfig.APPLE_SIGN_IN_ENABLED && !state.signedIn && !(showLibrary && state.libraryLinkId != null)) return
    val context = LocalContext.current
    if (BuildConfig.APPLE_SIGN_IN_ENABLED || !showLibrary) {
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { apple.refresh(showLibrary) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The callback can finish just after the browser loses focus. Retry briefly only
    // while visible instead of requiring the user to know to tap Check.
    LaunchedEffect(lifecycle, state.waitingForBrowser, showLibrary) {
        if (BuildConfig.APPLE_SIGN_IN_ENABLED && state.waitingForBrowser) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            repeat(4) {
                delay(2_000)
                apple.refresh(showLibrary)
            }
        }
    }
    val signIn = {
        if (BuildConfig.APPLE_SIGN_IN_ENABLED) {
            onSignInStarted()
            apple.signIn(context::openBrinkAppleSignIn)
        }
    }
    when {
        signInOnly -> BrinkAppleWelcomeControls(modifier, state, enabled, signInButtonShapes, apple, signIn)
        showLibrary -> BrinkAppleLinkControls(modifier, state, enabled, apple, signIn)
        else -> {
            val iphoneFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { transferModel?.importIphoneBackup(it) }
            }
            BrinkAppleIphoneControls(modifier, state, enabled, apple, signIn,
                importTransfer = transferModel?.let { model -> { apple.previewIphoneTransfer(model) } },
                chooseFile = transferModel?.let { { iphoneFile.launch(arrayOf("*/*")) } }, transferEnabled = transferEnabled)
        }
    }
}

@Composable
internal fun BrinkAppleWelcomeControls(modifier: Modifier, state: BrinkAppleAccessState, enabled: Boolean,
    shapes: ButtonShapes?, apple: BrinkAppleAccessViewModel, signIn: () -> Unit) {
    val status = when {
        state.waitingForBrowser -> R.string.brink_apple_sign_in_waiting
        state.active == true -> R.string.brink_apple_access_active
        state.signedIn -> R.string.brink_apple_signed_in
        state.message != null -> state.message
        state.busy -> R.string.brink_apple_checking_sign_in
        else -> null
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        status?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = if (state.message == null || state.signedIn) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error)
        }
        if (state.waitingForBrowser) {
            Button(onClick = { apple.refresh() }, modifier = Modifier.fillMaxWidth(), enabled = enabled && !state.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_apple_check_sign_in))
            }
            TextButton(onClick = { apple.cancelSignIn() }, enabled = !state.cancellingSignIn, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_cancel_19766e))
            }
        } else if (!state.signedIn) {
            BrinkAppleSignInButton(enabled = enabled && !state.busy, welcome = true, shapes = shapes, onClick = signIn)
        } else {
            TextButton(onClick = { apple.signOut() }, enabled = enabled && !state.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_apple_access_sign_out))
            }
        }
    }
}

/**
 * App-wide, so it works wherever the sign-in happened (Welcome, Profile, Sync with iPhone): once a sign-in finds a
 * library the iPhone sent, it is imported as soon as the Android library is loaded and no other restore is running.
 */
@Composable
internal fun BrinkAppleImportAfterSignIn(library: BrinkState, model: BrinkViewModel) {
    val apple: BrinkAppleAccessViewModel = viewModel()
    val state by apple.state.collectAsStateWithLifecycle()
    LaunchedEffect(apple) { apple.loadSavedSession() }
    if (BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED && state.importAfterSignIn &&
        library.loaded && !library.loadFailed && !library.restoring && !library.iphoneBackupPreparing) {
        LaunchedEffect(Unit) { apple.importAfterSignIn(model) }
    }
}

/** Profile → Account: why an Apple Account matters on Android, then Brink+ and the iPhone library as separate rows. */
@Composable
internal fun BrinkAppleIphoneControls(modifier: Modifier, state: BrinkAppleAccessState, enabled: Boolean,
    apple: BrinkAppleAccessViewModel, signIn: () -> Unit, importTransfer: (() -> Unit)?, chooseFile: (() -> Unit)?,
    transferEnabled: Boolean = true) {
    val ready = enabled && !state.busy
    Column(modifier) {
        BrinkSettingsSection(stringResource(R.string.brink_apple_access_title),
            subtitle = stringResource(R.string.brink_apple_access_reason), bottomSpacing = 0.dp) {
            if (!state.signedIn) {
                Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    if (state.waitingForBrowser) {
                        Text(stringResource(R.string.brink_apple_sign_in_waiting), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { apple.refresh() }, modifier = Modifier.fillMaxWidth(), enabled = ready, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_apple_check_sign_in))
                        }
                        TextButton(onClick = { apple.cancelSignIn() }, enabled = !state.cancellingSignIn, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_ui_cancel_19766e))
                        }
                    } else {
                        Text(stringResource(R.string.brink_apple_access_detail), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        BrinkAppleSignInButton(enabled = ready, welcome = false, shapes = null, onClick = signIn)
                        state.message?.let {
                            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                return@BrinkSettingsSection
            }
            val plusStatus = state.message ?: when (state.active) {
                true -> R.string.brink_apple_access_active
                false -> R.string.brink_apple_access_no_purchase
                null -> R.string.brink_apple_access_checking
            }
            ListItem(headlineContent = { Text(stringResource(R.string.brink_plus)) },
                supportingContent = { Text(stringResource(plusStatus)) },
                leadingContent = { BrinkShapedIcon(BrinkSymbols.WorkspacePremium, MaterialShapes.Circle,
                    MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, size = 40.dp) },
                trailingContent = if (state.active == true && state.message == null) ({ Icon(BrinkSymbols.Check, null) }) else null,
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            // A library waiting on the server is offered when there is one; the iPhone app saves a file today.
            if (state.iphoneTransferAvailable == true && importTransfer != null) {
                Box(Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
                    Button(onClick = importTransfer, modifier = Modifier.fillMaxWidth(), enabled = ready && transferEnabled, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_iphone_transfer_import))
                    }
                }
            }
            if (chooseFile != null) {
                BrinkSettingsAction(stringResource(R.string.brink_iphone_backup_import),
                    stringResource(R.string.brink_iphone_transfer_missing), BrinkSymbols.FileUpload,
                    ready && transferEnabled, chooseFile)
            }
            Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space50)) {
                TextButton(onClick = { apple.refresh() }, enabled = ready, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_apple_check_transfer_and_access))
                }
                TextButton(onClick = { apple.signOut() }, enabled = ready, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_apple_access_sign_out))
                }
            }
        }
    }
}

/** Library Backup → Sync with iPhone: three numbered steps; the next one is the only filled button. */
@Composable
internal fun BrinkAppleLinkControls(modifier: Modifier, state: BrinkAppleAccessState, enabled: Boolean,
    apple: BrinkAppleAccessViewModel, signIn: () -> Unit) {
    var confirmUnlink by remember { mutableStateOf(false) }
    val linked = state.libraryLinkId != null
    val ready = enabled && !state.busy
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        // This section is shown only while signed in to Google.
        if (BuildConfig.APPLE_SIGN_IN_ENABLED) BrinkLinkStep(1, done = true) {
            BrinkLinkStepText(stringResource(R.string.brink_ui_signed_in_with_google_e324eb), done = true)
        }
        if (BuildConfig.APPLE_SIGN_IN_ENABLED) BrinkLinkStep(2, done = state.signedIn, buttonFirst = !state.signedIn && !state.waitingForBrowser) {
            when {
                state.signedIn -> BrinkLinkStepText(stringResource(R.string.brink_link_apple_signed_in), done = true)
                state.waitingForBrowser -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    BrinkLinkStepText(stringResource(R.string.brink_apple_sign_in_waiting), done = false)
                    Button(onClick = { apple.refresh(showLibrary = true) }, modifier = Modifier.fillMaxWidth(), enabled = ready, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_link_verify_apple))
                    }
                    TextButton(onClick = { apple.cancelSignIn() }, enabled = !state.cancellingSignIn, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_ui_cancel_19766e))
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    BrinkAppleSignInButton(enabled = ready, welcome = false, shapes = null, onClick = signIn)
                    state.message?.let {
                        Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (BuildConfig.APPLE_SIGN_IN_ENABLED) BrinkLinkStep(3, done = linked, buttonFirst = !linked && state.signedIn && !state.waitingForBrowser) {
            when {
                linked -> BrinkLinkStepText(stringResource(R.string.brink_link_open_iphone), done = true)
                state.signedIn && !state.waitingForBrowser -> Button(onClick = apple::linkLibrary,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = ready, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_link_accounts))
                }
                // Not yet possible: say what this step will do once Apple is signed in.
                else -> BrinkLinkStepText(stringResource(R.string.brink_link_accounts), done = false, upcoming = true)
            }
        }
        state.libraryMessage?.takeUnless { it == R.string.brink_link_open_iphone }?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (linked || state.signedIn && !state.waitingForBrowser) Column {
            if (linked) TextButton(onClick = { confirmUnlink = true }, enabled = ready, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_link_disconnect))
            }
            if (state.signedIn) TextButton(onClick = { apple.signOut() }, enabled = ready, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_apple_access_sign_out))
            }
        }
    }
    if (confirmUnlink) BrinkAlertDialog(
        onDismissRequest = { confirmUnlink = false },
        title = { Text(stringResource(R.string.brink_link_disconnect)) },
        text = { Text(stringResource(R.string.brink_link_disconnect_detail)) },
        confirmButton = {
            TextButton(onClick = { confirmUnlink = false; state.libraryLinkId?.let(apple::unlinkLibrary) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_link_disconnect))
            }
        },
        dismissButton = { TextButton(onClick = { confirmUnlink = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
    )
}

/** A numbered step whose marker lines up with the first line of its content: text, or a 48 dp button. */
@Composable
private fun BrinkLinkStep(number: Int, done: Boolean, buttonFirst: Boolean = false, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        val ink = MaterialTheme.colorScheme.onSurface
        val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
        val top = ((if (buttonFirst) 48.dp else lineHeight) - 28.dp).coerceAtLeast(0.dp) / 2
        Box(Modifier.padding(top = top).size(28.dp)
            .then(if (done) Modifier.background(ink, CircleShape) else Modifier.border(1.5.dp, ink, CircleShape))
            .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            if (done) Icon(BrinkSymbols.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.surface)
            else Text(number.toString(), style = MaterialTheme.typography.labelLarge, color = ink)
        }
        // Short text starts level with the marker's centre rather than its top edge.
        val textTop = if (buttonFirst) 0.dp else ((28.dp - lineHeight).coerceAtLeast(0.dp) / 2)
        Box(Modifier.weight(1f).padding(top = textTop)) { content() }
    }
}

@Composable
private fun BrinkLinkStepText(text: String, done: Boolean, upcoming: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = when {
        upcoming || done -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    })
}

@Composable
private fun BrinkAppleSignInButton(enabled: Boolean, welcome: Boolean, shapes: ButtonShapes?, onClick: () -> Unit) {
    if (welcome) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shapes = shapes ?: ButtonDefaults.shapes(),
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White, contentColor = MaterialTheme.colorScheme.onSurface),
        ) {
            Image(painterResource(R.drawable.brink_apple_sign_in_light), contentDescription = null,
                modifier = Modifier.size(width = 30.dp, height = 44.dp))
            Text(stringResource(R.string.brink_apple_sign_in), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLargeEmphasized)
        }
        return
    }
    val darkCanvas = LocalBrinkDarkTheme.current
    val button = if (darkCanvas) Color.White else Color.Black
    val ink = if (darkCanvas) Color.Black else Color.White
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shapes = ButtonDefaults.shapes(),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space25),
        colors = ButtonDefaults.buttonColors(containerColor = button, contentColor = ink,
            disabledContainerColor = button.copy(alpha = .60f), disabledContentColor = ink.copy(alpha = .74f)),
    ) {
        if (enabled) Image(
            painter = painterResource(if (darkCanvas) R.drawable.brink_apple_sign_in_light else R.drawable.brink_apple_sign_in_dark),
            contentDescription = null, modifier = Modifier.size(width = 30.dp, height = 44.dp),
        )
        Text(stringResource(R.string.brink_apple_sign_in), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLargeEmphasized)
    }
}
