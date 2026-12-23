package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkEpisodeFeaturePolicyTest {
    private fun episode(id: String = "episode") = Episode(id, "show", "Episode", "Show", "", "https://example.invalid/audio.mp3", 60, "", 0)
    private val cue = TranscriptCue(0, 1000, "Publisher transcript")

    @Test fun completedTabIncludesEveryCompletedItemEvenWhenAutoArchiveHasHiddenItElsewhere() {
        val completed = setOf("played", "played-archived")
        val archived = setOf("played-archived", "unplayed-archived")
        val all = listOf("played", "played-archived", "unplayed-archived", "unplayed")
        fun filtered(filter: String) = all.filter { BrinkShowEpisodeFilter.includes(filter, it, completed, archived, emptySet()) }
        assertEquals(listOf("played", "played-archived"), filtered("Completed"))
        assertEquals(listOf("played-archived", "unplayed-archived"), filtered("Archived"))
        assertEquals(listOf("unplayed"), filtered("Episodes"))
        assertEquals(filtered("Episodes"), filtered("Unknown filter"))
    }

    @Test fun likedCompletedItemsRemainVisibleWhileArchivedAndCompletedItemsNeverCountAsInProgress() {
        val completed = setOf("played")
        val archived = setOf("archived")
        val liked = setOf("played", "archived", "started")
        assertTrue(BrinkShowEpisodeFilter.includes("Liked", "played", completed, archived, liked))
        assertFalse(BrinkShowEpisodeFilter.includes("Liked", "archived", completed, archived, liked))
        assertFalse(BrinkShowEpisodeFilter.includes("In progress", "played", completed, archived, liked, 10_000))
        assertFalse(BrinkShowEpisodeFilter.includes("In progress", "archived", completed, archived, liked, 10_000))
        assertFalse(BrinkShowEpisodeFilter.includes("In progress", "started", completed, archived, liked, 0))
        assertFalse(BrinkShowEpisodeFilter.includes("In progress", "started", completed, archived, liked, -1))
        assertTrue(BrinkShowEpisodeFilter.includes("In progress", "started", completed, archived, liked, 1))
    }

    @Test fun transcriptRequiresADeclaredNonblankSourceOrCuesForThisExactEpisode() {
        val current = episode()
        assertFalse(BrinkPlayerFeatureAvailability.transcript(current, BrinkState()))
        assertFalse(BrinkPlayerFeatureAvailability.transcript(current.copy(transcriptUrls = listOf("", "  ")), BrinkState()))
        val loadedOtherEpisodeInSameShow = BrinkState(current = episode("other"), transcriptEpisodeId = "other", transcript = listOf(cue))
        assertFalse(BrinkPlayerFeatureAvailability.transcript(current, loadedOtherEpisodeInSameShow))
        assertFalse(BrinkPlayerFeatureAvailability.transcript(current, BrinkState(transcript = listOf(cue))))
        assertTrue(BrinkPlayerFeatureAvailability.transcript(current, BrinkState(transcriptEpisodeId = current.id, transcript = listOf(cue))))
        assertTrue(BrinkPlayerFeatureAvailability.transcript(current.copy(transcriptUrls = listOf("https://example.invalid/transcript.vtt")),
            BrinkState(transcriptEpisodeId = current.id, transcriptError = R.string.brink_ui2_transcript_failed, transcript = emptyList())))
    }

    @Test fun chaptersReloadOnChangedFeedLinkOrReconnectAfterFailure() {
        val current = episode().copy(chaptersUrl = "https://example.invalid/new.json")
        val loaded = BrinkState(chaptersEpisodeId = current.id)
        val failed = loaded.copy(chaptersError = R.string.brink_ui2_chapters_failed)
        assertTrue(shouldLoadChapters(current, loaded, "", false))
        assertFalse(shouldLoadChapters(current, loaded, current.chaptersUrl, true))
        assertFalse(shouldLoadChapters(current, failed, current.chaptersUrl, false))
        assertTrue(shouldLoadChapters(current, failed, current.chaptersUrl, true))
        assertFalse(shouldLoadChapters(current, failed.copy(chaptersLoading = true), current.chaptersUrl, true))
    }

    @Test fun chaptersSupportInlineParsedAndDeclaredRemoteSourcesWithoutLeakingOtherEpisodeData() {
        val current = episode()
        assertFalse(BrinkPlayerFeatureAvailability.chapters(current, BrinkState()))
        assertFalse(BrinkPlayerFeatureAvailability.chapters(current.copy(chaptersUrl = "  "), BrinkState()))
        assertFalse(BrinkPlayerFeatureAvailability.chapters(current,
            BrinkState(current = episode("other"), chaptersEpisodeId = "other", chapters = listOf(Chapter(0, "Other episode")))))
        assertTrue(BrinkPlayerFeatureAvailability.chapters(current.copy(chapters = listOf(Chapter(0, "Introduction"))), BrinkState()))
        assertTrue(BrinkPlayerFeatureAvailability.chapters(current,
            BrinkState(chaptersEpisodeId = current.id, chapters = listOf(Chapter(10_000, "Parsed timestamp")))))
        assertTrue(BrinkPlayerFeatureAvailability.chapters(current.copy(chaptersUrl = "https://example.invalid/chapters.json"),
            BrinkState(chaptersEpisodeId = current.id, chaptersError = R.string.brink_ui2_chapters_failed)))
    }

    @Test fun invalidChapterPositionsDoNotAdvertiseChaptersAndUnrelatedPlaybackDurationIsIgnored() {
        val current = episode()
        assertFalse(BrinkPlayerFeatureAvailability.chapters(current.copy(chapters = listOf(Chapter(-1, "Invalid"), Chapter(60_000, "Past end"))), BrinkState()))
        assertTrue(BrinkPlayerFeatureAvailability.chapters(current.copy(chapters = listOf(Chapter(30_000, "Valid"))),
            BrinkState(current = episode("other"), durationMs = 1000)))
        assertFalse(BrinkPlayerFeatureAvailability.chapters(current,
            BrinkState(current = current, durationMs = 1000, chaptersEpisodeId = current.id, chapters = listOf(Chapter(1000, "At end")))))
    }

    @Test fun latePlusAccessPreparesThePlayingEpisodeOnce() {
        val gate = BrinkTranscriptPreparationGate()
        val settings = BrinkTranscriptSettings()
        val locked = BrinkTranscriptPreparation.resolve(false, settings, true, false)
        val unlocked = BrinkTranscriptPreparation.resolve(true, settings, true, false)
        assertFalse(gate.begin("a", locked))
        assertTrue(gate.begin("a", unlocked))
        assertFalse(gate.begin(null, unlocked))
        assertFalse(gate.begin("a", unlocked))
        assertTrue(gate.begin("b", unlocked))
        assertFalse(gate.begin("c", BrinkTranscriptPreparation.resolve(true, settings.copy(prepareDuringPlayback = false), true, false)))
    }

    @Test fun cachedLookupCanRetryWhenTheAllowedNetworkReturns() {
        val gate = BrinkTranscriptPreparationGate()
        val settings = BrinkTranscriptSettings(wifiOnly = true)
        fun access(online: Boolean, metered: Boolean) = BrinkTranscriptPreparation.resolve(true, settings, online, metered)
        assertTrue(gate.begin("a", access(false, false)))
        assertFalse(gate.begin("a", access(true, true)))
        assertTrue(gate.begin("a", access(true, false)))
        assertFalse(gate.begin("a", access(true, false)))
        assertFalse(gate.begin("a", access(false, false)))
        assertTrue(gate.begin("a", access(true, false)))
        assertFalse(gate.begin("a", BrinkTranscriptPreparation.resolve(true, settings.copy(cloud = false), true, false)))
        assertTrue(gate.begin("a", access(true, false)))
    }
}
