@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrinkPlayerPullTest {
    private val spring = brinkMotionScheme(decorativeEffects = true).defaultSpatialSpec<Float>()

    @Test fun opensByDistanceOrFlickButAllowsDownwardReversal() {
        assertFalse(brinkPullOpens(.15f, 180f))
        assertTrue(brinkPullOpens(.45f, 0f))
        assertTrue(brinkPullOpens(.12f, 1300f))
        assertFalse(brinkPullOpens(.005f, 1800f))
        assertFalse(brinkPullOpens(.62f, -1000f))
    }

    @Test fun expansionKeepsBothAnchorsAndTracksTheFingerInBetween() {
        val mini = Rect(50f, 700f, 350f, 760f)
        val screen = Rect(0f, 0f, 400f, 800f)
        assertEquals(mini, brinkPullFrame(mini, screen, -.2f))
        assertEquals(Rect(25f, 350f, 375f, 780f), brinkPullFrame(mini, screen, .5f))
        assertEquals(screen, brinkPullFrame(mini, screen, 1.2f))
    }

    @Test fun listKeepsItsScrollUntilTheTopAndCanReverseThePull() = runBlocking {
        val pull = BrinkPlayerPull(spring) { fail("Unexpected close") }
        pull.miniBounds = Rect(30f, 710f, 370f, 760f)
        val drag = PlayerCollapseDrag(pull, this, 1f, 600f, {}, {})
        val touch = NestedScrollSource.UserInput
        assertEquals(Offset.Zero, drag.onPreScroll(Offset(0f, 60f), touch))
        assertEquals(Offset.Zero, drag.onPostScroll(Offset(0f, 60f), Offset.Zero, touch))
        assertFalse(pull.active)
        assertEquals(Offset(0f, 150f), drag.onPostScroll(Offset.Zero, Offset(40f, 150f), touch))
        assertTrue(pull.collapsing)
        assertEquals(.75f, pull.fraction, .001f)
        assertEquals(0f, drag.translation, 0f)
        assertEquals(Offset(0f, -150f), drag.onPreScroll(Offset(0f, -200f), touch))
        assertFalse(pull.active)
    }

    @Test fun downwardFlickClosesOnceAndCancelledOrShortDragsReturnToFull() {
        val clock = object : MonotonicFrameClock {
            var time = 0L
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                time += 16_666_667
                return onFrame(time)
            }
        }
        runBlocking(clock) {
            var closed = 0
            var pulses = 0
            val pull = BrinkPlayerPull(spring) { closed++ }
            pull.miniBounds = Rect(10f, 720f, 350f, 776f)
            suspend fun attempt(distance: Float, speed: Float, cancelled: Boolean = false) = coroutineScope {
                val drag = PlayerCollapseDrag(pull, this, 2f, 1200f, { pulses++ }, { fail("Fallback") })
                drag.dragBy(distance)
                drag.release(speed, cancelled)
            }
            attempt(160f, 0f)
            attempt(800f, 2000f, cancelled = true)
            attempt(800f, -1800f)
            assertEquals(0, closed)
            attempt(160f, 1800f)
            assertEquals(1, closed)
            assertEquals(1, pulses)
            assertFalse(pull.active)
        }
    }

    @Test fun missingMiniPlayerRetainsSimpleDismissal() = runBlocking {
        var dismissed = false
        val pull = BrinkPlayerPull(spring) { fail("No anchor") }
        val drag = PlayerCollapseDrag(pull, this, 1f, 600f, {}, { dismissed = true })
        drag.dragBy(90f)
        assertEquals(90f, drag.translation, 0f)
        drag.release(0f)
        assertTrue(dismissed)
    }
}
