package club.cred.brink

import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStatsIntegrationsTest {
    private val utc = ZoneOffset.UTC
    private fun at(date: String) = LocalDate.parse(date).atStartOfDay(utc).toInstant().toEpochMilli() + 3_600_000

    @Test fun timeSavedSplitsSpeedFromTrimmedSilenceAndNeverGoesNegative() {
        assertEquals(5_000L to 0L, BrinkListeningStatsPolicy.split(10_000, 15_000, 1.5f))
        assertEquals(5_000L to 3_000L, BrinkListeningStatsPolicy.split(10_000, 18_000, 1.5f))
        assertEquals(0L to 0L, BrinkListeningStatsPolicy.split(10_000, 8_000, .8f))
        assertEquals(0L to 0L, BrinkListeningStatsPolicy.split(10_000, 10_200, 1f)) // jitter
        assertEquals(0L to 40_000L, BrinkListeningStatsPolicy.split(10_000, 500_000, 1f)) // capped
    }

    @Test fun forwardSeeksMeasureOldMediaPositionAndCountOnlyAsSkipsEvenWhilePaused() {
        val context = RuntimeEnvironment.getApplication()
        BrinkListeningStatsStore.reset(context)
        val item = MediaItem.Builder().setMediaId("seek-stats").build()
        var playing = true
        var position = 0L
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getCurrentMediaItem" -> item
                "getCurrentPosition" -> position
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "isPlaying" -> playing
                else -> null
            }
        } as Player
        fun info(at: Long) = Player.PositionInfo(null, 0, item, null, 0, at, at, C.INDEX_UNSET, C.INDEX_UNSET)
        fun drainWriter() = BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        val recorder = BrinkListeningStatsRecorder(context, player, Handler(Looper.getMainLooper()))
        try {
            drainWriter()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            position = 42_000
            recorder.onPositionDiscontinuity(info(2_000), info(position), Player.DISCONTINUITY_REASON_SEEK)
            playing = false
            recorder.onIsPlayingChanged(false)
            position = 47_000
            recorder.onPositionDiscontinuity(info(42_000), info(position), Player.DISCONTINUITY_REASON_SEEK)
            drainWriter()
            val stats = BrinkListeningStatsStore.read(context)
            assertEquals(2_000L, stats.listenedMs)
            assertEquals(0L, stats.trimSavedMs)
            assertEquals(45_000L, stats.skippedMs)
        } finally {
            recorder.release()
            drainWriter()
        }
    }

    @Test fun deltasAccumulateDailyYearlyAndDistinctEpisodes() {
        var stats = BrinkListeningStats()
        stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("show-a", "e1", 60_000, 90_000, 1.5f, skippedMs = 30_000, atMs = at("2026-03-01")), utc)
        stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("show-a", "e1", 60_000, 60_000, 1f, autoSkippedMs = 10_000, atMs = at("2026-03-01")), utc)
        stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("show-b", "e2", 30_000, 30_000, 1f, atMs = at("2026-03-02")), utc)
        assertEquals(150_000, stats.listenedMs)
        assertEquals(30_000, stats.speedSavedMs)
        assertEquals(30_000, stats.skippedMs)
        assertEquals(10_000, stats.autoSkippedMs)
        assertEquals(70_000, stats.savedMs)
        assertEquals(120_000L, stats.daily["2026-03-01"])
        assertEquals(2, stats.yearEpisodes["2026"])
        assertEquals(at("2026-03-01"), stats.since)
        val recap = BrinkListeningStatsPolicy.recap(stats, 2026)
        assertEquals(listOf("show-a" to 120_000L, "show-b" to 30_000L), recap.topShows)
        assertEquals(2, recap.daysListened)
        assertEquals("2026-03-01" to 120_000L, recap.topDay)
        assertEquals(stats, BrinkListeningStatsCodec.decode(BrinkListeningStatsCodec.encode(stats)))
        assertFalse(stats.yearEpisodeIds.values.flatten().any { it == "e1" }) // hashes, never raw IDs
    }

    @Test fun storageStaysBounded() {
        var stats = BrinkListeningStats()
        val start = LocalDate.parse("2025-01-01")
        repeat(450) { day -> stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("s", "e$day", 1_000, 1_000, 1f, atMs = at(start.plusDays(day.toLong()).toString())), utc) }
        assertEquals(BrinkListeningStatsPolicy.MAX_DAYS, stats.daily.size)
        assertTrue(stats.yearShows.keys.all { it.startsWith("2025|") || it.startsWith("2026|") })
        assertTrue(stats.yearEpisodeIds.values.all { it.size <= BrinkListeningStatsPolicy.MAX_YEAR_EPISODES })
        stats = BrinkListeningStatsPolicy.apply(stats, BrinkStatsDelta("s", "x", 1_000, 1_000, 1f, atMs = at("2028-01-05")), utc)
        assertTrue(stats.yearShows.keys.none { it.startsWith("2025|") || it.startsWith("2026|") })
        assertEquals(30, BrinkListeningStatsPolicy.lastDays(stats, LocalDate.parse("2028-01-05")).size)
    }

    @Test fun engageCandidatesAreRecentUnfinishedLinkableEpisodes() {
        fun ep(id: String, feed: String = "https://example.com/feed") = Episode(id, "s", id, "Show", "", "https://example.com/$id.mp3", 600, "", 0, feedUrl = feed, guid = id)
        val episodes = mapOf("a" to ep("a"), "b" to ep("b"), "c" to ep("c"), "d" to ep("d", feed = ""))
        val history = listOf(ListeningEntry("a", 10, 10, 1), ListeningEntry("b", 10, 10, 3), ListeningEntry("c", 10, 10, 2),
            ListeningEntry("d", 10, 10, 4), ListeningEntry("z", 0, 10, 5))
        val picked = BrinkEngage.candidates(history, completed = setOf("c"), archived = emptySet(), lookup = episodes::get)
        assertEquals(listOf("b", "a"), picked.map { it.episode.id })
        // Publishing is skipped while the same episodes sit at the same minute of progress.
        val moved = picked.map { if (it.episode.id == "b") it.copy(positionMs = 70_000) else it }
        assertEquals(BrinkEngage.signature(picked), BrinkEngage.signature(picked.map { it.copy(positionMs = it.positionMs + 5) }))
        assertNotEquals(BrinkEngage.signature(picked), BrinkEngage.signature(moved))
    }

    @Test fun reviewPromptNeedsRealUseAndSpacing() {
        val day = 86_400_000L; val now = 1_000 * day
        assertTrue(BrinkReviewPrompt.shouldAsk(5, now - 8 * day, 0, now))
        assertFalse(BrinkReviewPrompt.shouldAsk(4, now - 8 * day, 0, now))
        assertFalse(BrinkReviewPrompt.shouldAsk(5, now - 2 * day, 0, now))
        assertFalse(BrinkReviewPrompt.shouldAsk(5, now - 300 * day, now - 30 * day, now))
        assertTrue(BrinkReviewPrompt.shouldAsk(5, now - 300 * day, now - 121 * day, now))
    }

    @Test fun taskerBundlesAreStrict() {
        BrinkTaskerAction.entries.forEach { assertEquals(it, BrinkTaskerAction.parse(BrinkTaskerAction.bundle(it))) }
        assertNull(BrinkTaskerAction.parse(null))
        assertNull(BrinkTaskerAction.parse(Bundle().apply { putString(BrinkTaskerAction.KEY, "DeleteLibrary") }))
        assertNull(BrinkTaskerAction.parse(BrinkTaskerAction.bundle(BrinkTaskerAction.Play).apply { putString("url", "x") }))
    }
}
