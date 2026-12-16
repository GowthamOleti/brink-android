@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal data class BrinkStripArtwork(val episodeId: String, val resource: Int, val url: String, val fallbackUrl: String)

/** The full entrance needs decorative effects, and steps down in Battery Saver or when the phone is critically hot. */
internal fun brinkStripDetailedMotion(context: Context, decorative: Boolean): Boolean {
    if (!decorative) return false
    val power = context.getSystemService(PowerManager::class.java) ?: return true
    val hot = Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL
    return !hot && !power.isPowerSaveMode
}

/**
 * [playbackRequested] marks a strip that appears because playback was just requested; a restored, paused episode
 * appears docked. [revealedEpisodeId] is the last episode whose entrance finished, so a remount does not replay it.
 * Every episode change plays the entrance.
 */
@Composable
internal fun rememberBrinkPlayerStripMotion(artwork: BrinkStripArtwork, playbackRequested: Boolean,
    revealedEpisodeId: String?, onRevealed: (String) -> Unit): BrinkPlayerStripMotion {
    val context = LocalContext.current
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val motion = remember {
        val entering = playbackRequested && revealedEpisodeId != artwork.episodeId
        BrinkPlayerStripMotion(artwork, entering, entering && brinkStripDetailedMotion(context, decorative))
    }
    val scheme = MaterialTheme.motionScheme
    val latestArtwork by rememberUpdatedState(artwork)
    val reveal by rememberUpdatedState(onRevealed)
    SideEffect { motion.refreshArtwork(artwork) }
    LaunchedEffect(artwork.episodeId) {
        val episodeId = artwork.episodeId
        val animate = revealedEpisodeId != episodeId && (playbackRequested || motion.artwork.episodeId != episodeId)
        val durationScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        motion.present(latestArtwork, animate && durationScale > 0f, brinkStripDetailedMotion(context, decorative),
            scheme, durationScale)
        motion.refreshArtwork(latestArtwork)
        // Only a finished entrance counts: one cut short by a remount plays again.
        reveal(episodeId)
    }
    return motion
}

/**
 * The cover rises to the center of the band, holds while light crosses it, then docks at the leading edge.
 * Timing follows the iOS strip: 150 ms pause, a 1.1 s rise, a 1 s hold, a 1.8 s sweep, then a 0.55 s settle.
 */
@Stable
internal class BrinkPlayerStripMotion(initial: BrinkStripArtwork, entering: Boolean, detailedEntrance: Boolean) {
    var artwork by mutableStateOf(initial)
        private set

    // A single cover path with stops for its start, center, dock, and episode-swap exit.
    // An entering strip starts hidden, so its first frame does not show the cover docked.
    private val travel = Animatable(if (entering) 0f else 2f, visibilityThreshold = .005f)
    private val controls = Animatable(if (detailedEntrance) 0f else 1f)
    private val sheen = Animatable(-1f)
    private var detailed by mutableStateOf(detailedEntrance)
    var showingSheen by mutableStateOf(false)
        private set

    fun refreshArtwork(latest: BrinkStripArtwork) {
        if (artwork.episodeId == latest.episodeId) artwork = latest
    }

