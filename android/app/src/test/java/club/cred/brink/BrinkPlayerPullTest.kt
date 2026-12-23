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

    @Test fun thumbnailStaysInsideMovingPanelAndLandsExactlyAtEitherWidth() {
        val screen = Rect(0f, 0f, 400f, 900f)
        val cover = Rect(0f, 100f, 400f, 500f)
        for (bar in listOf(Rect(16f, 730f, 384f, 794f), Rect(88f, 802f, 384f, 866f))) {
            val thumb = Rect(bar.left + 10f, bar.top + 10f, bar.left + 54f, bar.top + 54f)
            var last = thumb
            for (step in 0..100) {
                val progress = step / 100f
                val frame = brinkPullFrame(bar, screen, progress)
                val rect = brinkPullCover(thumb, cover, frame, screen.size, progress)
                assertEquals(rect.width, rect.height, .001f)
                assertTrue(rect.left >= frame.left && rect.right <= frame.right)
                assertTrue(rect.top >= frame.top && rect.bottom <= frame.bottom)
                assertTrue(rect.top <= last.top + .001f)
                assertTrue(rect.width >= last.width - .001f)
                if (step <= 6) assertEquals(thumb, rect)
                if (step >= 45) assertEquals(frame.top + frame.height * 100f / 900f, rect.top, .001f)
                last = rect
            }
            assertEquals(cover, last)
        }
    }

    @Test fun pullingDownAndReversingUsesTheSameCoverPath() {
        val screen = Rect(0f, 0f, 400f, 800f)
        val bar = Rect(20f, 660f, 380f, 724f)
        val thumb = Rect(30f, 670f, 74f, 714f)
        val cover = Rect(0f, 90f, 400f, 390f)
        val pull = BrinkPlayerPull(spring) { fail("Unexpected dismissal") }
        pull.miniBounds = bar
        assertTrue(pull.beginCollapse())
        fun at(distance: Float): Rect {
            pull.collapseTo(distance)
            return brinkPullCover(thumb, cover, brinkPullFrame(bar, screen, pull.fraction), screen.size, pull.fraction)
        }
        val midway = at(.72f)
        assertEquals(thumb, at(1f))
        assertEquals(midway, at(.72f))
        assertEquals(cover, at(0f))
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

    @Test fun transcriptSearchFocusScrollCannotLeaveAnUnreleasedPlayerPull() = runBlocking {
        var searchOpen = true
        val drag = PlayerCollapseDrag(null, this, 1f, 1776f, {}, { fail("Unexpected dismissal") },
            allowScrollCollapse = { !searchOpen })
        val focusScroll = Offset(0f, 1900f)
        // Compose text-field bring-into-view can send a UserInput scroll without a concluding fling.
        assertEquals(Offset.Zero, drag.onPostScroll(Offset.Zero, focusScroll, NestedScrollSource.UserInput))
        assertEquals(0f, drag.translation, 0f)
        assertEquals(48f, drag.dragBy(48f), 0f)
        assertEquals(-48f, drag.dragBy(-48f), 0f)
        searchOpen = false
        assertEquals(Offset(0f, 48f), drag.onPostScroll(Offset.Zero, Offset(0f, 48f), NestedScrollSource.UserInput))
        assertEquals(48f, drag.translation, 0f)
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
