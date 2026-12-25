package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal class ArtworkExtension {
    var image by mutableStateOf<ImageBitmap?>(null)
        private set
    var aspect by mutableFloatStateOf(1f)
    val onCover: (android.graphics.Bitmap?) -> Unit = { image = it?.asImageBitmap() }
}

internal fun brinkTopCrop(width: Int, height: Int, aspect: Float) = IntSize(
    (height * aspect).roundToInt().coerceIn(1, width),
    (width / aspect).roundToInt().coerceIn(1, height),
)

@Composable
internal fun rememberArtworkExtension(wide: Boolean, url: String): ArtworkExtension? {
    if (wide || url.isBlank() || android.os.Build.VERSION.SDK_INT < 31 || rememberBrinkDeviceProfile().constrained) return null
    return remember(url, LocalBrinkArtworkGeneration.current) { ArtworkExtension() }
}

@Composable
internal fun BrinkStretchedTop(height: Dp, extension: ArtworkExtension?) {
    val image = extension?.image
    if (image == null) {
        BrinkArtworkTopExtension(height)
        return
    }
    val top = LocalBrinkCoverTop.current ?: MaterialTheme.colorScheme.background
    val backing = if (BrinkArtworkTones.ink(top) == Color.White) Color.Black else Color.White
    Box {
        BrinkArtworkStrip(image, height, extension.aspect)
        Spacer(Modifier.matchParentSize().drawWithCache {
            val shade = Brush.verticalGradient(0f to backing.copy(alpha = .45f), 1f to backing.copy(alpha = 0f))
            onDrawBehind { drawRect(shade) }
        })
    }
}

/** Fade the same stretched row into the cover on Home and in the full player. */
@Composable
internal fun BrinkArtworkTopBlend(extension: ArtworkExtension?, coverHeight: Dp) {
    val image = extension?.image ?: return
    BrinkArtworkStrip(image, coverHeight * .115f, extension.aspect, fadeIntoCover = true)
}

// Match the cover's centered crop. Only the two narrow strips need a blur layer.
@Composable
internal fun BrinkArtworkStrip(image: ImageBitmap, height: Dp, aspect: Float = 1f, fadeIntoCover: Boolean = false) {
    val crop = brinkTopCrop(image.width, image.height, aspect)
    val offset = IntOffset((image.width - crop.width) / 2, (image.height - crop.height) / 2)
    val effect = if (!fadeIntoCover) Modifier else Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val mask = Brush.verticalGradient(
                0f to Color.Black, .1f to Color.Black, .3f to Color.Black.copy(alpha = .86f),
                .55f to Color.Black.copy(alpha = .5f), .8f to Color.Black.copy(alpha = .14f), 1f to Color.Transparent,
            )
            onDrawWithContent { drawContent(); drawRect(mask, blendMode = BlendMode.DstIn) }
        }
    Spacer(Modifier.fillMaxWidth().height(height).then(effect).blur(20.dp).drawWithCache {
        // Sample the same row on both sides of the join.
        val source = IntSize(crop.width, 1)
        val target = IntSize(size.width.toInt(), size.height.toInt())
        onDrawBehind {
            drawImage(image, srcOffset = offset, srcSize = source, dstSize = target, filterQuality = FilterQuality.None)
        }
    })
}
