package club.cred.brink

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun BrinkAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null) {
    if (LocalBrinkFoldingFeature.current == null) {
        AlertDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton,
            title = title, text = text, properties = DialogProperties(blurBehindRadius = brinkWindowBlurBehindRadius()))
        return
    }
    BrinkDialog(onDismissRequest) {
        Surface(Modifier.widthIn(max = 440.dp).fillMaxWidth(), shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor, contentColor = AlertDialogDefaults.titleContentColor,
            tonalElevation = AlertDialogDefaults.TonalElevation) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                if (title != null) ProvideTextStyle(MaterialTheme.typography.headlineSmall, title)
                if (text != null) CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100, Alignment.End)) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}

@Composable
internal fun BrinkDialog(onDismissRequest: () -> Unit, dismissOnClickOutside: Boolean = true, content: @Composable () -> Unit) {
    val folded = LocalBrinkFoldingFeature.current != null
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    // The app behind blurs natively; across a hinge the dialog fills the window, so there is nothing to blur.
    val blurBehind = if (folded) 0.dp else brinkWindowBlurBehindRadius()
    Dialog(onDismissRequest, properties = DialogProperties(dismissOnClickOutside = dismissOnClickOutside && !folded,
        usePlatformDefaultWidth = !folded, decorFitsSystemWindows = !folded, blurBehindRadius = blurBehind)) {
        if (!folded) content()
        else Box(Modifier.fillMaxSize()) {
            if (dismissOnClickOutside) Box(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures { latestDismiss() }
            })
            BrinkSafeFoldPane {
                Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(BrinkSpacing.space200), contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
    }
}
