package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.style.Style
import androidx.compose.foundation.style.styleable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature

// Pages already own 16dp of inner spacing. Add only the difference outside their width cap.
// Resolve against the actual content pane so a narrow fold or a sidebar cannot squeeze the page.
@OptIn(ExperimentalFoundationStyleApi::class)
@Composable
internal fun Modifier.brinkPageMargins(margin: androidx.compose.ui.unit.Dp): Modifier {
    if (margin == BrinkSpacing.space0) return this
    val style = remember(margin) {
        Style {
            contentPaddingStart(margin)
            contentPaddingEnd(margin)
        }
    }
    return styleable(style = style)
}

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
internal fun BrinkAdaptiveShell(selected: Int, onSelect: (Int) -> Unit, hideNavigation: Boolean = false,
    content: @Composable (BrinkShellLayout) -> Unit) {
    val fold = brinkWindowFold()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val spatial = LocalBrinkSpatialChrome.current
        val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        val direction = LocalLayoutDirection.current
        val windowLayout = BrinkAdaptivePolicy.shell(maxWidth.value, maxHeight.value, fold, rtl, hideNavigation,
            safe.calculateStartPadding(direction).value, safe.calculateEndPadding(direction).value)
        // In XR Full Space the side navigation becomes an orbiter, so the panel keeps its whole width.
        val layout = if (spatial != null && windowLayout.navigation != BrinkNavigation.Bottom)
            windowLayout.copy(navigation = BrinkNavigation.Rail, navigationWidth = 0f, gap = 0f) else windowLayout
        val compactRail = layout.navigation == BrinkNavigation.Rail && layout.navigationWidth == BrinkAdaptivePolicy.COMPACT_RAIL_WIDTH
        val panePadding = layout.paneInsets.paddingValues()
        Row(Modifier.fillMaxSize().padding(panePadding).consumeWindowInsets(panePadding)) {
            if (spatial != null && layout.navigation != BrinkNavigation.Bottom) {
                spatial.navigation(selected, onSelect)
            } else if (layout.navigation != BrinkNavigation.Bottom) {
                if (compactRail) {
                    BrinkLandscapeNavigation(selected, onSelect, layout.navigationWidth.dp)
                } else BrinkSideNavigation(layout.navigation, selected, onSelect, layout.navigationWidth.dp, Modifier.fillMaxHeight())
                if (layout.gap > 0f) Spacer(Modifier.width(layout.gap.dp))
            }
            val cutout = if (compactRail) WindowInsets.safeDrawing.asPaddingValues()
                .calculateStartPadding(LocalLayoutDirection.current) else 0.dp
            val leadingInset = PaddingValues(start = (layout.navigationWidth + layout.gap).dp + cutout)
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
