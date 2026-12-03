package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Notices resolve to the English the snackbar showed before they moved into resources. */
@RunWith(RobolectricTestRunner::class)
class BrinkNoticeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun countsAndOptionalClausesReadNaturally() {
        assertEquals("1 episode archived", brinkBulkSummary(BrinkBulkAction.Archive, 1).resolve(app))
        assertEquals("3 episodes archived · 2 skipped or unavailable",
            (brinkBulkSummary(BrinkBulkAction.Archive, 3) + BrinkNotice.plural(R.plurals.brink_msg_skipped_or_unavailable_6a59ba, 2)).resolve(app))
        assertEquals("None of these had a download to remove", brinkBulkSummary(BrinkBulkAction.RemoveDownloads, 0).resolve(app))
        assertEquals("Updated 1 of 4 shows · 2 already refreshing · Retry unavailable shows", BrinkShowLoadingPolicy.refreshSummary(4, 1, 2, 0).resolve(app))
        assertEquals("Updated 0 of 1 show · 1 has no publisher feed", BrinkShowLoadingPolicy.refreshSummary(1, 0, 0, 1).resolve(app))
    }

    @Test fun argumentsThatAreNoticePartsResolveInsideTheSentence() {
        val imported = BrinkNotice.text(R.string.brink_msg_iphone_library_imported_and_c4c60b,
            BrinkNotice.Plural(R.plurals.brink_msg_shows_6d8dbb, 3), BrinkNotice.Plural(R.plurals.brink_msg_playlists_35311e, 1),
            BrinkNotice.Plural(R.plurals.brink_msg_bookmarks_03c6f2, 0))
        assertEquals("iPhone library imported: 3 shows, 1 playlist and 0 bookmarks", imported.resolve(app))
        assertEquals("Already in the playlist",
            BrinkNotice.text(R.string.brink_msg_already_in_2ba27c, BrinkNotice.Text(R.string.brink_msg_the_playlist_0bed1e)).resolve(app))
        assertEquals("Saved 2 episodes to “Commute”", BrinkNotice.plural(R.plurals.brink_msg_saved_episodes_to_31dd81, 2, 2, "Commute").resolve(app))
    }
}
