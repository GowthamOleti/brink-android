package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class BrinkPlaybackContinuityTest {
    private fun episode(id: String, date: Long = 1, title: String = id, season: Int? = null) =
        Episode(id, "show", title, "Show", "", "https://example.com/$id.mp3", 60, "", 0,
            publishedAt = date, detailsLoaded = false, seasonNumber = season)
    private fun loader(rows: List<Episode>) = { offset: Int, limit: Int ->
        val page = rows.drop(offset).take(limit)
        BrinkEpisodePreviewPage(page, offset + page.size, rows.size, 7)
    }

    @Test fun rewindOnResumeUsesTheIphoneBandsAndDefaults() {
        assertEquals(10_000, BrinkIntelligentResumption.rewindMs(1_000))
        assertEquals(10_000, BrinkIntelligentResumption.rewindMs(30 * 60_000L - 1))
        assertEquals(30_000, BrinkIntelligentResumption.rewindMs(30 * 60_000L))
        assertEquals(30_000, BrinkIntelligentResumption.rewindMs(24 * 60 * 60_000L))
        assertEquals(120_000, BrinkIntelligentResumption.rewindMs(24 * 60 * 60_000L + 1))
        assertEquals(0, BrinkIntelligentResumption.rewindMs(-1))
    }

    @Test fun rewindOnResumeFollowsTheChosenAmounts() {
        val chosen = BrinkPlaybackSettings(resumeRewindShortSeconds = 0, resumeRewindLongerSeconds = 15, resumeRewindDaySeconds = 300)
        assertEquals(0, BrinkIntelligentResumption.rewindMs(60_000, chosen))
        assertEquals(15_000, BrinkIntelligentResumption.rewindMs(2 * 60 * 60_000L, chosen))
        assertEquals(300_000, BrinkIntelligentResumption.rewindMs(3 * 24 * 60 * 60_000L, chosen))
        assertEquals(120_000, BrinkIntelligentResumption.resumePosition(BrinkPauseRecord("a", 120_000, 0), "a", 120_000, 60_000, settings = chosen))
    }

    @Test fun intelligentResumptionOnlyAppliesToTheUnmovedPausedEpisode() {
        val record = BrinkPauseRecord("a", 120_000, 1_000)
        val day = 1_000 + 25 * 60 * 60_000L
        assertEquals(0, BrinkIntelligentResumption.resumePosition(record, "a", 120_000, day))
        assertEquals(90_000, BrinkIntelligentResumption.resumePosition(record, "a", 120_000, 1_000 + 60 * 60_000L))
        assertEquals(120_000, BrinkIntelligentResumption.resumePosition(record, "b", 120_000, day))
        assertEquals(60_000, BrinkIntelligentResumption.resumePosition(record, "a", 60_000, day)) // seeked after pause
        assertEquals(120_500, BrinkIntelligentResumption.resumePosition(record, "a", 120_500, day, soughtSincePause = true))
        assertEquals(120_000, BrinkIntelligentResumption.resumePosition(record, "a", 120_000, day, soughtSincePause = true))
        assertEquals(120_000, BrinkIntelligentResumption.resumePosition(record, "a", 120_000, 500)) // clock went backwards
        assertEquals(0, BrinkIntelligentResumption.resumePosition(BrinkPauseRecord("a", 5_000, 0), "a", 5_000, day))
        assertEquals(120_000, BrinkIntelligentResumption.resumePosition(null, "a", 120_000, day))
    }

    @Test fun shufflePicksOnlyAmongPendingRowsAndNeedsAChoice() {
        assertNull(BrinkShufflePolicy.pick(0, 2))
        assertNull(BrinkShufflePolicy.pick(-1, 5))
        repeat(200) { seed ->
            val picked = requireNotNull(BrinkShufflePolicy.pick(2, 8, Random(seed)))
            assertTrue(picked in 3..7)
        }
        assertEquals(setOf(1, 2, 3), (0 until 300).mapNotNull { BrinkShufflePolicy.pick(0, 4, Random(it)) }.toSet())
    }

    @Test fun autoPlaySourceRoundTripsAndRejectsMalformedValues() {
        listOf(BrinkAutoPlaySource.None, BrinkAutoPlaySource.Downloads, BrinkAutoPlaySource.Liked,
            BrinkAutoPlaySource.Show("feed:with:colons"), BrinkAutoPlaySource.Playlist("p1"), BrinkAutoPlaySource.Smart("s1")).forEach {
            assertEquals(it, BrinkAutoPlaySource.decode(it.encode()))
        }
        assertEquals(BrinkAutoPlaySource.None, BrinkAutoPlaySource.decode(null))
        assertEquals(BrinkAutoPlaySource.None, BrinkAutoPlaySource.decode("show:"))
        assertEquals(BrinkAutoPlaySource.None, BrinkAutoPlaySource.decode("unknown:x"))
        assertEquals(BrinkAutoPlaySource.Downloads, BrinkAutoPlaySource.forCollection("Downloads"))
        assertEquals(BrinkAutoPlaySource.None, BrinkAutoPlaySource.forCollection("History"))
    }

    @Test fun nextInOrderContinuesAfterCurrentThenWraps() {
        val order = listOf("a", "b", "c", "d")
        assertEquals("c", BrinkAutoPlayPolicy.nextInOrder(order, "b") { it != "x" })
        assertEquals("d", BrinkAutoPlayPolicy.nextInOrder(order, "b") { it != "c" })
        assertEquals("a", BrinkAutoPlayPolicy.nextInOrder(order, "d") { true })
        assertEquals("a", BrinkAutoPlayPolicy.nextInOrder(order, "missing") { true })
        assertNull(BrinkAutoPlayPolicy.nextInOrder(listOf("a"), "a") { true })
        assertNull(BrinkAutoPlayPolicy.nextInOrder(order, "a") { false })
    }

    @Test fun showContinuationUsesTheShowOrderAndKeepsTheFinishedEpisodesPlace() {
        val rows = listOf(episode("new", 30), episode("mid", 20), episode("old", 10))
        val newest = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Newest)
        val finishedMid = BrinkShowEpisodeQueryContext(completed = setOf("mid"))
        assertEquals("old", BrinkShowEpisodeQueries.nextEpisode(newest, finishedMid, "mid", loader(rows))?.id)
        val oldest = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Oldest)
        assertEquals("new", BrinkShowEpisodeQueries.nextEpisode(oldest, finishedMid, "mid", loader(rows))?.id)
        // Wrap to the first unplayed episode after the end of the list.
        val finishedOld = BrinkShowEpisodeQueryContext(completed = setOf("old"))
        assertEquals("new", BrinkShowEpisodeQueries.nextEpisode(newest, finishedOld, "old", loader(rows))?.id)
        // Unplayed grouping must not push the just-finished episode into the Completed group.
        val grouped = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Newest, BrinkShowEpisodeGrouping.Unplayed)
        assertEquals("old", BrinkShowEpisodeQueries.nextEpisode(grouped, finishedMid, "mid", loader(rows))?.id)
        // Archived and completed episodes are never chosen.
        val skip = BrinkShowEpisodeQueryContext(completed = setOf("new", "mid"), archived = setOf("old"))
        assertNull(BrinkShowEpisodeQueries.nextEpisode(newest, skip, "mid", loader(rows)))
    }

    @Test fun showContinuationRejectsCatalogueChangesBetweenPasses() {
        var generation = 1L
        val changing = { offset: Int, limit: Int ->
            val rows = listOf(episode("a", 2), episode("b", 1))
            BrinkEpisodePreviewPage(rows.drop(offset).take(limit), rows.size, rows.size, generation++)
        }
        assertTrue(runCatching { BrinkShowEpisodeQueries.nextEpisode(BrinkShowDisplaySettings(), BrinkShowEpisodeQueryContext(), "a", changing) }.isFailure)
    }

    @Test fun audioFocusModesMapToMedia3Behaviour() {
        assertTrue(BrinkAudioFocusPolicy.media3HandlesFocus(BrinkPlayOverNotifications.Never))
        assertTrue(BrinkAudioFocusPolicy.media3HandlesFocus(BrinkPlayOverNotifications.Duck))
        assertFalse(BrinkAudioFocusPolicy.media3HandlesFocus(BrinkPlayOverNotifications.Always))
        assertEquals(androidx.media3.common.C.AUDIO_CONTENT_TYPE_SPEECH, BrinkAudioFocusPolicy.attributes(BrinkPlayOverNotifications.Never).contentType)
        assertEquals(androidx.media3.common.C.AUDIO_CONTENT_TYPE_UNKNOWN, BrinkAudioFocusPolicy.attributes(BrinkPlayOverNotifications.Duck).contentType)
    }

    @Test fun chapterSkipJumpsToTheNextSelectedChapterOrTheEnd() {
        val timeline = BrinkChapterTimeline(listOf(Chapter(0, "Intro"), Chapter(10_000, "Ads"), Chapter(20_000, "More ads"), Chapter(30_000, "Talk")), 40_000)
        assertNull(BrinkChapterSkipPolicy.target(timeline, emptySet(), 12_000))
        assertNull(BrinkChapterSkipPolicy.target(timeline, setOf(10_000), 5_000))
        assertEquals(30_000L, BrinkChapterSkipPolicy.target(timeline, setOf(10_000, 20_000), 12_000))
        assertEquals(40_000L, BrinkChapterSkipPolicy.target(timeline, setOf(30_000), 31_000))
        val unknownEnd = BrinkChapterTimeline(timeline.chapters, 0)
        assertNull(BrinkChapterSkipPolicy.target(unknownEnd, setOf(30_000), 31_000))
    }

    @Test fun chapterToggleKeepsOneChapterSelectedAndIgnoresUnknownStarts() {
        val chapters = listOf(Chapter(0, "A"), Chapter(5_000, "B"))
        assertEquals(setOf(5_000L), BrinkChapterSkipPolicy.toggle(chapters, emptySet(), 5_000, include = false))
        assertNull(BrinkChapterSkipPolicy.toggle(chapters, setOf(5_000), 0, include = false))
        assertEquals(emptySet<Long>(), BrinkChapterSkipPolicy.toggle(chapters, setOf(5_000), 5_000, include = true))
        assertNull(BrinkChapterSkipPolicy.toggle(chapters, emptySet(), 99, include = false))
        assertEquals(setOf(5_000L), BrinkChapterSkipPolicy.toggle(chapters, setOf(5_000, 77), 0, include = true))
    }

    @Test fun smartPlaylistMembershipConvertsAllShowsAndKeepsFolderRules() {
        val all = BrinkSmartRules()
        assertEquals(BrinkSmartPlaylistMembership.AllShows, BrinkSmartPlaylistMembership.of(all, "a"))
        assertEquals(setOf("b"), BrinkSmartPlaylistMembership.toggle(all, "a", false, setOf("a", "b", "local-files")).showIds)
        val selected = BrinkSmartRules(showIds = setOf("a"))
        assertEquals(BrinkSmartPlaylistMembership.Selected, BrinkSmartPlaylistMembership.of(selected, "a"))
        assertEquals(BrinkSmartPlaylistMembership.NotSelected, BrinkSmartPlaylistMembership.of(selected, "b"))
        assertEquals(setOf("a", "b"), BrinkSmartPlaylistMembership.toggle(selected, "b", true, emptySet()).showIds)
        assertEquals(selected, BrinkSmartPlaylistMembership.toggle(selected, "a", false, emptySet())) // never widen to all shows
        val folder = BrinkSmartRules(folderId = "f")
        assertEquals(BrinkSmartPlaylistMembership.Folder, BrinkSmartPlaylistMembership.of(folder, "a"))
        assertEquals(folder, BrinkSmartPlaylistMembership.toggle(folder, "a", true, setOf("a")))
    }

    @Test fun playLatestUsesPublicationDateInsteadOfSavedPosition() {
        fun key(id: String, date: Long) = BrinkEpisodeBrowseKey(id, "", date, 0, null, "", "")

        assertEquals("latest", brinkLatestPublishedEpisodeId(sequenceOf(
            key("backfill", 50), key("undated", 0), key("latest", 100), key("older", 90),
        )))
        assertEquals("first", brinkLatestPublishedEpisodeId(sequenceOf(key("first", 0), key("second", 0))))
        assertNull(brinkLatestPublishedEpisodeId(emptySequence()))
    }

    @Test fun downloadAllChoosesNewestUnplayedRemoteEpisodesWithinTheBulkBound() {
        val rows = (1..130).map { episode("e$it", it.toLong()) } + episode("local", 999).copy(audio = "content://file")
        val picked = BrinkShowDownloadAllPolicy.candidates(rows, completed = setOf("e130"), archived = setOf("e129"), downloaded = setOf("e128"))
        assertEquals(BrinkShowDownloadAllPolicy.MAX, picked.size)
        assertEquals("e127", picked.first())
        assertFalse(picked.any { it in setOf("e130", "e129", "e128", "local") })
    }

    @Test fun newPlaybackSettingsSurviveBackupAndDefaultForOlderFiles() {
        val value = BrinkPlaybackSettings(intelligentResumption = false, prioritizeSeekAccuracy = true,
            playOverNotifications = BrinkPlayOverNotifications.Always, autoPlayOnEmpty = false, autoFollowOnPlay = true,
            cacheWholeEpisode = true, upNextShuffle = true)
        assertEquals(value, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(value)))
        val legacy = BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put("speed", 1.0))
        assertTrue(legacy.intelligentResumption && legacy.autoPlayOnEmpty)
        assertFalse(legacy.prioritizeSeekAccuracy || legacy.autoFollowOnPlay || legacy.cacheWholeEpisode || legacy.upNextShuffle)
        assertEquals(BrinkPlayOverNotifications.Never, legacy.playOverNotifications)
        assertTrue(runCatching { BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put("playOverNotifications", "Loud")) }.isFailure)
        assertTrue(runCatching { BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put("upNextShuffle", "yes")) }.isFailure)
    }
}