    /** The artwork moves on its own layer. The controls fade while it holds the center, but stay enabled. */
    suspend fun present(next: BrinkStripArtwork, animate: Boolean, useDetailedMotion: Boolean, scheme: MotionScheme,
        durationScale: Float) {
        showingSheen = false
        if (!animate) {
            artwork = next
            detailed = false
            travel.snapTo(2f)
            controls.snapTo(1f)
            return
        }
        if (artwork.episodeId != next.episodeId && travel.value >= 1.99f) coroutineScope {
            // The outgoing cover slides away. The controls leave with it only when the full entrance follows.
            if (useDetailedMotion) launch { controls.animateTo(0f, scheme.fastEffectsSpec()) }
            travel.animateTo(3f, scheme.fastEffectsSpec())
        }
        artwork = next
        detailed = useDetailedMotion
        travel.snapTo(0f)
        if (!detailed) {
            controls.snapTo(1f)
            travel.animateTo(2f, scheme.fastSpatialSpec())
            return
        }
        controls.snapTo(0f)
        sheen.snapTo(-1f)
        // Compose scales the animations by the animator duration scale; the pauses between them are scaled here.
        fun scaled(millis: Int) = (millis * durationScale).toLong()
        delay(scaled(150))
        coroutineScope {
            launch { travel.animateTo(1f, spring(dampingRatio = .82f, stiffness = 33f)) }
            // The glow holds before the light crosses, so the sweep reads as its own beat.
            delay(scaled(1_000))
            showingSheen = true
            sheen.animateTo(1f, tween(1_800, easing = LinearEasing))
            showingSheen = false
            // Let the bright band clear the cover before it settles.
            delay(scaled(150))
        }
        coroutineScope {
            launch { travel.animateTo(2f, spring(dampingRatio = .86f, stiffness = 131f)) }
            delay(scaled(120))
            controls.animateTo(1f, tween(450, easing = LinearOutSlowInEasing))
        }
        detailed = false
    }

    /** Visual only: the controls keep their semantics and taps, so playback can be paused during the entrance. */
    fun Modifier.controlsLayer(): Modifier = graphicsLayer {
        val shown = controls.value
        alpha = shown
        translationY = 5.dp.toPx() * (1f - shown)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }

    fun Modifier.artworkLayer(centerTravel: Dp, direction: Float): Modifier = graphicsLayer {
        val position = travel.value
        val exit = (position - 2f).coerceIn(0f, 1f)
        val entrance = (position / 2f).coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
        if (detailed) {
            val rise = position.coerceIn(0f, 1f)
            val settle = (position - 1f).coerceIn(0f, 1f)
            translationX = direction * (centerTravel.toPx() * (1f - settle) - 18.dp.toPx() * exit)
            translationY = 80.dp.toPx() * (1f - rise)
            val scale = lerp(.4f, 1.08f, rise) - .08f * settle
            scaleX = scale
            scaleY = scale
            rotationZ = -10f * direction * (1f - settle)
            alpha = rise * (1f - exit)
        } else {
            translationX = -18.dp.toPx() * direction * exit
            translationY = 24.dp.toPx() * (1f - entrance)
            alpha = entrance * (1f - exit)
        }
    }.then(if (detailed) Modifier.drawWithCache {
        val radius = size.minDimension * .82f
        val halo = Brush.radialGradient(listOf(Color.White.copy(alpha = .24f), Color.Transparent), size.center, radius)
        onDrawBehind {
            val bloom = (1f - kotlin.math.abs(1f - travel.value)).coerceIn(0f, 1f)
            if (bloom > 0f) drawCircle(halo, radius = radius, alpha = bloom)
        }
    } else Modifier)

    fun Modifier.sheenLayer(cornerRadius: Dp): Modifier = drawWithCache {
        // The iOS sweep is a nearly upright beam with a bright core and soft edges.
        val angle = -5.0 * PI / 180.0
        val spread = Offset(cos(angle).toFloat(), sin(angle).toFloat()) * 26.dp.toPx()
        val center = Offset(0f, size.height / 2f)
        val clear = Color.White.copy(alpha = 0f)
        val edge = Color.White.copy(alpha = .12f)
        val shoulder = Color.White.copy(alpha = .50f)
        val core = Color.White.copy(alpha = .76f)
        val brush = Brush.linearGradient(
            0f to clear, .18f to edge, .32f to shoulder, .40f to core,
            .60f to core, .68f to shoulder, .82f to edge, 1f to clear,
            start = center - spread, end = center + spread,
        )
        val travel = size.width + 32.dp.toPx()
        val radius = CornerRadius(cornerRadius.toPx())
        onDrawWithContent {
            drawContent()
            val x = size.width / 2f + sheen.value * travel
            // Move the gradient through the stationary rounded cover, including past both edges.
            translate(left = x) {
                drawRoundRect(brush, topLeft = Offset(-x, 0f), size = size, cornerRadius = radius)
            }
        }
    }
}
