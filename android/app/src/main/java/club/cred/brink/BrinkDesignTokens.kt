package club.cred.brink

import androidx.compose.ui.unit.dp

/**
 * Material 3 spacing system tokens (md.sys.measurement.spaceNNN), in dp.
 * The scale is built on 8dp: space100 = 8dp and each token is a multiplier of it.
 * Nested units (2, 4, 6, 10dp) cover tight component padding and gaps.
 * See https://m3.material.io/styles/spacing/tokens. Use these for padding, gaps and
 * margins instead of hardcoded dp; sizes and keylines (icon, row height) aren't spacing.
 */
internal object BrinkSpacing {
    val space0 = 0.dp
    val space25 = 2.dp
    val space50 = 4.dp
    val space75 = 6.dp
    val space100 = 8.dp
    val space125 = 10.dp
    val space150 = 12.dp
    val space200 = 16.dp
    val space250 = 20.dp
    val space300 = 24.dp
    val space400 = 32.dp
    val space500 = 40.dp
    val space600 = 48.dp
    val space700 = 56.dp
    val space800 = 64.dp
    val space900 = 72.dp

    @Deprecated("Use the M3 token", ReplaceWith("BrinkSpacing.space50")) val small get() = space50
    @Deprecated("Use the M3 token", ReplaceWith("BrinkSpacing.space100")) val medium get() = space100
    @Deprecated("Use the M3 token", ReplaceWith("BrinkSpacing.space200")) val large get() = space200
    @Deprecated("Use the M3 token", ReplaceWith("BrinkSpacing.space300")) val gutter get() = space300
    @Deprecated("Use the M3 token", ReplaceWith("BrinkSpacing.space400")) val section get() = space400
}
internal object BrinkElevation {
    val level0 = 0.dp
    val level1 = 1.dp
    val level2 = 3.dp
    val level3 = 6.dp
    val level4 = 8.dp
    val level5 = 12.dp
}
