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
            BrinkQueueListeningTime.estimate(rows, resumes, setOf("played"), 1.5f, shows, adjust = true))
    }

    @Test fun estimateFollowsTheAdjustRemainingTimeSettingLikeThePlayer() {
        val rows = listOf(BrinkQueueDuration("episode", "show", 4_055_000))
        // 1:07:35 of audio: audio time with the setting off, 56 minutes at 1.2× with it on.
        assertEquals(BrinkQueueListeningEstimate(4_055_000, 1),
            BrinkQueueListeningTime.estimate(rows, emptyMap(), emptySet(), 1.2f, emptyMap(), adjust = false))
        assertEquals(BrinkQueueListeningEstimate(3_379_166, 1),
            BrinkQueueListeningTime.estimate(rows, emptyMap(), emptySet(), 1.2f, emptyMap(), adjust = true))
        // The player's label uses the same helper with the same setting.
        assertEquals(4_055_000L, BrinkPlaybackTimeDisplay.remaining(0, 4_055_000, 1.2f, BrinkPlaybackSettings(adjustRemainingTime = false)))
        assertEquals(3_379_166L, BrinkPlaybackTimeDisplay.remaining(0, 4_055_000, 1.2f, BrinkPlaybackSettings(adjustRemainingTime = true)))
    }

    @Test fun timeFilterPreservesOrderAndUsesActualListeningTime() {
        val rows = listOf(
            BrinkQueueDuration("started", "normal", 1_800_000),
            BrinkQueueDuration("unknown", "normal", 0),
            BrinkQueueDuration("over", "normal", 900_001),
            BrinkQueueDuration("played", "normal", 1_800_000),
            BrinkQueueDuration("fast", "custom", 1_800_000),
        )
        val resumes = listOf("started", "played").associateWith { ListeningEntry(it, 900_000, 0, 0) }
        val shows = mapOf("custom" to BrinkShowPreferences(customPlayback = true, speed = 2f))
        assertEquals(listOf("started", "fast"),
            BrinkQueueListeningTime.fitting(rows, 15, resumes, setOf("played"), 1f, shows))
        assertEquals(listOf("started", "over", "played", "fast"),
            BrinkQueueListeningTime.fitting(rows, 15, resumes, setOf("played"), 2f, shows))
    }
}
