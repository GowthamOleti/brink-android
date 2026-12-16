package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkAdaptiveLayoutTest {
    @Test fun navigationAdaptsToTheWindowInBothDimensions() {
        assertEquals(BrinkNavigation.Bottom, BrinkAdaptivePolicy.shell(599f, 900f, null, false).navigation)
        assertEquals(BrinkNavigation.Rail, BrinkAdaptivePolicy.shell(600f, 900f, null, false).navigation)
        assertEquals(BrinkNavigation.Sidebar, BrinkAdaptivePolicy.shell(851f, 880f, null, false).navigation)
        assertEquals(BrinkNavigation.Rail, BrinkAdaptivePolicy.shell(1100f, 390f, null, false).navigation)
        assertEquals(BrinkNavigation.Sidebar, BrinkAdaptivePolicy.shell(840f, 480f, null, false).navigation)
    }

    @Test fun settingsUsesTwoPanesOnlyWhenTheContentWindowCanFitBoth() {
        assertEquals(false, BrinkAdaptivePolicy.settingsTwoPane(759f, 720f))
        assertEquals(false, BrinkAdaptivePolicy.settingsTwoPane(960f, 419f))
        assertEquals(false, BrinkAdaptivePolicy.settingsTwoPane(960f, 479f))
        assertEquals(true, BrinkAdaptivePolicy.settingsTwoPane(760f, 480f))
        assertEquals(64f, BrinkAdaptivePolicy.shell(915f, 412f, null, false).navigationWidth)
        assertEquals(96f, BrinkAdaptivePolicy.shell(700f, 600f, null, false).navigationWidth)
        assertEquals(true, BrinkAdaptivePolicy.settingsTwoPane(1120f, 680f))
    }

    @Test fun aBookFoldPlacesNavigationAndContentOnOppositePanelsInBothDirections() {
        val hinge = BrinkFold(vertical = true, start = 310f, end = 334f)
        assertEquals(BrinkShellLayout(BrinkNavigation.Sidebar, 310f, 24f), BrinkAdaptivePolicy.shell(694f, 740f, hinge, false))
        assertEquals(BrinkShellLayout(BrinkNavigation.Sidebar, 360f, 24f), BrinkAdaptivePolicy.shell(694f, 740f, hinge, true))
        val crease = BrinkFold(vertical = true, start = 350f, end = 350f)
        assertEquals(BrinkShellLayout(BrinkNavigation.Sidebar, 350f), BrinkAdaptivePolicy.shell(700f, 740f, crease, false))
    }

    @Test fun aNarrowPanelFallsBackToTheLargerUsablePanel() {
        val hinge = BrinkFold(vertical = true, start = 452f, end = 470f)
        assertEquals(BrinkShellLayout(BrinkNavigation.Bottom, paneInsets = BrinkPaneInsets(end = 238f)),
            BrinkAdaptivePolicy.shell(690f, 720f, hinge, false))
        assertEquals(BrinkPaneInsets(start = 238f), BrinkAdaptivePolicy.singlePane(690f, 720f, hinge, true))
        assertNull(hinge.split(420f, 690f, false))
    }

    @Test fun tabletopPagesStayAboveTheHingeWhenPanelsHaveEqualSpace() {
        val fold = BrinkFold(vertical = false, start = 360f, end = 372f)
        assertEquals(BrinkPaneInsets(bottom = 372f), BrinkAdaptivePolicy.shell(700f, 732f, fold, false).paneInsets)
        assertEquals(BrinkPaneInsets(top = 372f), BrinkAdaptivePolicy.singlePane(700f, 800f, fold, true))
    }

    @Test fun playerFitsReadingAndPlaybackToLocalSpaceAndPosture() {
        fun player(width: Float, height: Float, fold: BrinkFold? = null) = BrinkAdaptivePolicy.player(width, height, fold, false)
        assertEquals(BrinkPlayerLayout.Stacked, player(520f, 800f))
        assertEquals(BrinkPlayerLayout.CompactLandscape, player(720f, 400f))
        assertEquals(BrinkPlayerLayout.ReadingPane, player(768f, 1024f))
        assertEquals(BrinkPlayerLayout.Book, player(690f, 680f, BrinkFold(true, 330f, 360f)))
        assertEquals(BrinkPlayerLayout.Tabletop, player(640f, 680f, BrinkFold(false, 330f, 350f)))
        assertEquals(BrinkPlayerLayout.Stacked, player(540f, 750f, BrinkFold(true, 250f, 270f)))
    }

    @Test fun detailPagesKeepTheirListInViewOnlyWhereBothFit() {
        assertNull(BrinkAdaptivePolicy.detailPane(412f, 915f, null, false))
        assertNull(BrinkAdaptivePolicy.detailPane(999f, 800f, null, false))
        assertNull(BrinkAdaptivePolicy.detailPane(1280f, 479f, null, false))
        assertEquals(742.4f, BrinkAdaptivePolicy.detailPane(1280f, 800f, null, false)!!.start, .01f)
        assertEquals(580f, BrinkAdaptivePolicy.detailPane(1000f, 700f, null, false)!!.start, .01f)
        assertEquals(BrinkPaneInsets(start = 1360f), BrinkAdaptivePolicy.detailPane(1920f, 1080f, null, false))
    }

    @Test fun aBookFoldOpensDetailsInTheTrailingPanelInBothDirections() {
        val hinge = BrinkFold(vertical = true, start = 330f, end = 350f)
        assertEquals(BrinkPaneInsets(start = 350f), BrinkAdaptivePolicy.detailPane(690f, 680f, hinge, false))
        assertEquals(BrinkPaneInsets(start = 360f), BrinkAdaptivePolicy.detailPane(690f, 680f, hinge, true))
        assertNull(BrinkAdaptivePolicy.detailPane(690f, 680f, BrinkFold(true, 250f, 270f), false))
        assertNull(BrinkAdaptivePolicy.detailPane(700f, 732f, BrinkFold(false, 360f, 372f), false))
    }

    @Test fun showPagesSplitArtworkFromEpisodesOnWideWindowsAndBookFolds() {
        assertNull(BrinkAdaptivePolicy.showSplit(412f, 915f, null, false))
        assertNull(BrinkAdaptivePolicy.showSplit(915f, 412f, null, false))
        assertEquals(320f, BrinkAdaptivePolicy.showSplit(680f, 900f, null, false)!!.first, .01f)
        assertEquals(520f, BrinkAdaptivePolicy.showSplit(1280f, 800f, null, false)!!.first, .01f)
        val hinge = BrinkFold(vertical = true, start = 420f, end = 432f)
        assertEquals(BrinkFoldSplit(420f, 12f, 420f), BrinkAdaptivePolicy.showSplit(852f, 880f, hinge, false))
        assertNull(BrinkAdaptivePolicy.showSplit(852f, 880f, BrinkFold(vertical = false, start = 430f, end = 442f), false))
    }

    @Test fun aShowPageTakesTheWholeWindowInsteadOfTheSidebar() {
        assertEquals(BrinkShellLayout(BrinkNavigation.Bottom), BrinkAdaptivePolicy.shell(851f, 880f, null, false, hideNavigation = true))
        val hinge = BrinkFold(vertical = true, start = 420f, end = 432f)
        assertEquals(BrinkShellLayout(BrinkNavigation.Bottom), BrinkAdaptivePolicy.shell(852f, 880f, hinge, false, hideNavigation = true))
    }
}
