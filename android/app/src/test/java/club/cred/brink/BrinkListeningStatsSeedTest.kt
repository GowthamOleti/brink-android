package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class BrinkListeningStatsSeedTest {
    private val zone = ZoneOffset.UTC
    private fun at(date: String, hour: Int = 12) = LocalDate.parse(date).atTime(hour, 0).toInstant(zone).toEpochMilli()

    @Test fun backfillMakesTotalsMatchHistoryAndCreditsDaysShowsAndEpisodes() {
        val recorderStart = at("2026-11-09", 9)
        val recorded = BrinkListeningStats(since = recorderStart, listenedMs = 10_000, daily = mapOf("2026-11-09" to 10_000L),
            yearShows = mapOf("2026|show-b" to 10_000L), yearEpisodes = mapOf("2026" to 1),
            yearEpisodeIds = mapOf("2026" to listOf(BrinkListeningStatsPolicy.episodeKey("b"))))
        val history = listOf(
            BrinkHistorySeedEntry("a", "show-a", 60_000, at("2026-11-08")),
            BrinkHistorySeedEntry("b", "show-b", 50_000, at("2026-11-09", 10)))
        val seeded = BrinkListeningStatsPolicy.seed(recorded, 110_000, history, at("2026-11-09", 11), zone)

        assertTrue(seeded.seeded)
        assertEquals(110_000L, seeded.listenedMs)
        assertEquals(60_000L, seeded.daily["2026-11-08"])
        // "b" was partly recorded: its 40s pre-recorder share lands before the recorder started.
        assertEquals(50_000L, seeded.daily["2026-11-09"])
        assertEquals(110_000L, seeded.daily.values.sum())
        assertEquals(60_000L, seeded.yearShows["2026|show-a"])
        assertEquals(50_000L, seeded.yearShows["2026|show-b"])
        assertEquals(2, seeded.yearEpisodes["2026"])
        assertTrue(seeded.since < at("2026-11-08"))
        assertEquals(recorded.savedMs, seeded.savedMs)
    }

    @Test fun seededAndResetRecordsAreNeverBackfilledAgain() {
        val reset = BrinkListeningStats(seeded = true)
        assertSame(reset, BrinkListeningStatsPolicy.seed(reset, 500_000, listOf(BrinkHistorySeedEntry("a", "s", 500_000, at("2026-11-01"))), at("2026-11-09"), zone))
    }

    @Test fun nothingMissingOnlyMarksSeeded() {
        val stats = BrinkListeningStats(since = at("2026-11-01"), listenedMs = 5_000)
        val seeded = BrinkListeningStatsPolicy.seed(stats, 5_000, emptyList(), at("2026-11-09"), zone)
        assertEquals(stats.copy(seeded = true), seeded)
    }

    @Test fun seededFlagSurvivesTheCodec() {
        val value = BrinkListeningStats(listenedMs = 1, seeded = true)
        assertEquals(value, BrinkListeningStatsCodec.decode(BrinkListeningStatsCodec.encode(value)))
    }
}
