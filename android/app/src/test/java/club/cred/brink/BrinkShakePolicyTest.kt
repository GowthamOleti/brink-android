package club.cred.brink

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sample sequences at the game sensor rate (50 Hz), in m/s² with gravity included, as the sensor reports them. */
class BrinkShakePolicyTest {
    private val g = BrinkShakePolicy.GRAVITY

    private class Reading(val x: Float, val y: Float, val z: Float)

    /** Feeds [durationMs] of readings from [startMs]; returns the times the policy asked. */
    private fun BrinkShakePolicy.feed(startMs: Long, durationMs: Long, reading: (Long) -> Reading): List<Long> =
        (startMs until startMs + durationMs step STEP_MS).filter { t -> reading(t - startMs).let { onSample(t, it.x, it.y, it.z) } }

    private fun flat(extraX: Float = 0f, extraY: Float = 0f, extraZ: Float = 0f) = Reading(extraX, extraY, g + extraZ)

    private fun wave(t: Long, hz: Double, peakG: Double): Float = (peakG * g * sin(2 * PI * hz * t / 1_000.0)).toFloat()

    @Test fun aDeliberateShakeAsksOnce() {
        val policy = BrinkShakePolicy()
        assertTrue(policy.feed(0, 500) { flat() }.isEmpty())
        val asked = policy.feed(500, 1_200) { t -> flat(extraX = wave(t, 3.0, 2.5)) }
        assertEquals(1, asked.size)
        assertTrue("asked within two back-and-forths, at ${asked.single()}", asked.single() < 500 + 800)
    }

    @Test fun aBriskShakeHeldUprightIsEnough() {
        val policy = BrinkShakePolicy()
        // Portrait in the hand: gravity along y, shaken left and right at 4 Hz.
        policy.feed(0, 300) { Reading(0f, g, 0f) }
        assertEquals(1, policy.feed(300, 1_000) { t -> Reading(wave(t, 4.0, 2.0), g, 0f) }.size)
    }

    @Test fun gentleWavingIsNotAShake() {
        val policy = BrinkShakePolicy()
        assertTrue(policy.feed(0, 5_000) { t -> flat(extraX = wave(t, 3.0, 1.0)) }.isEmpty())
    }

    @Test fun walkingAndRunningAreNotShakes() {
        val walking = BrinkShakePolicy()
        // Two steps a second: a heel strike along gravity, then a gentle sag.
        assertTrue(walking.feed(0, 10_000) { t ->
            val phase = t % 500
            flat(extraZ = if (phase < 60) (1.3 * g * sin(PI * phase / 60)).toFloat() else -0.4f * g)
        }.isEmpty())
        val running = BrinkShakePolicy()
        // A hard foot strike, then free fall: downwards nothing exceeds gravity, so there is no second direction.
        assertTrue(running.feed(0, 10_000) { t ->
            val phase = t % 360
            flat(extraZ = if (phase < 80) (2.8 * g * sin(PI * phase / 80)).toFloat() else -g)
        }.isEmpty())
    }

    @Test fun pickingThePhoneUpAndPuttingItDownAreNotShakes() {
        val policy = BrinkShakePolicy()
        policy.feed(0, 500) { flat() }
        // Lifted off the table and turned from flat to portrait in 400 ms, with a firm start and stop.
        assertTrue(policy.feed(500, 400) { t ->
            val turn = PI / 2 * t / 400
            val lift = (1.4 * g * sin(2 * PI * t / 400)).toFloat()
            Reading(0f, (g * sin(turn)).toFloat(), (g * cos(turn)).toFloat() + lift)
        }.isEmpty())
        assertTrue(policy.feed(900, 1_000) { Reading(0f, g, 0f) }.isEmpty())
        // Turned back and set down hard: the impact rings at sample rate and fades within 160 ms.
        assertTrue(policy.feed(1_900, 300) { t ->
            val turn = PI / 2 * (1 - t / 300.0)
            Reading(0f, (g * sin(turn)).toFloat(), (g * cos(turn)).toFloat())
        }.isEmpty())
        assertTrue(policy.feed(2_200, 1_000) { t ->
            val ring = if (t < 160) (if ((t / STEP_MS) % 2 == 0L) 1 else -1) * 3.5 * g * exp(-t / 60.0) else 0.0
            flat(extraZ = ring.toFloat())
        }.isEmpty())
    }

    @Test fun separateBumpsAreNotAShake() {
        val policy = BrinkShakePolicy()
        policy.feed(0, 500) { flat() }
        // The old rule asked for three 2 g readings within a second, in any direction: knocks while carrying.
        assertTrue(policy.feed(500, 3_000) { t ->
            val phase = t % 300
            flat(extraX = if (phase < 40) 2.5f * g else 0f, extraZ = if (phase in 40 until 60) 1.2f * g else 0f)
        }.isEmpty())
    }

    @Test fun aSecondShakeWaitsForTheCooldown() {
        val policy = BrinkShakePolicy()
        policy.feed(0, 300) { flat() }
        assertEquals(1, policy.feed(300, 1_000) { t -> flat(extraX = wave(t, 3.0, 2.5)) }.size)
        policy.feed(1_300, 500) { flat() }
        assertTrue("within the cooldown", policy.feed(1_800, 1_000) { t -> flat(extraX = wave(t, 3.0, 2.5)) }.isEmpty())
        policy.feed(2_800, 1_500) { flat() }
        assertEquals(1, policy.feed(4_300, 1_000) { t -> flat(extraX = wave(t, 3.0, 2.5)) }.size)
    }

    @Test fun readingsAfterASensorPauseStartOver() {
        val policy = BrinkShakePolicy()
        policy.feed(0, 300) { flat() }
        // Two strokes, then the app pauses; the next strokes do not complete the earlier ones.
        policy.feed(300, 300) { t -> flat(extraX = wave(t, 3.0, 2.5)) }
        assertTrue(policy.feed(5_000, 200) { t -> flat(extraX = wave(t + 300, 3.0, 2.5)) }.isEmpty())
    }

    private companion object { const val STEP_MS = 20L }
}
