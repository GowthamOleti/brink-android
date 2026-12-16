package club.cred.brink.tv

import club.cred.brink.BrinkPlaybackSettings
import club.cred.brink.BrinkShowPreferences
import club.cred.brink.BrinkState
import club.cred.brink.Episode
import club.cred.brink.ListeningEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkTvListeningTest {
    @Test fun speedChangesTheEstimateButKeepsTheMediaPosition() {
        val episode = Episode("ep", "show", "Title", "Show", "", "https://example.com/audio.mp3", 600, "", 0)
        val state = BrinkState(resumes = mapOf("ep" to ListeningEntry("ep", 120_000, 0, 1)),
            playbackSettings = BrinkPlaybackSettings(speed = 1.5f, adjustRemainingTime = true),
            showPreferences = mapOf("show" to BrinkShowPreferences(customPlayback = true, speed = 2f)))
        assertEquals("4 min left", episodeStatus(episode, state))
        assertEquals("8 min left", episodeStatus(episode, state.copy(playbackSettings = BrinkPlaybackSettings())))
        assertEquals("Resume at 2:00", episodeStatus(episode.copy(durationSeconds = 0), state))
        assertEquals("Played", episodeStatus(episode, state.copy(completed = setOf("ep"))))
        assertEquals(0.2f, progressOf(episode, state)!!, 0.001f)
    }
}
