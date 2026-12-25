package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkPhase3ParityTest {

    private fun ep(
        id: String,
        showId: String = "show-1",
        audio: String = "https://cdn.example.com/$id.mp3",
        guid: String = "",
    ) = Episode(
        id = id,
        showId = showId,
        title = "Title $id",
        showTitle = "Show $showId",
        description = "",
        audio = audio,
        durationSeconds = 1200L,
        date = "2026-12-25",
        artwork = 0,
        guid = guid,
    )

    @Test
    fun normalizedAudioKeyUpgradesHttpLowercasesHostAndDropsFragment() {
        val a = BrinkQueueIdentity.normalizedAudioKey("  http://CDN.Example.COM:80/ep/1.mp3?token=abc#t=10 ")
        val b = BrinkQueueIdentity.normalizedAudioKey("https://cdn.example.com:443/ep/1.mp3?token=abc")
        assertEquals("https://cdn.example.com/ep/1.mp3?token=abc", a)
        assertEquals(a, b)

        assertEquals("", BrinkQueueIdentity.normalizedAudioKey(""))
        assertEquals("", BrinkQueueIdentity.normalizedAudioKey("   "))
        assertEquals("", BrinkQueueIdentity.normalizedAudioKey("content://media/external/audio/1"))
        assertEquals("", BrinkQueueIdentity.normalizedAudioKey("file:///storage/emulated/0/ep.mp3"))
    }

    @Test
    fun sameReleaseMatchesIdGuidAndAlternateAudioWithoutConflatingEditions() {
        val base = ep("e1", showId = "s1", audio = "http://cdn.example.com/ep1.mp3", guid = "guid-1")
        val sameId = ep("e1", showId = "s1", audio = "https://other.example.com/x.mp3")
        val sameGuidHosted = ep("e2", showId = "s1", audio = "https://hosted.example.com/ep1.mp3", guid = "guid-1")
        val sameAudioPreGuid = ep("e3", showId = "s2", audio = "https://CDN.EXAMPLE.COM/ep1.mp3#t=5", guid = "")
        val distinctEdition = ep("e4", showId = "s1", audio = "https://cdn.example.com/ep1-bonus.mp3", guid = "guid-1-bonus")
        val localA = ep("local-1", audio = "content://downloads/1")
        val localB = ep("local-2", audio = "content://downloads/1")

        assertTrue(BrinkQueueIdentity.sameRelease(base, sameId))
        assertTrue(BrinkQueueIdentity.sameRelease(base, sameGuidHosted))
        assertTrue(BrinkQueueIdentity.sameRelease(base, sameAudioPreGuid))
        assertFalse(BrinkQueueIdentity.sameRelease(base, distinctEdition))
        assertFalse(BrinkQueueIdentity.sameRelease(localA, localB))
        assertFalse(BrinkQueueIdentity.sameRelease(base, localA))
    }

    @Test
    fun deduplicatePendingExcludesCurrentAndPreservesEarliestOrder() {
        val current = ep("cur", showId = "s1", audio = "https://cdn.example.com/cur.mp3", guid = "g-cur")
        val currentAlt = ep("cur-alt", showId = "s1", audio = "https://mirror.example.com/cur.mp3", guid = "g-cur")
        val first = ep("p1", showId = "s1", audio = "http://cdn.example.com/p1.mp3")
        val second = ep("p2", showId = "s1", audio = "https://cdn.example.com/p2.mp3", guid = "g-p2")
        val firstDup = ep("p1-dup", showId = "s1", audio = "https://cdn.example.com/p1.mp3")
        val secondDup = ep("p2-dup", showId = "s1", audio = "https://mirror.example.com/p2.mp3", guid = "g-p2")
        val third = ep("p3", showId = "s2", audio = "https://cdn.example.com/p3.mp3")

        val kept = BrinkQueueIdentity.deduplicatePending(
            current = current,
            pending = listOf(currentAlt, first, second, firstDup, secondDup, third),
        )
        assertEquals(listOf("p1", "p2", "p3"), kept)
        assertEquals("p1", BrinkQueueIdentity.findMatchingId(firstDup, listOf(first, second, third)))
        assertNull(BrinkQueueIdentity.findMatchingId(ep("new"), listOf(first, second, third)))
    }

    @Test
    fun brinkPlusAccessStoreLocksSmartSkipForFreeAndUnlocksOnPurchase() {
        val store = BrinkPlusAccessStore(locks = true)
        assertFalse(store.unlocked.value)

        // Unchecked failure never unlocks or changes state.
        store.reportPlay(active = false, checked = false)
        assertFalse(store.unlocked.value)

        // Confirmed Play purchase unlocks.
        store.reportPlay(active = true, checked = true)
        assertTrue(store.unlocked.value)

        // Revoked Play purchase re-locks.
        store.reportPlay(active = false, checked = true)
        assertFalse(store.unlocked.value)

        // Linked Apple Brink+ unlocks independently.
        store.reportApple(true)
        assertTrue(store.unlocked.value)

        // Null Apple check preserves confirmed state; explicit false locks again.
        store.reportApple(null)
        assertTrue(store.unlocked.value)
        store.reportApple(false)
        assertFalse(store.unlocked.value)
    }
}
