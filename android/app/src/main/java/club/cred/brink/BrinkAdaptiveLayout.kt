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
)

internal enum class BrinkPlayerLayout { Stacked, CompactLandscape, ReadingPane, Book, Tabletop }

internal object BrinkAdaptivePolicy {
    /** Measured inside the shell; sidebar and hinge have already consumed their width. */
    fun settingsTwoPane(contentWidth: Float, contentHeight: Float): Boolean =
        contentWidth >= 760f && contentHeight >= 420f

    fun singlePane(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkPaneInsets {
        val split = fold?.split(width, height, rtl) ?: return BrinkPaneInsets()
        val first = split.first >= split.second
        return if (fold.vertical) {
            if (first) BrinkPaneInsets(end = split.gap + split.second) else BrinkPaneInsets(start = split.first + split.gap)
        } else {
            if (first) BrinkPaneInsets(bottom = split.gap + split.second) else BrinkPaneInsets(top = split.first + split.gap)
        }
    }

    fun shell(width: Float, height: Float, fold: BrinkFold?, rtl: Boolean): BrinkShellLayout {
        val split = fold?.split(width, height, rtl)
        if (fold?.vertical == true && split != null && split.first >= 220f && split.second >= 300f && height >= 320f) {
            return BrinkShellLayout(BrinkNavigation.Sidebar, split.first, split.gap)
        }
        val pane = singlePane(width, height, fold, rtl)
        val usableWidth = width - pane.start - pane.end
        val usableHeight = height - pane.top - pane.bottom
        return when {
            usableWidth >= 840f && usableHeight >= 480f -> BrinkShellLayout(BrinkNavigation.Sidebar, 232f, paneInsets = pane)
            usableWidth >= 600f && usableHeight >= 240f -> BrinkShellLayout(BrinkNavigation.Rail, 88f, paneInsets = pane)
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
            width >= 720f && height >= 500f -> BrinkPlayerLayout.ReadingPane
            width >= 540f && width > height * 1.25f -> BrinkPlayerLayout.CompactLandscape
            else -> BrinkPlayerLayout.Stacked
        }
    }
}
