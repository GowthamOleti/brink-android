package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BrinkProgressPolicyTest {
    @Test fun historyShortcutCountsTheLastSevenLocalDaysIncludingToday() {
        val today = LocalDate.of(2026, 3, 10)
        val zone = ZoneId.of("America/New_York")
        val start = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val history = listOf(0L, start - 1, start, tomorrow - 1, tomorrow).mapIndexed { id, at ->
            ListeningEntry("episode-$id", 0, 0, at)
        }
        assertEquals(2, BrinkProgressPolicy.historyThisWeekCount(history, today, zone))
        assertEquals(0, BrinkProgressPolicy.historyThisWeekCount(emptyList(), today, zone))
    }

    @Test fun moreThan500EpisodesRetainEveryIndependentResume() {
        var snapshot = ListeningSnapshot(emptyList(), emptySet(), 0)
        repeat(501) { index ->
            snapshot = BrinkProgressPolicy.record(snapshot, "episode-$index", 42_000 + index.toLong(), 100, false, index.toLong())
        }
        assertEquals(500, snapshot.history.size)
        assertFalse(snapshot.history.any { it.episodeId == "episode-0" })
        assertEquals(501, snapshot.resumes.size)
        assertEquals(42_000L, BrinkProgressPolicy.position(snapshot, "episode-0"))
        assertEquals(50_100L, snapshot.totalMs)
    }

    @Test fun legacyBackupMigratesAllSurvivingHistoryPositions() {
        val legacy = JSONObject().put("history", JSONArray().put(entry("old", 15_000)))
            .put("completed", JSONArray()).put("total", 900)
        val migrated = BrinkProgressPolicy.decode(legacy)
        assertEquals(15_000L, BrinkProgressPolicy.position(migrated, "old"))
        val exported = BrinkProgressPolicy.encode(migrated)
        assertEquals(1, exported.getJSONArray("resumes").length())
        assertEquals(migrated, BrinkProgressPolicy.decode(exported))
    }

    @Test fun portableRoundTripRetainsPositionOutsideRecentHistory() {
        val old = ListeningEntry("older", 20_000, 300, 1)
        val recent = ListeningEntry("recent", 40_000, 500, 2)
        val original = ListeningSnapshot(listOf(recent), setOf("finished"), 800,
            mapOf(old.episodeId to old, recent.episodeId to recent))
        val restored = BrinkProgressPolicy.decode(JSONObject(BrinkProgressPolicy.encode(original).toString()))
        assertEquals(original, restored)
        assertEquals(20_000L, BrinkProgressPolicy.position(restored, "older"))
    }

    @Test fun completedItemReplaysFromZeroThenResumesNewProgress() {
        val finished = BrinkProgressPolicy.record(ListeningSnapshot(emptyList(), emptySet(), 0),
            "episode", 60_000, 100, true, 1)
        assertEquals(0L, BrinkProgressPolicy.position(finished, "episode"))
        val replayed = BrinkProgressPolicy.replay(finished, "episode", 2)
        // Like iOS 12-12, replaying keeps the episode played until the listener marks it otherwise.
        assertTrue("episode" in replayed.completed)
        assertEquals(0L, BrinkProgressPolicy.position(replayed, "episode"))
        val progressed = BrinkProgressPolicy.record(replayed, "episode", 3_000, 40, false, 3)
        // The resume row keeps the replay's place; BrinkProgress resumes it while the episode is marked replaying.
        assertEquals(3_000L, progressed.resumes.getValue("episode").positionMs)
        assertEquals(140L, progressed.resumes.getValue("episode").listenedMs)
    }

    @Test fun invalidNewResumeFieldCannotFallBackToLegacyHistory() {
        for (bad in listOf<Any>("broken", JSONObject(), JSONObject.NULL)) {
            val document = valid().put("resumes", bad)
            assertTrue(runCatching { BrinkProgressPolicy.decode(document) }.isFailure)
        }
        val duplicated = valid().put("resumes", JSONArray().put(entry("same", 1)).put(entry("same", 2)))
        assertTrue(runCatching { BrinkProgressPolicy.decode(duplicated) }.isFailure)
    }

    @Test fun malformedProgressDoesNotBecomeAnEmptyLibrary() {
        for ((field, bad) in listOf("position" to -1, "listened" to "unknown", "at" to 1.5)) {
            val document = valid().put("history", JSONArray().put(entry("e", 10).put(field, bad)))
            assertTrue(runCatching { BrinkProgressPolicy.decode(document) }.isFailure)
        }
    }

    @Test fun historyTrimmingDuringImportDoesNotTrimMigratedResumes() {
        val legacy = valid().put("history", JSONArray().apply { repeat(501) { put(entry("episode-$it", it.toLong())) } })
        val imported = BrinkProgressPolicy.decode(legacy)
        assertEquals(500, imported.history.size)
        assertEquals(501, imported.resumes.size)
        assertEquals(500L, BrinkProgressPolicy.position(imported, "episode-500"))
    }

    @Test fun listeningCountersCannotWrapNegative() {
        val snapshot = ListeningSnapshot(emptyList(), emptySet(), Long.MAX_VALUE - 1)
        val recorded = BrinkProgressPolicy.record(snapshot, "episode", 100, 100, false, 1)
        assertEquals(Long.MAX_VALUE, recorded.totalMs)
    }

    private fun valid() = JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0)
    private fun entry(id: String, position: Long) = JSONObject().put("id", id).put("position", position).put("listened", 0).put("at", 0)
}
