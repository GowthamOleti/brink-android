package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsArchivePolicy
import org.junit.Assert.*
import org.junit.Test

class PocketCastsArchivePolicyTest {
    private fun eligible(now: Long = 200, protected: Boolean = false, liked: Boolean = false,
        includeLiked: Boolean = false, played: Long = -1, inactive: Long = -1,
        completed: Boolean = true, completedAt: Long = 100, activity: Long = 100,
        excluded: Boolean = false, limit: Boolean = false, interaction: Long = 0) = PocketCastsArchivePolicy.eligible(
            now, false, protected, liked, includeLiked, completed, completedAt, played, inactive, activity, excluded, limit, interaction)
    @Test fun neverAndStrictAgeBoundariesPreserveNewlyImportedOldEpisodes() {
        assertFalse(eligible())
        assertFalse(eligible(played = 100)); assertTrue(eligible(now = 201, played = 100))
        assertFalse(eligible(inactive = 100)); assertTrue(eligible(now = 201, inactive = 100))
        assertFalse(eligible(now = 200, inactive = 0, activity = 200))
        assertTrue(eligible(played = 0)); assertFalse(eligible(played = 0, completed = false))
    }
    @Test fun explicitUnarchiveNeedsNewCompletionAndRestartsDelayedGracePeriod() {
        assertFalse(eligible(played = 0, completedAt = 100, interaction = 100))
        assertFalse(eligible(played = 0, completedAt = 100, interaction = 101))
        assertTrue(eligible(played = 0, completedAt = 102, interaction = 101))
        assertFalse(eligible(now = 200, played = 100, completedAt = 50, interaction = 100))
        assertTrue(eligible(now = 201, played = 100, completedAt = 50, interaction = 100))
    }
    @Test fun queueBookmarkAndLikedProtectionPrecedeEveryAutomaticReason() {
        assertFalse(eligible(protected = true, played = 0, inactive = 0, limit = true))
        assertFalse(eligible(liked = true, played = 0, limit = true))
        assertTrue(eligible(liked = true, includeLiked = true, played = 0))
        assertFalse(eligible(excluded = true, limit = true))
        assertTrue(eligible(excluded = true, played = 0, limit = true))
    }
}
