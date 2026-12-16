package club.cred.brink

import androidx.core.graphics.createBitmap

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.*

internal fun brinkVoiceTint(color: Color): Color {
    val high = maxOf(color.red, color.green, color.blue)
    val low = minOf(color.red, color.green, color.blue)
    if (high == low) return Color.White
    val saturation = (high - low) / high
    if (saturation <= .12f && high <= .28f) return Color.White
    val brightness = maxOf(.55f, high)
    val scale = minOf(1f, saturation * 1.15f) * brightness / (high - low)
    fun lift(value: Float) = (brightness - (high - value) * scale).coerceIn(0f, 1f)
    return Color(lift(color.red), lift(color.green), lift(color.blue))
}

@Composable
internal fun BrinkStripVoiceGlow(modifier: Modifier, episodeId: String, color: Color, playing: Boolean) {
    if (!rememberBrinkExperience().value.voiceGlow || !rememberBrinkDeviceProfile().decorativeEffects) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current.applicationContext
    val signal = remember(episodeId) { BrinkVoiceSignal() }
    var level by remember(episodeId) { mutableFloatStateOf(0f) }
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lifecycle, signal, playing) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val window = if (playing) BrinkVoiceWindow() else null
            var tick = 0
            try {
                while (isActive) {
                    if (tick++ % 30 == 0) {
                        if (!brinkStripDetailedMotion(context, true)) {
                            if (window != null) brinkVoiceWindow.compareAndSet(window, null)
                            level = 0f
                            if (!playing) break
                            delay(1000)
                            tick = 0
                            continue
                        }
                        if (window != null) brinkVoiceWindow.set(window)
                    }
                    level = signal.advance(window?.read(signal.samples) == true)
                    if (level > 0f) time = (time + 1f / 30f) % (40f * PI.toFloat())
                    else if (!playing) break
                    delay(33)
                }
            } finally {
                if (window != null) brinkVoiceWindow.compareAndSet(window, null)
            }
        }
    }
    val tint = remember(color) { brinkVoiceTint(color).toArgb() and 0xffffff }
    val glow = remember { lazy { VoiceEdgeLight() } }
    Canvas(modifier) {
        if (level <= 0f) return@Canvas
        val light = glow.value
        light.render(tint, level, time, signal.bands)
        val height = 84.dp.roundToPx()
        drawImage(light.image, dstOffset = IntOffset(0, size.height.roundToInt() - height),
            dstSize = IntSize(size.width.roundToInt(), height))
    }
}

// Sample the smooth iOS voiceEdgeGlow field on a small reusable grid. Bilinear filtering
// fills the strip without a full-width blur, offscreen layer or API 33 shader requirement.
private class VoiceEdgeLight {
    private val width = 96
    private val height = 84
    private val bitmap = createBitmap(width, height)
    val image = bitmap.asImageBitmap()
    private val pixels = IntArray(width * height)
    private val falloff = FloatArray(1024) {
        val d = it / 512f
        exp(-22f * d) + .62f * exp(-4.6f * d)
    }

    fun render(tint: Int, level: Float, time: Float, bands: FloatArray) {
        val gain = level.pow(.62f) * 1.15f
        for (x in 0 until width) {
            val u = x.toFloat() / (width - 1)
            val i = (7 * u).toInt().coerceAtMost(6)
            val f = 7 * u - i
            val energy = bands[i] + (bands[i + 1] - bands[i]) * f * f * (3 - 2 * f)
            val a = .5f * sin(u * 4.3f - time * .90f)
            val b = .5f * sin(u * 7.1f - time * .55f + 1.4f)
            val flow = gain * (.89f + .22f * (a * .6f + b * .4f))
            val reach = ((.42f + 1.7f * energy) * (1 + .26f * (.7f * a + .3f * b))).coerceIn(.1f, .86f)
            val step = 512f / (height * reach)
            for (y in 0 until height) {
                val distance = (y * step).toInt().coerceAtMost(falloff.lastIndex)
                val alpha = (229.5f * minOf(1f, flow * falloff[distance])).roundToInt()
                pixels[(height - 1 - y) * width + x] = (alpha shl 24) or tint
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }
}
