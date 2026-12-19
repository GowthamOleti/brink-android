package club.cred.brink.xr

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.platform.requestFullSpace
import androidx.xr.compose.platform.requestHomeSpace
import androidx.xr.compose.spatial.Orbiter
import androidx.xr.compose.spatial.OrbiterDefaults
import androidx.xr.compose.spatial.OrbiterPosition
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.subspace.layout.width
import androidx.xr.compose.unit.DpVolumeOffset
import androidx.xr.compose.unit.DpVolumeSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.xr.compose.spatial.SpatialElevation
import androidx.xr.compose.spatial.SpatialElevationLevel
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkLayout
import club.cred.brink.BrinkSpatialChrome
import club.cred.brink.LocalBrinkSpatialChrome
import club.cred.brink.R
import club.cred.brink.BrinkTab
import club.cred.brink.navigationIcon
import club.cred.brink.brinkNavigationLabel
import kotlinx.coroutines.launch

// Material's XR layout guidance: panels launch at 1024 x 720 dp, 1.75 m away, with 32 dp corners
// (SpatialPanelDefaults). Navigation orbiters sit 24 dp outside the panel edge as pills, with 20 dp
// between rail items, a 96 dp rail, and 56 dp targets for icon buttons.
private val PanelWidth = 1024.dp
private val PanelHeight = 720.dp
// Below 600 dp the shell drops to the phone's bottom toolbar, which has no orbiter form.
private val PanelMinimum = DpVolumeSize(600.dp, 480.dp, 0.dp)
private val OrbiterOffset = BrinkSpacing.space300
private val RailSpacing = BrinkSpacing.space250
private val RailWidth = 96.dp
private val XrIconTarget = 56.dp
private val PillShape = SpatialRoundedCornerShape(CornerSize(percent = 50))

/**
 * Hosts Brink on Android XR. Full Space puts the app in a movable, resizable spatial panel with the navigation
 * rail and mini-player in orbiters. Home Space keeps a normal window beside other apps; the same rail stays
 * inline there and carries the toggle back to Full Space. The app's state survives each switch.
 */
@Composable
internal fun BrinkXrWindow(content: @Composable () -> Unit) {
    val latest by rememberUpdatedState(content)
    val app = remember { movableContentOf { latest() } }
    val fullSpace = remember {
        BrinkSpatialChrome(navigation = { selected, onSelect -> BrinkXrNavigationRail(selected, onSelect, orbiting = true) },
            player = { player -> BrinkXrPlayerOrbiter(player) },
            feedback = { message -> SpatialElevation(SpatialElevationLevel.Level2, message) })
    }
    val homeSpace = remember {
        BrinkSpatialChrome(navigation = { selected, onSelect -> BrinkXrNavigationRail(selected, onSelect, orbiting = false) },
            player = { player -> player() })
    }
    if (LocalSpatialCapabilities.current.isSpatialUiEnabled) {
        Subspace {
            SpatialPanel(SubspaceModifier.width(PanelWidth).height(PanelHeight).movable()
                .resizable(minimumSize = PanelMinimum)) {
                CompositionLocalProvider(LocalBrinkSpatialChrome provides fullSpace) { app() }
            }
        }
    } else {
        CompositionLocalProvider(LocalBrinkSpatialChrome provides homeSpace) { app() }
    }
}

/** Material's XR navigation rail: a pill in a start-aligned orbiter in Full Space, inline in Home Space. */
@Composable
private fun BrinkXrNavigationRail(selected: Int, onSelect: (Int) -> Unit, orbiting: Boolean) {
    val rail: @Composable () -> Unit = {
        Column(Modifier.verticalScroll(rememberScrollState())
            .padding(if (orbiting) BrinkSpacing.space0 else BrinkSpacing.space150), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RailSpacing)) {
            BrinkXrSpaceToggle()
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.widthIn(min = RailWidth).padding(vertical = RailSpacing).selectableGroup(),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(RailSpacing)) {
                    BrinkTab.entries.forEach { destination ->
                        NavigationRailItem(selected = selected == destination.id, onClick = { onSelect(destination.id) },
                            icon = { Icon(destination.navigationIcon, null) },
                            label = { Text(brinkNavigationLabel(destination.label), maxLines = 2, overflow = TextOverflow.Ellipsis) })
                    }
                }
            }
        }
    }
    if (orbiting) {
        Orbiter(
            position = OrbiterPosition.CenterStart(OrbiterPosition.EdgeAlignment.Outside,
                offset = DpVolumeOffset(OrbiterOffset, 0.dp, OrbiterDefaults.Elevation)),
            shape = PillShape,
            content = rail,
        )
    } else rail()
}

/** Switches between Full Space (spatial panel and orbiters) and Home Space (a window beside other apps). */
@Composable
private fun BrinkXrSpaceToggle() {
    val fullSpace = LocalSpatialCapabilities.current.isSpatialUiEnabled
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    FilledTonalIconButton(onClick = {
        scope.launch { if (fullSpace) activity?.requestHomeSpace() else activity?.requestFullSpace() }
    }, modifier = Modifier.size(XrIconTarget), shape = CircleShape) {
        Icon(if (fullSpace) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
            stringResource(if (fullSpace) R.string.brink_xr_enter_home_space else R.string.brink_xr_enter_full_space))
    }
}

/** The mini-player floats under the panel like Material's XR toolbar, so it never covers the page. */
@Composable
private fun BrinkXrPlayerOrbiter(player: @Composable () -> Unit) {
    Orbiter(
        position = OrbiterPosition.BottomCenter(OrbiterPosition.EdgeAlignment.Outside,
            offset = DpVolumeOffset(0.dp, -OrbiterOffset, OrbiterDefaults.Elevation)),
        shape = PillShape,
    ) {
        Box(Modifier.widthIn(min = 480.dp, max = BrinkLayout.CHROME_MAX)) { player() }
    }
}

private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
