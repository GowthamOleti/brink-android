package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkNavDirectionPolicyTest {
    @Test fun categoryShowAllReturnsThroughChartToDiscover() {
        val policy = BrinkNavDirectionPolicy(BrinkTab.Search.route)
        assertEquals(BrinkNavDirection.Forward, policy.navigate("chart:1318"))
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:one"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("chart:1318"))
        assertEquals(BrinkNavDirection.Back, policy.navigate(BrinkTab.Search.route))
    }

    @Test fun networkDirectoryReturnsThroughGridToDiscover() {
        val policy = BrinkNavDirectionPolicy(BrinkTab.Search.route)
        assertEquals(BrinkNavDirection.Forward, policy.navigate("networks"))
        assertEquals(BrinkNavDirection.Forward, policy.navigate("network:ted"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("networks"))
        assertEquals(BrinkNavDirection.Back, policy.navigate(BrinkTab.Search.route))
    }

    @Test fun networkIsBetweenDiscoverAndItsShows() {
        val policy = BrinkNavDirectionPolicy(BrinkTab.Search.route)
        assertEquals(BrinkNavDirection.Forward, policy.navigate("network:npr"))
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:one"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("network:npr"))
        assertEquals(BrinkNavDirection.Back, policy.navigate(BrinkTab.Search.route))
    }

    @Test fun showReturnsThroughScheduleToEitherOrigin() {
        for (origin in listOf("tab:0", "profile")) {
            val policy = BrinkNavDirectionPolicy(origin)
            assertEquals(BrinkNavDirection.Forward, policy.navigate("schedule"))
            assertEquals(BrinkNavDirection.Forward, policy.navigate("show:one"))
            assertEquals(BrinkNavDirection.Back, policy.navigate("schedule"))
            assertEquals(BrinkNavDirection.Back, policy.navigate(origin))
        }
    }

    @Test fun queueAndPlaylistsHaveDistinctIconsAtTheSameSize() {
        val queue = BrinkTab.UpNext.navigationIcon
        val playlists = BrinkTab.Playlists.navigationIcon
        assertNotEquals(queue, playlists)
        assertEquals(queue.defaultWidth, playlists.defaultWidth)
        assertEquals(queue.defaultHeight, playlists.defaultHeight)
        assertSame(queue, BrinkSettingsCategory.UpNext.icon)
    }

    @Test fun playlistsSitsBetweenUpNextAndLibraryWithoutChangingSavedTabIds() {
        assertEquals(listOf(0, 1, 5, 2, 3), BrinkTab.primary.map { it.id })
        assertEquals(BrinkTab.Profile, BrinkTab.fromId(4))
        val policy = BrinkNavDirectionPolicy(BrinkTab.UpNext.route)
        assertEquals(BrinkNavDirection.Forward, policy.navigate(BrinkTab.Playlists.route))
        assertEquals(BrinkNavDirection.Forward, policy.navigate(BrinkTab.Library.route))
        assertEquals(BrinkNavDirection.Back, policy.navigate(BrinkTab.Playlists.route))
    }

    @Test fun sameDepthSettingsReturnRecognizesShowAncestorAndDiscardsPoppedBranch() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:one"))
        assertEquals(BrinkNavDirection.Forward, policy.navigate("settings"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("show:one"))
        assertEquals(listOf("tab:0", "show:one"), policy.snapshot())
        // Settings was popped: reopening it is a fresh forward transition.
        assertEquals(BrinkNavDirection.Forward, policy.navigate("settings"))
    }
    @Test fun tabOrderOverridesVisitHistoryForBothPreviouslyVisitedAndNewTabs() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        assertEquals(BrinkNavDirection.Forward, policy.navigate("tab:3"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:1"))
        // Tab 3 is an ancestor but lies to the right of tab 1.
        assertEquals(BrinkNavDirection.Forward, policy.navigate("tab:3"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:0"))
    }
    @Test fun newSiblingIsForwardWhileNestedAndUnknownAncestorReturnsAreBack() {
        val policy = BrinkNavDirectionPolicy("tab:1")
        policy.navigate("collection:bookmarks")
        policy.navigate("show:one")
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:two"))
        policy.navigate("episode:two")
        assertEquals(BrinkNavDirection.Back, policy.navigate("collection:bookmarks"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:4"))
    }
    @Test fun changingRootDiscardsOldDetailAncestryWithoutAffectingFutureTabDirection() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        policy.navigate("show:one"); policy.navigate("settings")
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:2"))
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:one"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:2"))
        assertEquals(BrinkNavDirection.Back, policy.navigate("tab:0"))
    }
    @Test fun rapidReversalRetainsCapturedDirectionAndDoesNotAccumulateDuplicateEntries() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        val forward = BrinkNavDestination("show:one", policy.navigate("show:one"))
        val back = BrinkNavDestination("tab:0", policy.navigate("tab:0"))
        val reopened = BrinkNavDestination("show:one", policy.navigate("show:one"))
        assertEquals(BrinkNavDirection.Forward, forward.direction)
        assertEquals(BrinkNavDirection.Back, back.direction)
        assertEquals(BrinkNavDirection.Forward, reopened.direction)
        repeat(100) { assertEquals(BrinkNavDirection.None, policy.navigate("show:one")) }
        assertEquals(listOf("tab:0", "show:one"), policy.snapshot())
    }
    @Test fun historyRemainsBoundedWithoutTreatingAnEvictedSiblingAsABackAction() {
        val policy = BrinkNavDirectionPolicy()
        repeat(100) { policy.navigate("show:$it") }
        assertEquals(16, policy.snapshot().size)
        assertEquals("show:84", policy.snapshot().first())
        assertEquals(BrinkNavDirection.Forward, policy.navigate("show:0"))
        assertEquals(16, policy.snapshot().size)
        assertEquals(BrinkNavDirection.Back, policy.navigate("show:98"))
        assertEquals(listOf("show:85", "show:86", "show:87", "show:88", "show:89", "show:90", "show:91", "show:92", "show:93", "show:94", "show:95", "show:96", "show:97", "show:98"), policy.snapshot())
    }
    @Test fun restoringSavedHistoryKeepsSameDepthBackDirection() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        policy.navigate("show:one"); policy.navigate("settings")
        val restored = BrinkNavDirectionPolicy.restore(policy.snapshot())
        assertEquals(BrinkNavDirection.Back, restored.navigate("show:one"))
        assertEquals(listOf("tab:0", "show:one"), restored.snapshot())
    }
    @Test fun rtlMirrorsForwardAndBackWithoutChangingLogicalNavigation() {
        val policy = BrinkNavDirectionPolicy("tab:0")
        val forward = policy.navigate("show:one")
        val back = policy.navigate("tab:0")
        assertEquals(1, forward.physicalSign(false)); assertEquals(-1, forward.physicalSign(true))
        assertEquals(-1, back.physicalSign(false)); assertEquals(1, back.physicalSign(true))
        assertEquals(0, BrinkNavDirection.None.physicalSign(true))
    }
}
