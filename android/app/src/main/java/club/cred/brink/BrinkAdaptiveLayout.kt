package club.cred.brink

/** Fold coordinates run from the physical left or top edge of the activity window. */
internal data class BrinkFold(val vertical: Boolean, val start: Float, val end: Float) {
    fun split(width: Float, height: Float, rtl: Boolean): BrinkFoldSplit? {
        val extent = if (vertical) width else height
        if (!(start > 0f && end >= start && end < extent)) return null
        val after = extent - end
        val gap = end - start
        return if (vertical && rtl) BrinkFoldSplit(after, gap, start) else BrinkFoldSplit(start, gap, after)
    }
}

internal data class BrinkFoldSplit(val first: Float, val gap: Float, val second: Float)

internal data class BrinkPaneInsets(val start: Float = 0f, val top: Float = 0f, val end: Float = 0f, val bottom: Float = 0f)

internal enum class BrinkNavigation { Bottom, Rail, Sidebar }

internal data class BrinkShellLayout(
    val navigation: BrinkNavigation,
    val navigationWidth: Float = 0f,
    val gap: Float = 0f,
    val paneInsets: BrinkPaneInsets = BrinkPaneInsets(),
    val showBook: BrinkFoldSplit? = null,
)

internal enum class BrinkPlayerLayout { Stacked, CompactLandscape, ReadingPane, Book, Tabletop }

/** Window classes choose navigation. Pane constraints still decide what fits inside each destination. */
internal enum class BrinkWidthClass(val extraMargin: androidx.compose.ui.unit.Dp) {
    Compact(BrinkSpacing.space0),
    Medium(BrinkSpacing.space100),
    Expanded(BrinkSpacing.space100),
    Large(BrinkSpacing.space200),
    ExtraLarge(BrinkSpacing.space300),
}

internal object BrinkAdaptivePolicy {
    fun widthClass(width: Float): BrinkWidthClass = when {
        width >= 1600f -> BrinkWidthClass.ExtraLarge
        width >= 1200f -> BrinkWidthClass.Large
        width >= 840f -> BrinkWidthClass.Expanded
        width >= 600f -> BrinkWidthClass.Medium
        else -> BrinkWidthClass.Compact
    }

    fun dockSearch(width: Float, height: Float): Boolean =
        widthClass(width) >= BrinkWidthClass.Medium && height >= 480f

    const val COMPACT_RAIL_WIDTH = 64f
    private const val TWO_PANE_WIDTH = 680f
    /** Measured inside the shell; sidebar and hinge have already consumed their width. */
    fun settingsTwoPane(contentWidth: Float, contentHeight: Float): Boolean =
        contentWidth >= 760f && contentHeight >= 480f

