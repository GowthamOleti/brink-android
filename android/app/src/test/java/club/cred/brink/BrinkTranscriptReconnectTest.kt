package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkTranscriptReconnectTest {
    private val episodeId = "episode"
    private val missingOffline = BrinkState(transcriptEpisodeId = episodeId, transcriptOfflineMiss = true)

    @Test fun missingOfflineTranscriptRetriesOnlyWhenTheConnectionIsValidated() {
        assertFalse(brinkTranscriptNeedsReconnect(missingOffline, episodeId, null))
        assertFalse(brinkTranscriptNeedsReconnect(missingOffline, episodeId, false))
        assertTrue(brinkTranscriptNeedsReconnect(missingOffline, episodeId, true))
    }

    @Test fun reconnectDoesNotReplaceTheWrongEpisodeCachedTextOrAnInFlightLoad() {
        assertFalse(brinkTranscriptNeedsReconnect(missingOffline, "another", true))
        val cached = missingOffline.copy(transcript = listOf(TranscriptCue(0, 0, "Saved text")))
        assertFalse(brinkTranscriptNeedsReconnect(cached, episodeId, true))
        assertFalse(brinkTranscriptNeedsReconnect(missingOffline.copy(transcriptLoading = true), episodeId, true))
    }

    @Test fun aCompletedOnlineMissDoesNotPollTheCatalog() {
        assertFalse(brinkTranscriptNeedsReconnect(missingOffline.copy(transcriptOfflineMiss = false), episodeId, true))
    }
}
