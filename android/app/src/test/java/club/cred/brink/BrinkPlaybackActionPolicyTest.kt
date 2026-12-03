package club.cred.brink

import androidx.media3.common.PlaybackException
import org.junit.Assert.*
import org.junit.Test

class BrinkPlaybackActionPolicyTest {
    @Test fun explicitBookmarkOrTimestampWinsEvenForCompletedOrEndedEpisode() {
        assertEquals(295_000L, BrinkPlaybackActionPolicy.requestedPosition(295_000L, replaying = true))
        assertEquals(0L, BrinkPlaybackActionPolicy.requestedPosition(0L, replaying = true))
    }
    @Test fun ordinaryCompletedEpisodeRestartsWhileUnfinishedEpisodeKeepsItsResumePolicy() {
        assertEquals(0L, BrinkPlaybackActionPolicy.requestedPosition(null, replaying = true))
        assertNull(BrinkPlaybackActionPolicy.requestedPosition(null, replaying = false))
    }
    @Test fun retryKeepsNativePositionIncludingAnIntentionalSeekToZero() {
        assertEquals(295_000L, BrinkPlaybackActionPolicy.retryPosition(295_000L, 280_000L))
        assertEquals(0L, BrinkPlaybackActionPolicy.retryPosition(0L, 280_000L))
        assertEquals(280_000L, BrinkPlaybackActionPolicy.retryPosition(-1L, 280_000L))
    }
    @Test fun failedPlaybackAndExplicitStartDoNotTriggerReplayOrResumeRewind() {
        assertTrue(BrinkPlaybackActionPolicy.shouldApplyResumePolicy(explicitStart = false, failed = false))
        assertFalse(BrinkPlaybackActionPolicy.shouldApplyResumePolicy(explicitStart = false, failed = true))
        assertFalse(BrinkPlaybackActionPolicy.shouldApplyResumePolicy(explicitStart = true, failed = false))
    }
    @Test fun playbackErrorsDescribeRecoverableSourceFailuresWithoutExposingRawProviderErrors() {
        val network = BrinkPlaybackActionPolicy.errorMessage(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        val missing = BrinkPlaybackActionPolicy.errorMessage(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        assertEquals(R.string.brink_ui2_playback_error_network, network); assertEquals(R.string.brink_ui2_playback_error_missing, missing)
        assertNotEquals(network, missing)
    }
    @Test fun anInterruptedEpisodeStaysInUpNextOnlyWhenItIsGenuinelyHalfListened() {
        val hour = 3_600_000L
        assertTrue(BrinkPlaybackActionPolicy.keepsInterrupted(20 * 60_000L, hour, completed = false))
        assertFalse("barely started", BrinkPlaybackActionPolicy.keepsInterrupted(10_000L, hour, completed = false))
        assertFalse("all but finished", BrinkPlaybackActionPolicy.keepsInterrupted(hour - 30_000L, hour, completed = false))
        assertFalse("already played", BrinkPlaybackActionPolicy.keepsInterrupted(20 * 60_000L, hour, completed = true))
        assertTrue("unknown length", BrinkPlaybackActionPolicy.keepsInterrupted(5 * 60_000L, 0L, completed = false))
    }
}
