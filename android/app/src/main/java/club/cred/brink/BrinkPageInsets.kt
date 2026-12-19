package club.cred.brink

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Initial scroll-content inset, rather than a permanently reserved strip above the viewport. */
internal val LocalBrinkPageTopInset = staticCompositionLocalOf { 0.dp }

/** Live Scaffold bottom-stack height, including system navigation and the mini-player only
 * while present. Read inside composition; do not cache in remember/rememberSaveable. Apply
 * inside scroll content rather than to the viewport, including lazy-grid content padding. */
internal val LocalBrinkPageBottomInset = staticCompositionLocalOf { 0.dp }

/** Use for scroll content that owns both page insets. Fixed headers consume the top inset themselves. */
@Composable
internal fun brinkPageContentPadding(
    horizontal: Dp = 0.dp,
    top: Dp = BrinkSpacing.space100,
    bottom: Dp = BrinkSpacing.space300,
    additionalBottom: Dp = 0.dp,
    bottomInset: Dp = LocalBrinkPageBottomInset.current,
): PaddingValues = PaddingValues(
    start = horizontal,
    top = LocalBrinkPageTopInset.current + top,
    end = horizontal,
    bottom = bottomInset + additionalBottom + bottom,
)
