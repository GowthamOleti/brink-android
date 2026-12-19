@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

internal fun BrinkNotice.downloadAdded(): Boolean = (parts.singleOrNull() as? BrinkNotice.Text)?.text in setOf(
    R.string.brink_msg_download_added_cb2f53, R.string.brink_msg_download_added_using_mobile_data_if_need_2da577,
)

internal data class BrinkUndoVisuals(
    override val message: String,
    override val actionLabel: String,
    val windowMs: Long,
) : SnackbarVisuals {
    override val withDismissAction = true
    override val duration = SnackbarDuration.Indefinite
}

private data class BrinkDownloadSnackbarVisuals(override val message: String) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration = SnackbarDuration.Short
}

internal suspend fun SnackbarHostState.showNotice(notice: BrinkNotice, context: Context) {
    val message = notice.resolve(context)
    val action = notice.action
    if (action != null) {
        val result = showSnackbar(message, actionLabel = context.getString(action.label), withDismissAction = true,
            duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) action.run()
    } else if (notice.downloadAdded()) showSnackbar(BrinkDownloadSnackbarVisuals(message))
    else showSnackbar(message)
}

internal data class BrinkDownloadSnackbarColors(val container: Color, val ink: Color, val outline: Color)

internal fun brinkDownloadSnackbarColors(inverseSurface: Color): BrinkDownloadSnackbarColors {
    val dark = inverseSurface.luminance() < .5f
    return BrinkDownloadSnackbarColors(
        container = if (dark) Color(0xFF303030) else Color(0xFFF2F2F2),
        ink = if (dark) Color.White else Color.Black,
        outline = Color(0xFF8A8A8A),
    )
}

@Composable
internal fun BrinkSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val colors = monochromeColors(LocalBrinkDarkTheme.current)
    val largeText = LocalDensity.current.fontScale >= 1.4f

    SnackbarHost(state, modifier) { data ->
        // A queued undo gets its full window from display, even behind another message.
        val undo = data.visuals as? BrinkUndoVisuals
        if (undo != null) LaunchedEffect(data) {
            kotlinx.coroutines.delay(undo.windowMs)
            data.dismiss()
        }
        val label = data.visuals.actionLabel
        val shape = MaterialTheme.shapes.extraLarge
        val download = if (data.visuals is BrinkDownloadSnackbarVisuals) brinkDownloadSnackbarColors(colors.inverseSurface) else null
        val message: @Composable () -> Unit = {
            Snackbar(
                modifier = Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100)
                    .then(if (download == null) Modifier else Modifier.border(1.dp, download.outline, shape)),
                shape = shape,
                containerColor = download?.container ?: colors.inverseSurface,
                contentColor = download?.ink ?: colors.inverseOnSurface,
                actionOnNewLine = largeText,
                action = label?.let {
                    {
                        FilledTonalButton(
                            onClick = data::performAction,
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.inversePrimary,
                                contentColor = colors.inverseSurface,
                            ),
                        ) { Text(it, style = MaterialTheme.typography.labelLargeEmphasized) }
                    }
                },
                dismissAction = if (data.visuals.withDismissAction) ({
                    IconButton(onClick = data::dismiss, shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.iconButtonColors(contentColor = colors.inverseOnSurface)) {
                        Icon(BrinkSymbols.Close, stringResource(R.string.brink_onboarding_dismiss))
                    }
                }) else null,
            ) {
                Text(data.visuals.message, style = MaterialTheme.typography.bodyMediumEmphasized)
            }
        }
        val spatial = LocalBrinkSpatialChrome.current
        if (spatial == null) message() else spatial.feedback(message)
    }
}
