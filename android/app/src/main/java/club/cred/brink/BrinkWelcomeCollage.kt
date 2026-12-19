@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import android.view.Surface
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Where one cover sits in the Welcome collage: centre and diameter in a 100 × [BrinkWelcomeCollagePolicy.GridHeight]
 * grid that scales with the space above the welcome copy. [depth] scales the tilt parallax, so big covers feel closer.
 */
internal data class BrinkWelcomeSlot(
    val x: Float,
    val y: Float,
    val diameter: Float,
    val rotation: Float,
    val polygon: () -> RoundedPolygon,
) {
    val depth: Float get() = diameter / BrinkWelcomeCollagePolicy.LargestCover
}

internal object BrinkWelcomeCollagePolicy {
    const val GridHeight = 105f
    /** The Brink mark holds the centre and stays put while the covers around it drift. */
    const val MarkX = 50f
    const val MarkY = 50f
    const val MarkSide = 32f
    /** The mark is a rounded square (22.5% corners), so its diagonal reaches further than a circle of the same size. */
    const val MarkReach = MarkSide * .62f
    const val LargestCover = 25f
    const val ConstrainedCovers = 8
    /** Below this the covers would be a scatter of specks, so only the mark shows. */
    val MinimumHeight = 120.dp

    // Largest first, so constrained phones keep the big covers, and the chart's #1 gets the biggest.
    // Nothing overlaps, with room left over for the tilt parallax.
    val slots = listOf(
        BrinkWelcomeSlot(80f, 20f, 25f, 7f) { MaterialShapes.Clover4Leaf },
        BrinkWelcomeSlot(18f, 25f, 23f, -8f) { MaterialShapes.Sunny },
        BrinkWelcomeSlot(19f, 80f, 23f, 5f) { MaterialShapes.Arch },
        BrinkWelcomeSlot(84f, 62f, 21f, -6f) { MaterialShapes.Cookie9Sided },
        BrinkWelcomeSlot(52f, 92f, 17f, 9f) { MaterialShapes.Gem },
        BrinkWelcomeSlot(47f, 10f, 15f, -5f) { MaterialShapes.Puffy },
        BrinkWelcomeSlot(82f, 96f, 15f, 6f) { MaterialShapes.Flower },
        BrinkWelcomeSlot(8f, 53f, 15f, -9f) { MaterialShapes.Cookie6Sided },
        BrinkWelcomeSlot(99f, 38f, 12f, 0f) { MaterialShapes.Circle },
        BrinkWelcomeSlot(64f, 0f, 11f, -7f) { MaterialShapes.SoftBurst },
        BrinkWelcomeSlot(2f, 103f, 11f, 8f) { MaterialShapes.PuffyDiamond },
        BrinkWelcomeSlot(30f, 101f, 10f, -3f) { MaterialShapes.Pentagon },
        BrinkWelcomeSlot(25f, 2f, 10f, 6f) { MaterialShapes.Ghostish },
        BrinkWelcomeSlot(100f, 84f, 10f, -6f) { MaterialShapes.Bun },
        BrinkWelcomeSlot(-1f, 5f, 10f, 5f) { MaterialShapes.Clover8Leaf },
    )

    fun coverCount(constrained: Boolean) = if (constrained) ConstrainedCovers else slots.size

    /** Top-chart order, one cover per feed, only shows that have artwork to draw. */
    fun covers(shows: List<Show>, constrained: Boolean): List<Show> =
        shows.asSequence().filter { it.artworkUrl.isNotBlank() }.distinctBy(Show::feedUrl).take(coverCount(constrained)).toList()
}

/**
 * Turns gravity readings into a parallax offset in -1..1 on each axis, relative to how the phone has been held over the
 * last couple of seconds, so any comfortable grip is the neutral pose. Returns null for changes inside the dead zone,
 * so a phone at rest on a table stops animating.
 */
internal class BrinkTiltTracker(
    /** Fraction of g that moves a cover all the way: 0.3 g is about 17° of tilt. */
    private val range: Float = 0.3f,
    private val deadZone: Float = 0.01f,
    private val smoothingSeconds: Float = 0.06f,
    private val recenterSeconds: Float = 2.5f,
) {
    private var started = false
    private var lastNanos = 0L
    private var smoothX = 0f
    private var smoothY = 0f
    private var restX = 0f
    private var restY = 0f
    private var sentX = 0f
    private var sentY = 0f

    /** [ax] and [ay] are the device-axis readings in m/s² of a gravity or accelerometer sensor. */
    fun update(ax: Float, ay: Float, timestampNanos: Long): Offset? {
        val gx = ax / SensorManager.GRAVITY_EARTH
        val gy = ay / SensorManager.GRAVITY_EARTH
        if (!started) {
            started = true
            lastNanos = timestampNanos
            smoothX = gx; smoothY = gy; restX = gx; restY = gy
            return null
        }
        val seconds = ((timestampNanos - lastNanos).coerceAtLeast(0L) / 1e9f).coerceAtMost(0.5f)
        lastNanos = timestampNanos
        val follow = 1f - exp(-seconds / smoothingSeconds)
        smoothX += (gx - smoothX) * follow
        smoothY += (gy - smoothY) * follow
        val recenter = 1f - exp(-seconds / recenterSeconds)
        restX += (smoothX - restX) * recenter
        restY += (smoothY - restY) * recenter
        // The sensor reads the reaction to gravity, so gravity pulls towards -x and -y: covers drift to the low side.
        val x = (-(smoothX - restX) / range).coerceIn(-1f, 1f)
        val y = ((smoothY - restY) / range).coerceIn(-1f, 1f)
        if (abs(x - sentX) < deadZone && abs(y - sentY) < deadZone) return null
        sentX = x
        sentY = y
        return Offset(x, y)
    }
}

