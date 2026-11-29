@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Settings as SettingsIcon
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class BrinkEmptyStyle(val pastel: Int) {
    Collection(0), Downloads(1), Offline(2), Search(3), Queue(4);

    val shape get() = when (this) {
        Collection -> BrinkShapes.EmptyState
        Downloads -> MaterialShapes.Cookie4Sided
        Offline -> MaterialShapes.Puffy
        Search -> MaterialShapes.Circle
        Queue -> MaterialShapes.Clover4Leaf
    }
}

@Composable
internal fun EmptyCollection(
    title: String,
    message: String,
    icon: ImageVector = Icons.Default.Headphones,
    style: BrinkEmptyStyle = BrinkEmptyStyle.Collection,
    compact: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    val (container, ink) = brinkPastelPair(style.pastel)
    Box(Modifier.fillMaxWidth().padding(horizontal = if (compact) 0.dp else BrinkSpacing.gutter,
        vertical = BrinkSpacing.medium), contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = BrinkSpacing.large, vertical = if (compact) 20.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BrinkShapedIcon(icon, style.shape, container, ink, size = if (compact) 52.dp else 76.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, Modifier.semantics { heading() }, textAlign = TextAlign.Center,
                        style = if (compact) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleLargeEmphasized)
                    if (message.isNotBlank()) Text(message, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                action?.invoke()
            }
        }
    }
}

@Composable
internal fun BrinkEmptyAction(label: String, icon: ImageVector? = null, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onClick() }, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.heightIn(min = 48.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        Text(label)
    }
}

/** Compact status for a page that still has usable content. */
@Composable
internal fun BrinkCollectionStatus(title: String, message: String, icon: ImageVector, style: BrinkEmptyStyle,
    actionIcon: ImageVector, actionLabel: String, onAction: () -> Unit) {
    val (container, ink) = brinkPastelPair(style.pastel)
    Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.gutter, vertical = BrinkSpacing.small),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BrinkShapedIcon(icon, style.shape, container, ink, size = 44.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ActionIcon(actionIcon, actionLabel, onClick = onAction)
        }
    }
}

@Composable
internal fun BrinkOfflineState(message: String, hasContent: Boolean = false, compact: Boolean = false) {
    val context = LocalContext.current
    val title = stringResource(R.string.brink_empty_offline)
    val label = stringResource(R.string.brink_empty_internet_settings)
    val openSettings: () -> Unit = {
        val action = if (Build.VERSION.SDK_INT >= 29) AndroidSettings.Panel.ACTION_INTERNET_CONNECTIVITY else AndroidSettings.ACTION_WIRELESS_SETTINGS
        try {
            context.startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(AndroidSettings.ACTION_SETTINGS))
        }
    }
    if (hasContent) {
        BrinkCollectionStatus(title, message, Icons.Default.WifiOff, BrinkEmptyStyle.Offline,
            Icons.Default.SettingsIcon, label, openSettings)
    } else {
        EmptyCollection(title, message, Icons.Default.WifiOff, BrinkEmptyStyle.Offline, compact) {
            BrinkEmptyAction(label, onClick = openSettings)
        }
    }
}
