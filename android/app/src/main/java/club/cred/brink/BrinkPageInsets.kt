package club.cred.brink

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/** Initial scroll-content inset, rather than a permanently reserved strip above the viewport. */
internal val LocalBrinkPageTopInset = staticCompositionLocalOf { 0.dp }

/** Live Scaffold bottom-stack height, including system navigation and the mini-player only
 * while present. Read inside composition; do not cache in remember/rememberSaveable. Apply
 * inside scroll content rather than to the viewport, including lazy-grid content padding. */
internal val LocalBrinkPageBottomInset = staticCompositionLocalOf { 0.dp }
