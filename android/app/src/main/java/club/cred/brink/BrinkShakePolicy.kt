package club.cred.brink

import kotlin.math.sqrt

/**
 * Decides when accelerometer samples are a deliberate shake (shake to send feedback).
 *
 * The earlier rule counted any three readings of 2 g total within a second. Gravity alone is 1 g of that,
 * so 1 g of extra force was enough, in any direction, and a single bump that rang for 200 ms or a few
 * brisk steps while carrying the phone asked to send feedback.
 *
 * Now gravity is removed first (a slow low-pass follows it as the phone turns), and a shake is [peaks]
 * peaks of at least [thresholdG] that alternate direction, each [minGapMs]-[maxGapMs] after the last:
 * back and forth twice at 1.25-8 Hz, which is how a hand shakes a phone. The threshold sits above 1 g on
 * purpose: falling, bouncing in a pocket or a car cannot push the phone downwards harder than free fall,
 * so motion that gravity drives never reaches the threshold in both directions. Picking a phone up or
 * putting it down gives at most two opposite peaks (start and stop), and an impact rings far faster than
 * [minGapMs], so its ringing counts as one peak.
 */
internal class BrinkShakePolicy(
    private val thresholdG: Float = 1.25f, private val peaks: Int = 3,
    private val minGapMs: Long = 60, private val maxGapMs: Long = 400,
    private val gravityTauMs: Float = 400f, private val cooldownMs: Long = 3_000,
) {
    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var lastSampleMs = 0L
    /** Linear acceleration at the latest peak, its time, and how many alternating peaks are in a row. */
    private val peak = FloatArray(3)
    private var peakMs = 0L
    private var count = 0
    private var firedMs = Long.MIN_VALUE / 2

    /** One accelerometer reading in m/s² (gravity included, as TYPE_ACCELEROMETER reports it); true asks once. */
    fun onSample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        val dt = timeMs - lastSampleMs
        lastSampleMs = timeMs
        // On the first reading, or after the sensor paused, the phone's current pull is gravity.
        if (!hasGravity || dt !in 0..RESTART_GAP_MS) {
            gravity[0] = x; gravity[1] = y; gravity[2] = z
            hasGravity = true
            count = 0
            return false
        }
        val follow = dt / (gravityTauMs + dt)
        gravity[0] += follow * (x - gravity[0])
        gravity[1] += follow * (y - gravity[1])
        gravity[2] += follow * (z - gravity[2])
        val ax = x - gravity[0]
        val ay = y - gravity[1]
        val az = z - gravity[2]
        val force = sqrt(ax * ax + ay * ay + az * az)
        if (force < thresholdG * GRAVITY) return false
        if (count > 0 && timeMs - peakMs > maxGapMs) count = 0
        if (count == 0) return start(timeMs, ax, ay, az)
        val dot = ax * peak[0] + ay * peak[1] + az * peak[2]
        val previous = sqrt(peak[0] * peak[0] + peak[1] * peak[1] + peak[2] * peak[2])
        when {
            // Still the same push: the peak lasts until its last strong reading.
            dot >= 0f -> { mark(timeMs, ax, ay, az); return false }
            // Turning sideways rather than back: a new sequence starts here.
            dot > -REVERSAL_COSINE * force * previous -> return start(timeMs, ax, ay, az)
            // Ringing after an impact flips direction far faster than a hand can.
            timeMs - peakMs < minGapMs -> return false
        }
        mark(timeMs, ax, ay, az)
        if (++count < peaks) return false
        count = 0
        if (timeMs - firedMs < cooldownMs) return false
        firedMs = timeMs
        return true
    }

    private fun start(timeMs: Long, ax: Float, ay: Float, az: Float): Boolean {
        mark(timeMs, ax, ay, az)
        count = 1
        return false
    }

    private fun mark(timeMs: Long, ax: Float, ay: Float, az: Float) {
        peak[0] = ax; peak[1] = ay; peak[2] = az
        peakMs = timeMs
    }

    internal companion object {
        const val GRAVITY = 9.80665f
        /** Opposite within ~70 degrees counts as a reversal so wrist rotation during a shake still registers. */
        private const val REVERSAL_COSINE = 0.35f
        /** Longer than any sensor batch at the game rate: readings after it start over. */
        private const val RESTART_GAP_MS = 500L
    }
}
