package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkOutputHistoryTest {
    private val gap = 600_000L
    private val day = 86_400_000L

    @Test fun shortPausesAndCallbackBurstsDoNotMakeADeviceFrequent() {
        val once = BrinkOutputHistory.add(emptyList(), setOf("buds"), 0)
        assertEquals(once, BrinkOutputHistory.add(once, setOf("buds"), gap - 1))
        assertTrue(BrinkOutputHistory.rank(once, setOf("buds"), emptySet()).isEmpty())
        val twice = BrinkOutputHistory.add(once, setOf("buds"), gap)
        assertEquals(listOf("buds"), BrinkOutputHistory.rank(twice, setOf("buds"), emptySet()))
    }

    @Test fun ranksAvailableAlternativesByFrequencyThenRecency() {
        var history = emptyList<BrinkOutputHistory.Visit>()
        val devices = listOf("car", "desk", "kitchen", "buds", "living", "office")
        (devices + devices + listOf("kitchen", "car", "buds", "once")).forEachIndexed { i, device ->
            history = BrinkOutputHistory.add(history, setOf(device), gap * i)
        }
        val available = devices.toSet() - "car" + "once"
        assertEquals(listOf("kitchen", "office", "living"), BrinkOutputHistory.rank(history, available, setOf("buds")))
        assertTrue(BrinkOutputHistory.rank(history, emptySet(), emptySet()).isEmpty())
    }

    @Test fun historyIsBoundedAndOldDevicesExpire() {
        var history = emptyList<BrinkOutputHistory.Visit>()
        repeat(100) { history = BrinkOutputHistory.add(history, setOf("buds"), it * gap) }
        assertEquals(48, history.size)
        assertEquals(99 * gap, history.first().time)
        val later = BrinkOutputHistory.add(history, setOf("desk"), 62 * day)
        assertEquals(listOf(BrinkOutputHistory.Visit("desk", 62 * day)), later)
    }
}
