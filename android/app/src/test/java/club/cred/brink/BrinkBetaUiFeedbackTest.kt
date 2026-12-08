package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkBetaUiFeedbackTest {
    @Test fun groupedQueuePopupClearsTheTitleAndStaysAboveTheBottomInset() {
        assertEquals(500, brinkGroupedMenuTop(120, 500, 1200, 410, 36))
        assertEquals(650, brinkGroupedMenuTop(650, 500, 1200, 410, 36))
        assertEquals(754, brinkGroupedMenuTop(880, 500, 1200, 410, 36))
    }

    @Test fun queueSortDisablesWhileTheCurrentQueryHasTerms() {
        assertTrue(BrinkQueueSearch("  ").canSort(2))
        assertFalse(BrinkQueueSearch("kare").canSort(2))
        assertFalse(BrinkQueueSearch("").canSort(1))
    }

    @Test fun downloadConfirmationOutlineAndTextRemainDistinctInBothThemes() {
        assertTrue(BrinkNotice.text(R.string.brink_msg_download_added_cb2f53).downloadAdded())
        assertTrue(BrinkNotice.text(R.string.brink_msg_download_added_using_mobile_data_if_need_2da577).downloadAdded())
        assertFalse(BrinkNotice.text(R.string.brink_msg_couldn_t_start_this_download_now_check_w_dd21ac).downloadAdded())
        listOf(Color.Black, Color.White).forEach { surface ->
            val palette = brinkDownloadSnackbarColors(surface)
            assertTrue(BrinkArtworkTones.contrast(palette.container, palette.ink) >= 7f)
            assertTrue(BrinkArtworkTones.contrast(palette.container, palette.outline) >= 3f)
        }
    }

    @Test fun onlySavedFoldersOfferDeleteWhileGenreFoldersCanStillBeEdited() {
        val genre = BrinkLibraryFolder("genre:News", "News", emptyList())
        val saved = BrinkLibraryFolder("saved:news", "News", emptyList(), BrinkFolder("news", "News"))
        assertTrue(genre.canEdit)
        assertFalse(genre.canDelete)
        assertTrue(saved.canEdit)
        assertTrue(saved.canDelete)
    }

    @Test fun clipPreviewUiFollowsBufferingPlaybackAndEndWithoutGuessingAtReadiness() {
        assertEquals(BrinkClipPreviewState.Preparing, brinkClipPreviewState(Player.STATE_BUFFERING, false))
        assertNull(brinkClipPreviewState(Player.STATE_READY, false))
        assertEquals(BrinkClipPreviewState.Playing, brinkClipPreviewState(Player.STATE_READY, true))
        assertEquals(BrinkClipPreviewState.Idle, brinkClipPreviewState(Player.STATE_ENDED, false))
        assertTrue(BrinkClipPreviewState.Preparing.active)
        assertTrue(BrinkClipPreviewState.Playing.active)
        assertFalse(BrinkClipPreviewState.Failed.active)
    }
}