/**
 * The Brink mark with the top podcasts sprinkled around it in Material 3 Expressive shapes, drifting a little as the
 * phone tilts. Offline, or until the chart arrives, the mark shows on its own.
 */
@Composable
internal fun BrinkWelcomeCollage(shows: List<Show>, modifier: Modifier = Modifier) {
    val device = rememberBrinkDeviceProfile()
    val covers = remember(shows, device.constrained) { BrinkWelcomeCollagePolicy.covers(shows, device.constrained) }
    BoxWithConstraints(modifier.clearAndSetSemantics { }) {
        if (maxHeight < BrinkWelcomeCollagePolicy.MinimumHeight) {
            if (maxHeight >= 48.dp) WelcomeMark(Modifier.align(Alignment.Center).size(minOf(maxHeight, 88.dp)))
            return@BoxWithConstraints
        }
        val policy = BrinkWelcomeCollagePolicy
        val grid = min(maxWidth.value, maxHeight.value / policy.GridHeight * 100f) / 100f
        val left = (maxWidth.value - grid * 100f) / 2f
        val top = (maxHeight.value - grid * policy.GridHeight) / 2f
        val density = LocalDensity.current
        fun place(x: Float, y: Float, side: Float) = with(density) {
            IntOffset((left + x * grid - side / 2f).dp.roundToPx(), (top + y * grid - side / 2f).dp.roundToPx())
        }
        if (covers.isNotEmpty()) {
            val tilt = rememberBrinkTilt(enabled = device.decorativeEffects)
            covers.forEachIndexed { index, show ->
                val slot = policy.slots[index]
                val side = slot.diameter * grid
                val position = place(slot.x, slot.y, side)
                key(show.feedUrl) {
                    WelcomeCover(show, slot, index, animate = device.decorativeEffects, tilt = tilt,
                        modifier = Modifier.offset { position }.size(side.dp))
                }
            }
        }
        val markSide = policy.MarkSide * grid
        val markPosition = place(policy.MarkX, policy.MarkY, markSide)
        WelcomeMark(Modifier.offset { markPosition }.size(markSide.dp))
    }
}

@Composable
private fun WelcomeMark(modifier: Modifier) {
    BoxWithConstraints(modifier) {
        Image(painterResource(R.drawable.brink_welcome_mark), contentDescription = null,
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(maxWidth * .225f)))
    }
}

@Composable
private fun WelcomeCover(show: Show, slot: BrinkWelcomeSlot, index: Int, animate: Boolean, tilt: () -> Offset, modifier: Modifier) {
    val appear = remember { Animatable(0f) }
    var loaded by remember { mutableStateOf(false) }
    val pop = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    val shape = slot.polygon().toShape()
    val travel = with(LocalDensity.current) { 14.dp.toPx() }
    LaunchedEffect(loaded, animate) {
        if (!loaded) return@LaunchedEffect
        if (!animate || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            appear.snapTo(1f)
            return@LaunchedEffect
        }
        // Cached art arrives all at once, so stagger the pops by rank.
        delay(index * 45L)
        appear.animateTo(1f, pop)
    }
    val context = LocalContext.current
    val model = remember(context, show.artworkUrl) {
        ImageRequest.Builder(context).data(show.artworkUrl).size(BrinkArtworkSizing.LIBRARY_BUCKET).build()
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        onSuccess = { loaded = true },
        modifier = modifier.graphicsLayer {
            val shift = tilt()
            val shown = appear.value
            translationX = shift.x * slot.depth * travel
            translationY = shift.y * slot.depth * travel
            rotationZ = slot.rotation + shift.x * slot.depth * 3f
            scaleX = .55f + .45f * shown
            scaleY = .55f + .45f * shown
            alpha = shown.coerceIn(0f, 1f)
            this.shape = shape
            clip = true
        },
    )
}

/**
 * A springy -1..1 tilt offset from the gravity sensor, read only inside graphics layers so tilting never recomposes.
 * Listens only while the screen is resumed, and not at all on constrained phones or with animations turned off.
 */
@Composable
private fun rememberBrinkTilt(enabled: Boolean): () -> Offset {
    val tilt = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The activity handles rotation itself, so restart with the new display rotation instead of being recreated.
    val orientation = LocalConfiguration.current.orientation
    LaunchedEffect(enabled, lifecycle, orientation) {
        if (!enabled || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        val sensors = context.getSystemService(SensorManager::class.java) ?: return@LaunchedEffect
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@LaunchedEffect
        val follow = spring<Offset>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Coming back from the background starts from rest instead of jumping from the old pose.
            tilt.snapTo(Offset.Zero)
            val rotation = brinkDisplayRotation(context)
            val tracker = BrinkTiltTracker()
            callbackFlow {
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val (x, y) = brinkScreenAxes(event.values[0], event.values[1], rotation)
                        tracker.update(x, y, event.timestamp)?.let { trySend(it) }
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
                awaitClose { sensors.unregisterListener(listener) }
            }.collectLatest { target -> tilt.animateTo(target, follow) }
        }
    }
    return { tilt.value }
}

private fun brinkDisplayRotation(context: Context): Int = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display.rotation
    else @Suppress("DEPRECATION") context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
}.getOrNull() ?: Surface.ROTATION_0

/** Sensor axes follow the device's natural orientation; the collage follows the screen. */
internal fun brinkScreenAxes(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
    Surface.ROTATION_90 -> -y to x
    Surface.ROTATION_180 -> -x to -y
    Surface.ROTATION_270 -> y to -x
    else -> x to y
}
