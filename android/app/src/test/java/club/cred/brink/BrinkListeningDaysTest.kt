package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** "Days listened" counts only days with audio actually played in Brink, never marks or backfill. */
class BrinkListeningDaysTest {
    private val zone = ZoneOffset.UTC
    private fun at(date: String, hour: Int = 12) = LocalDate.parse(date).atTime(hour, 0).toInstant(zone).toEpochMilli()
    private fun played(date: String, wallMs: Long = 30_000) = BrinkStatsDelta("show", "e-$date", wallMs, wallMs, 1f, atMs = at(date))

    @Test fun onlyRealPlaybackAddsADay() {
        var stats = BrinkListeningStats()
        stats = BrinkListeningStatsPolicy.apply(stats, played("2026-11-07"), zone)
        stats = BrinkListeningStatsPolicy.apply(stats, played("2026-11-07"), zone)
        // A seek/skip-only sample (no wall time) must not count as listening that day.
        stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("show", "x", 0, 0, 1f, skippedMs = 60_000, atMs = at("2026-11-08")), zone)
        stats = BrinkListeningStatsPolicy.apply(stats, played("2026-11-09"), zone)
        assertEquals(setOf("2026-11-07", "2026-11-09"), stats.playedDays)
        assertEquals(2, BrinkListeningStatsPolicy.daysListened(stats))
        assertEquals(2, BrinkListeningStatsPolicy.recap(stats, 2026).daysListened)
    }

    @Test fun historyBackfillCreditedToAMarkDateNeverCountsAsADayListened() {
        // An episode listened to earlier, then marked as played today: history dates it today.
        val recorded = BrinkListeningStatsPolicy.apply(BrinkListeningStats(), played("2026-11-01"), zone)
        val seeded = BrinkListeningStatsPolicy.seed(recorded, 30_000 + 600_000,
            listOf(BrinkHistorySeedEntry("marked", "show", 600_000, at("2026-11-09"))), at("2026-11-09", 13), zone)
        // Listening time is still backfilled; only the day count ignores it.
        assertEquals(630_000L, seeded.listenedMs)
        assertEquals(setOf("2026-11-01"), seeded.playedDays)
        assertEquals(1, BrinkListeningStatsPolicy.daysListened(seeded))
        assertEquals(1, BrinkListeningStatsPolicy.recap(seeded, 2026).daysListened)
    }

    @Test fun playedDaysSurviveTheCodecAndLegacyRecordsMigrateSafely() {
        val stats = BrinkListeningStatsPolicy.apply(BrinkListeningStats(), played("2026-11-05"), zone)
        assertEquals(stats, BrinkListeningStatsCodec.decode(BrinkListeningStatsCodec.encode(stats)))
        // Before this field: an unseeded daily map is recorder-only, so its days are genuine.
        val legacy = BrinkListeningStatsCodec.encode(stats).apply { remove("playedDays") }
        assertEquals(setOf("2026-11-05"), BrinkListeningStatsCodec.decode(legacy).playedDays)
        // A seeded legacy record cannot separate backfilled days, so it starts counting afresh.
        val seededLegacy = BrinkListeningStatsCodec.encode(stats.copy(seeded = true)).apply { remove("playedDays") }
        assertTrue(BrinkListeningStatsCodec.decode(seededLegacy).playedDays.isEmpty())
    }
}