    fun singlePane(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkPaneInsets {
        val split = fold?.split(width, height, rtl) ?: return BrinkPaneInsets()
        val first = split.first >= split.second
        return if (fold.vertical) {
            if (first) BrinkPaneInsets(end = split.gap + split.second) else BrinkPaneInsets(start = split.first + split.gap)
        } else {
            if (first) BrinkPaneInsets(bottom = split.gap + split.second) else BrinkPaneInsets(top = split.first + split.gap)
        }
    }

    /**
     * Where a detail page (an episode) sits so the list it was opened from stays in view, or null to cover the
     * window. A book fold uses the trailing panel; an expanded window uses a trailing side pane. Tabletop folds,
     * phones and short windows keep the full-window page.
     */
    fun detailPane(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkPaneInsets? {
        val split = fold?.split(width, height, rtl)
        if (split != null) {
            return if (fold.vertical && split.first >= 300f && split.second >= 300f && height >= 440f) {
                BrinkPaneInsets(start = split.first + split.gap)
            } else null
        }
        if (width < 1000f || height < 480f) return null
        val pane = (width * .42f).coerceIn(420f, 560f)
        return BrinkPaneInsets(start = width - pane)
    }

    /**
     * A show page's two panes, artwork and identity leading and episodes trailing, or null for one column. A book
     * fold splits at the hinge; a wide window gives the artwork a little under half.
     */
    fun showSplit(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkFoldSplit? {
        val split = fold?.split(width, height, rtl)
        if (split != null) return split.takeIf { fold.vertical && it.fitsShow(height) }
        if (width < TWO_PANE_WIDTH || height < 480f) return null
        val first = (width * .46f).coerceIn(320f, 520f)
        return BrinkFoldSplit(first, 0f, width - first)
    }

    private fun BrinkFoldSplit.fitsShow(height: Float) = minOf(first, second) >= 300f && height >= 440f

    /** [hideNavigation] gives a page that holds its own back control (a show) the whole window, as phones do. */
    fun shell(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean, hideNavigation: Boolean = false,
        safeStart: Float = 0f, safeEnd: Float = 0f): BrinkShellLayout {
        val split = fold?.split(width, height, rtl)
        if (hideNavigation) {
            // Resolve physical hinge coordinates before Scaffold consumes cutouts or caps page width.
            if (fold?.vertical == true && split != null) {
                val book = split.copy(first = split.first - safeStart, second = split.second - safeEnd)
                if (book.fitsShow(height)) return BrinkShellLayout(BrinkNavigation.Bottom,
                    paneInsets = BrinkPaneInsets(start = safeStart, end = safeEnd), showBook = book)
            }
            return BrinkShellLayout(BrinkNavigation.Bottom, paneInsets = singlePane(width, height, fold, rtl))
        }
        if (fold?.vertical == true && split != null && split.first >= 220f && split.second >= 300f && height >= 320f) {
            return BrinkShellLayout(BrinkNavigation.Sidebar, split.first, split.gap)
        }
        val pane = singlePane(width, height, fold, rtl)
        val widthClass = widthClass(width - pane.start - pane.end -
            (safeStart - pane.start).coerceAtLeast(0f) - (safeEnd - pane.end).coerceAtLeast(0f))
        val usableHeight = height - pane.top - pane.bottom
        // Tab pages get the sidebar from an unfolded book up; show pages pass [hideNavigation] and use the window.
        return when {
            widthClass >= BrinkWidthClass.Expanded && usableHeight >= 480f -> BrinkShellLayout(BrinkNavigation.Sidebar, 232f, paneInsets = pane)
            widthClass >= BrinkWidthClass.Medium && usableHeight in 240f..<480f -> BrinkShellLayout(BrinkNavigation.Rail, COMPACT_RAIL_WIDTH, paneInsets = pane)
            widthClass >= BrinkWidthClass.Medium && usableHeight >= 480f -> BrinkShellLayout(BrinkNavigation.Rail, 96f, paneInsets = pane)
            else -> BrinkShellLayout(BrinkNavigation.Bottom, paneInsets = pane)
        }
    }

    fun player(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkPlayerLayout {
        val split = fold?.split(width, height, rtl)
        return when {
            split != null && fold?.vertical == true && minOf(split.first, split.second) >= 300f && height >= 440f -> BrinkPlayerLayout.Book
            split != null && fold?.vertical == false && split.first >= 200f && split.second >= 220f -> BrinkPlayerLayout.Tabletop
            split != null -> {
                val pane = singlePane(width, height, fold, rtl)
                player(width - pane.start - pane.end, height - pane.top - pane.bottom, null, rtl)
            }
            width >= TWO_PANE_WIDTH && height >= 500f -> BrinkPlayerLayout.ReadingPane
            width >= 540f && width > height * 1.25f -> BrinkPlayerLayout.CompactLandscape
            else -> BrinkPlayerLayout.Stacked
        }
    }
}

/** Use the current app window, including in split screen and freeform windows. */
@androidx.compose.runtime.Composable
internal fun brinkWindowSizeDp(): androidx.compose.ui.unit.IntSize {
    val pixels = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    return androidx.compose.ui.unit.IntSize(
        java.lang.Math.round(pixels.width / density), java.lang.Math.round(pixels.height / density))
}
