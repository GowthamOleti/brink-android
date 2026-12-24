package club.cred.brink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorSpace
import android.net.Uri
import androidx.media3.common.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrinkSessionArtworkTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun android17PublishesProviderArtworkInsteadOfExternalOrEmbeddedArtwork() {
        val original = MediaMetadata.Builder().setTitle("Episode").setArtist("Publisher")
            .setArtworkUri(Uri.parse("https://example.org/cover.png"))
            .setArtworkData(byteArrayOf(1), MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()

        val safe = brinkSessionArtwork(app, original, "episode/1", true, sdk = 37)

        assertEquals(BrinkAutoArtworkProvider.episodeUri(app, "episode/1"), safe.artworkUri)
        assertNull(safe.artworkData)
        assertEquals(original.title, safe.title)
        assertEquals(original.artist, safe.artist)
        assertEquals("https", original.artworkUri?.scheme)
        assertSame(original, brinkSessionArtwork(app, original, "episode/1", true, sdk = 36))
        assertNull(brinkSessionArtwork(app, original, null, true, sdk = 37).artworkUri)
        assertNull(brinkSessionArtwork(app, original, "invalid\nid", true, sdk = 37).artworkUri)
    }

    @Test fun hiddenArtworkClearsBothFieldsAndPackagedFallbackRemainsAvailable() {
        val local = MediaMetadata.Builder().setArtworkUri(Uri.parse("android.resource://${app.packageName}/123"))
            .build()
        assertSame(local, brinkSessionArtwork(app, local, "episode", true, sdk = 37))
        val withBytes = local.buildUpon().setArtworkData(byteArrayOf(1), MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
        val hidden = brinkSessionArtwork(app, withBytes, "episode", false, sdk = 37)
        assertNull(hidden.artworkUri)
        assertNull(hidden.artworkData)
    }

    @Test fun unavailablePublisherCoverUsesBoundedSrgbFallbackOrNoArtwork() {
        val unavailable = "https://example.invalid/session-artwork-cache-miss"
        val fallback = CompletableFuture.supplyAsync {
            BrinkSurfaceArtwork.load(app, unavailable, R.drawable.ic_launcher_foreground, 128)
                ?.let(::brinkSrgbArtworkPng)
        }.get(5, TimeUnit.SECONDS)
        val bytes = requireNotNull(fallback)
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), decoded.colorSpace)
        assertEquals(128, decoded.width)
        assertEquals(128, decoded.height)

        val noFallback = CompletableFuture.supplyAsync {
            BrinkSurfaceArtwork.load(app, unavailable, Int.MAX_VALUE, 128)
                ?.let(::brinkSrgbArtworkPng)
        }.get(5, TimeUnit.SECONDS)
        assertNull(noFallback)
    }

    @Test fun wideGamutCoverIsEncodedWithSrgbWithoutChangingItsVisiblePixels() {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val cover = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888, true, p3)
        cover.density = 420
        cover.eraseColor(Color.TRANSPARENT)
        cover.setPixel(2, 1, Color.rgb(172, 87, 43))
        val expected = cover.getPixel(2, 1)
        val bytes = requireNotNull(brinkSrgbArtworkPng(cover))
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))

        assertEquals(srgb, decoded.colorSpace)
        assertEquals(3, decoded.width)
        assertEquals(2, decoded.height)
        assertEquals(Color.TRANSPARENT, decoded.getPixel(0, 0))
        val pixel = decoded.getPixel(2, 1)
        assertTrue(kotlin.math.abs(Color.red(expected) - Color.red(pixel)) <= 2)
        assertTrue(kotlin.math.abs(Color.green(expected) - Color.green(pixel)) <= 2)
        assertTrue(kotlin.math.abs(Color.blue(expected) - Color.blue(pixel)) <= 2)
        assertFalse(cover.isRecycled)
    }
}
