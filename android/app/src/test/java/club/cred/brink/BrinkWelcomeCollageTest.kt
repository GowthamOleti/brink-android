package club.cred.brink

import android.view.Surface
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkWelcomeCollageTest {
    private val policy = BrinkWelcomeCollagePolicy

    @Test fun coversKeepClearOfEachOtherAndTheMarkWithRoomForTilt() {
        val slots = policy.slots
        for (i in slots.indices) {
            val a = slots[i]
            val fromMark = hypot(a.x - policy.MarkX, a.y - policy.MarkY) - a.diameter / 2f - policy.MarkReach
            assertTrue("slot $i is only $fromMark from the mark", fromMark >= 4f)
            for (j in i + 1 until slots.size) {
                val b = slots[j]
                val gap = hypot(a.x - b.x, a.y - b.y) - (a.diameter + b.diameter) / 2f
                assertTrue("slots $i and $j are only $gap apart", gap >= 4f)
            }
        }
    }

    @Test fun biggestCoversComeFirstSoConstrainedPhonesKeepThem() {
        val sizes = policy.slots.map(BrinkWelcomeSlot::diameter)
        assertEquals(sizes.sortedDescending(), sizes)
        assertEquals(1f, policy.slots.first().depth)
        assertTrue("the mark leads the collage", policy.MarkSide > sizes.first())
    }

    @Test fun coversFollowChartOrderSkipMissingArtAndRepeatsAndFitThePhone() {
        val chart = (1..30).map { show("$it", artwork = if (it == 2) "" else "https://art/$it.jpg") } +
            show("1-again", feed = "https://feed/1")
        val all = policy.covers(chart, constrained = false)
        assertEquals(policy.slots.size, all.size)
        assertEquals(listOf("1", "3", "4"), all.take(3).map(Show::id))
        assertEquals(all.size, all.distinctBy(Show::feedUrl).size)
        assertEquals(policy.ConstrainedCovers, policy.covers(chart, constrained = true).size)
        assertTrue(policy.covers(emptyList(), constrained = false).isEmpty())
    }

    @Test fun tiltIsRelativeToHowThePhoneIsHeldAndDriftsToTheLowSide() {
        val tracker = BrinkTiltTracker()
        val upright = 9.80665f
        assertNull("the first reading is the neutral pose", tracker.update(0f, upright, 0L))
        // Tip the right edge down: the sensor's x reading falls, and the covers drift right.
        var shift = tracker.update(-2.5f, upright, 20_000_000L)
        for (step in 2..10) shift = tracker.update(-2.5f, upright, step * 20_000_000L) ?: shift
        assertNotNull(shift)
        assertTrue("x was ${shift!!.x}", shift.x > .5f)
        assertTrue("y was ${shift.y}", abs(shift.y) < .05f)
    }

    @Test fun stillPhoneStopsAnimatingAndHeldTiltRecenters() {
        val tracker = BrinkTiltTracker()
        tracker.update(0f, 9.8f, 0L)
        assertNull("sensor noise stays in the dead zone", tracker.update(.01f, 9.8f, 20_000_000L))
        var latest = 0f
        // Hold a tilt for ten seconds: the pose becomes the new neutral.
        for (step in 1..500) tracker.update(-2f, 9.8f, step * 20_000_000L)?.let { latest = it.x }
        assertTrue("x was $latest", abs(latest) < .05f)
    }

    @Test fun sensorAxesFollowTheScreenWhenRotated() {
        assertEquals(1f to 2f, brinkScreenAxes(1f, 2f, Surface.ROTATION_0))
        assertEquals(-2f to 1f, brinkScreenAxes(1f, 2f, Surface.ROTATION_90))
        assertEquals(-1f to -2f, brinkScreenAxes(1f, 2f, Surface.ROTATION_180))
        assertEquals(2f to -1f, brinkScreenAxes(1f, 2f, Surface.ROTATION_270))
    }

    private fun show(id: String, artwork: String = "https://art/$id.jpg", feed: String = "https://feed/$id") =
        Show(id, id, "", "", "", 0, emptyList(), feedUrl = feed, artworkUrl = artwork)
}
