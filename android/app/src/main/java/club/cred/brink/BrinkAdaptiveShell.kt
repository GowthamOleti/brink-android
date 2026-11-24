package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature

internal val LocalBrinkFoldingFeature = staticCompositionLocalOf<FoldingFeature?> { null }

@Composable
internal fun brinkWindowFold(): BrinkFold? {
    val feature = LocalBrinkFoldingFeature.current ?: return null
    val vertical = feature.orientation == FoldingFeature.Orientation.VERTICAL
    val bounds = feature.bounds
    return with(LocalDensity.current) {
        BrinkFold(vertical, (if (vertical) bounds.left else bounds.top).toDp().value,
            (if (vertical) bounds.right else bounds.bottom).toDp().value)
    }
}

internal fun BrinkPaneInsets.paddingValues(): PaddingValues = PaddingValues(start.dp, top.dp, end.dp, bottom.dp)

@Composable
internal fun BrinkAdaptiveShell(selected: Int, onSelect: (Int) -> Unit,
    content: @Composable (BrinkShellLayout) -> Unit) {
    val fold = brinkWindowFold()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val layout = BrinkAdaptivePolicy.shell(maxWidth.value, maxHeight.value, fold, rtl)
        val panePadding = layout.paneInsets.paddingValues()
        Row(Modifier.fillMaxSize().padding(panePadding).consumeWindowInsets(panePadding)) {
            if (layout.navigation != BrinkNavigation.Bottom) {
                BrinkSideNavigation(layout.navigation, selected, onSelect, Modifier.width(layout.navigationWidth.dp).fillMaxHeight())
                if (layout.gap > 0f) Spacer(Modifier.width(layout.gap.dp))
            }
            val leadingInset = PaddingValues(start = (layout.navigationWidth + layout.gap).dp)
            Box(Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(leadingInset).clipToBounds()) { content(layout) }
        }
    }
}

/** Bounds a single-page surface to one panel while retaining inset ownership at the window edges. */
@Composable
internal fun BrinkSafeFoldPane(content: @Composable (BrinkPaneInsets) -> Unit) {
    val fold = brinkWindowFold()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pane = BrinkAdaptivePolicy.singlePane(maxWidth.value, maxHeight.value, fold, rtl)
        val padding = pane.paddingValues()
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).clipToBounds()) { content(pane) }
    }
}
