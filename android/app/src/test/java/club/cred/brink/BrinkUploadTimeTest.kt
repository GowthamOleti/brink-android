package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class BrinkUploadTimeTest {
    @Test fun separatesTimeFromCopyWithOneMiddleDot() {
        assertEquals("9:30 AM · Episode notes", withUploadTime("9:30 AM", "Episode notes"))
        assertEquals("21:30 · 42 min", withUploadTime("21:30", "42 min"))
    }

    @Test fun omitsSeparatorWhenEitherPartIsMissing() {
        assertEquals("21:30", withUploadTime("21:30", " "))
        assertEquals("21:30", withUploadTime("21:30", null))
        assertEquals("Episode notes", withUploadTime(null, "Episode notes"))
        assertNull(withUploadTime(null, null))
    }

    @Test fun addsDateAtLocalMidnightEvenForAnEpisodeOneMinuteOld() {
        val published = Instant.parse("2026-12-14T23:59:00+05:30").toEpochMilli()
        val midnight = Instant.parse("2026-12-15T00:00:00+05:30").toEpochMilli()
        val format = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneId.of("Asia/Kolkata"))
        assertNull(brinkFeedDate(published, midnight - 1, "fallback", format))
        assertEquals("2026-12-14", brinkFeedDate(published, midnight, "fallback", format))
        assertEquals("2026-12-14", brinkFeedDate(published, midnight + 172_800_000L, "fallback", format))
    }

    @Test fun showsOnlyTimeDuringTheLongDayWhenDaylightSavingEnds() {
        val published = Instant.parse("2026-11-01T00:00:00-04:00").toEpochMilli()
        val midnight = Instant.parse("2026-11-02T00:00:00-05:00").toEpochMilli()
        val format = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneId.of("America/New_York"))
        assertNull(brinkFeedDate(published, midnight - 1, "", format))
        assertEquals("2026-11-01", brinkFeedDate(published, midnight, "", format))
    }

    @Test fun keepsFeedDateWhenTimestampIsMissing() {
        assertEquals("Dec 15", brinkFeedDate(0, 0, "Dec 15", DateTimeFormatter.ISO_LOCAL_DATE))
        assertNull(brinkFeedDate(0, 0, " ", DateTimeFormatter.ISO_LOCAL_DATE))
    }
}
