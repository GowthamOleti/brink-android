package club.cred.brink

import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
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

internal data class BrinkStripArtwork(val episodeId: String, val resource: Int, val url: String, val fallbackUrl: String)

@Composable
internal fun rememberBrinkPlayerStripMotion(artwork: BrinkStripArtwork, playbackRequested: Boolean,
    revealedEpisodeId: String?, onRevealed: (String) -> Unit): BrinkPlayerStripMotion {
    val context = LocalContext.current
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val motion = remember { BrinkPlayerStripMotion(artwork, playbackRequested && revealedEpisodeId != artwork.episodeId) }
    val latestArtwork by rememberUpdatedState(artwork)
    val reveal by rememberUpdatedState(onRevealed)
    SideEffect { motion.refreshArtwork(artwork) }
    LaunchedEffect(artwork.episodeId) {
        val animate = revealedEpisodeId != artwork.episodeId && (playbackRequested || motion.artwork.episodeId != artwork.episodeId)
        val durationScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val power = context.getSystemService(PowerManager::class.java)
        val hot = Build.VERSION.SDK_INT >= 29 && (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_CRITICAL
        motion.present(latestArtwork, animate && durationScale > 0f, decorative && !hot && power?.isPowerSaveMode != true, durationScale)
        motion.refreshArtwork(latestArtwork)
        reveal(artwork.episodeId)
    }
    return motion
}

/** The cover travels from below the center of the band, catches light, then docks at the leading edge. */
@Stable
internal class BrinkPlayerStripMotion(initial: BrinkStripArtwork, animated: Boolean) {
    var artwork by mutableStateOf(initial)
        private set

    // A single cover path with stops for its start, center, dock, and episode-swap exit.
    private val travel = Animatable(if (animated) 0f else 2f, visibilityThreshold = .005f)
    private val controls = Animatable(if (animated) 0f else 1f)
    private val sheen = Animatable(-1f)
    private var detailed by mutableStateOf(false)
    var showingSheen by mutableStateOf(false)
        private set
    val controlsReady by derivedStateOf { controls.value >= .7f }

    fun refreshArtwork(latest: BrinkStripArtwork) {
        if (artwork.episodeId == latest.episodeId) artwork = latest
    }

    suspend fun present(next: BrinkStripArtwork, animate: Boolean, useDetailedMotion: Boolean, durationScale: Float) {
        showingSheen = false
        if (!animate) {
            artwork = next
            detailed = false
            travel.snapTo(2f)
            controls.snapTo(1f)
            return
        }
        if (artwork.episodeId != next.episodeId && travel.value >= 1.99f) coroutineScope {
            launch { controls.animateTo(0f, tween(120)) }
            travel.animateTo(3f, tween(120, easing = FastOutLinearInEasing))
        }
        artwork = next
        detailed = useDetailedMotion
        travel.snapTo(0f)
        controls.snapTo(0f)
        if (!detailed) {
            coroutineScope {
                launch { travel.animateTo(2f, tween(200, easing = LinearOutSlowInEasing)) }
                controls.animateTo(1f, tween(200, easing = LinearOutSlowInEasing))
            }
            return
        }
        delay((150 * durationScale).toLong())
        coroutineScope {
            launch { travel.animateTo(1f, spring(dampingRatio = .82f, stiffness = 33f)) }
            delay((1_000 * durationScale).toLong())
        }
        sheen.snapTo(-1f)
        showingSheen = true
        sheen.animateTo(1f, tween(1_800, easing = LinearEasing))
        showingSheen = false
        delay((150 * durationScale).toLong())
        coroutineScope {
            launch { travel.animateTo(2f, spring(dampingRatio = .86f, stiffness = 131f)) }
            delay((120 * durationScale).toLong())
            controls.animateTo(1f, tween(450, easing = LinearOutSlowInEasing))
        }
        detailed = false
    }

    fun artworkLayer(centerTravel: Dp, direction: Float, tint: Color): Modifier = Modifier.graphicsLayer {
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
        val halo = Brush.radialGradient(listOf(tint.copy(alpha = .72f), Color.Transparent), size.center, radius)
        onDrawBehind {
            val bloom = (1f - kotlin.math.abs(1f - travel.value)).coerceIn(0f, 1f)
            if (bloom > 0f) drawCircle(halo, radius = radius, alpha = bloom)
        }
    } else Modifier)

    fun controlsLayer(): Modifier = Modifier.graphicsLayer {
        alpha = controls.value
        translationY = 5.dp.toPx() * (1f - alpha)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }

    fun sheenLayer(): Modifier = Modifier.drawWithCache {
        val brush = Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = .25f), Color.Transparent),
            start = Offset(0f, size.height), end = Offset(size.width, 0f))
        onDrawWithContent {
            drawContent()
            translate(left = sheen.value * size.width * 1.55f) { drawRect(brush) }
        }
    }
}
