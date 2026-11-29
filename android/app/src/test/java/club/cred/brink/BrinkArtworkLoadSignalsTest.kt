package club.cred.brink

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableIntStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkArtworkLoadSignalsTest {
    @Test fun artworkCompletionRetriesOnlyMatchingMountedPalettes() {
        val key = BrinkArtworkLoadSignals.key(1, "https://example.com/first.jpg")
        val first = mutableIntStateOf(0)
        val duplicate = mutableIntStateOf(0)
        val other = mutableIntStateOf(0)
        val otherKey = BrinkArtworkLoadSignals.key(1, "https://example.com/other.jpg")
        BrinkArtworkLoadSignals.subscribe(key, first)
        BrinkArtworkLoadSignals.subscribe(key, duplicate)
        BrinkArtworkLoadSignals.subscribe(otherKey, other)
        try {
            BrinkArtworkLoadSignals.loaded(key)
            assertEquals(1, first.intValue)
            assertEquals(1, duplicate.intValue)
            assertEquals(0, other.intValue)
            BrinkArtworkLoadSignals.unsubscribe(key, first)
            BrinkArtworkLoadSignals.loaded(key)
            assertEquals(1, first.intValue)
            assertEquals(2, duplicate.intValue)
        } finally {
            BrinkArtworkLoadSignals.unsubscribe(key, first)
            BrinkArtworkLoadSignals.unsubscribe(key, duplicate)
            BrinkArtworkLoadSignals.unsubscribe(otherKey, other)
        }
    }

    @Test fun displayedCoverIsAvailableForSamplingWithoutAnImageCacheKey() {
        val key = BrinkArtworkLoadSignals.key(1, "https://example.com/displayed.jpg")
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        BrinkArtworkLoadSignals.loaded(key, bitmap = bitmap, generation = 4)

        assertNull(BrinkArtworkLoadSignals.placeholder(key))
        assertSame(bitmap, BrinkArtworkLoadSignals.displayedBitmap(key, generation = 4))
        assertNull(BrinkArtworkLoadSignals.displayedBitmap(key, generation = 5))
    }
}
