@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val colors = monochromeColors(LocalBrinkDarkTheme.current)
    val largeText = LocalDensity.current.fontScale >= 1.4f

    SnackbarHost(state, modifier) { data ->
        val label = data.visuals.actionLabel
        Snackbar(
            modifier = Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = colors.inverseSurface,
            contentColor = colors.inverseOnSurface,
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
}
