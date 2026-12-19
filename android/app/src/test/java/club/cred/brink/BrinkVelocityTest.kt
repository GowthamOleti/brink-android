package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkVelocityTest {
    @Test fun respectsDisplayThresholdsAndDropsIdleRequests() {
        val points = listOf(BrinkRatePoint(0f, 60f), BrinkRatePoint(300f, 90f), BrinkRatePoint(950f, 120f))
        assertEquals(60f, brinkScrollRate(points, 299f))
        assertEquals(90f, brinkScrollRate(points, 300f))
        assertEquals(120f, brinkScrollRate(points, 4000f))
        assertEquals(0f, brinkScrollRate(points, 0f))
        assertEquals(0f, brinkScrollRate(emptyList(), 300f))
    }
}
