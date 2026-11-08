package club.cred.brink

import androidx.compose.runtime.mutableIntStateOf
import org.junit.Assert.assertEquals
import org.junit.Test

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
}
