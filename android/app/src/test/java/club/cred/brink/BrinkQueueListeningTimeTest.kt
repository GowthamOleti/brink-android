package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkQueueListeningTimeTest {
    @Test fun estimateUsesResumeAndPerShowSpeedAndCountsCompletedEpisodesAsReplays() {
        val rows = listOf(
            BrinkQueueDuration("started", "global", 120_000),
            BrinkQueueDuration("played", "fast", 120_000),
            BrinkQueueDuration("unknown", "fast", 0),
        )
        val resumes = mapOf("started" to ListeningEntry("started", 30_000, 0, 0),
            "played" to ListeningEntry("played", 120_000, 0, 0))
        val shows = mapOf("fast" to BrinkShowPreferences(customPlayback = true, speed = 2f))
        assertEquals(BrinkQueueListeningEstimate(120_000, 2),
            BrinkQueueListeningTime.estimate(rows, resumes, setOf("played"), 1.5f, shows))
    }
}
