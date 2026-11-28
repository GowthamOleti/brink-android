package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkAdaptiveLayoutTest {
    @Test fun navigationAdaptsToTheWindowInBothDimensions() {
        assertEquals(BrinkNavigation.Bottom, BrinkAdaptivePolicy.shell(599f, 900f, null, false).navigation)
        assertEquals(BrinkNavigation.Rail, BrinkAdaptivePolicy.shell(600f, 900f, null, false).navigation)
        assertEquals(BrinkNavigation.Rail, BrinkAdaptivePolicy.shell(1100f, 390f, null, false).navigation)
        assertEquals(BrinkNavigation.Sidebar, BrinkAdaptivePolicy.shell(840f, 480f, null, false).navigation)
    }

    @Test fun settingsUsesTwoPanesOnlyWhenTheContentWindowCanFitBoth() {
        assertEquals(false, BrinkAdaptivePolicy.settingsTwoPane(759f, 720f))
        assertEquals(false, BrinkAdaptivePolicy.settingsTwoPane(960f, 419f))
        assertEquals(true, BrinkAdaptivePolicy.settingsTwoPane(760f, 420f))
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
}
