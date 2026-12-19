package club.cred.brink

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class BrinkHoldSpeedTest {
    @Test fun releaseEasesBackToExactCustomRate() {
        val rates = mutableListOf(1.37f)
        runBlocking {
            val hold = BrinkHoldSpeed(this, { rates.last() }, { rates.add(it) })
            assertTrue(hold.begin("a"))
            assertEquals(2f, rates.last())
            hold.release("a")
            assertNull(hold.heldEpisode)
        }
        assertEquals(1.37f, rates.last())
        assertTrue(rates.size > 3)
        assertTrue(rates.drop(1).zipWithNext().all { (a, b) -> a > b })
    }

    @Test fun pauseRestoresImmediatelyAndExternalChangesWin() = runBlocking {
        var rate = 1.6f
        var episode = "a"
        val hold = BrinkHoldSpeed(this, { id -> rate.takeIf { id == episode } }, { rate = it })
        assertTrue(hold.begin("a"))
        hold.onPlayerChanged(false)
        assertEquals(1.6f, rate)
        assertTrue(hold.begin("a"))
        rate = 1.1f
        hold.onPlayerChanged(true)
        hold.release("a")
        assertNull(hold.heldEpisode)
        assertEquals(1.1f, rate)
        assertTrue(hold.begin("a"))
        episode = "b"
        rate = 1.75f
        hold.onPlayerChanged(true)
        assertNull(hold.heldEpisode)
        assertEquals(1.75f, rate)
    }

    @Test fun secondHoldDuringRampKeepsOriginalSpeed() {
        var rate = 1.25f
        runBlocking {
            val returning = Channel<Unit>(Channel.CONFLATED)
            val hold = BrinkHoldSpeed(this, { rate }, {
                rate = it
                if (it < 2f) returning.trySend(Unit)
            })
            hold.begin("a")
            hold.release("a")
            kotlinx.coroutines.withTimeout(2000) { returning.receive() }
            assertTrue(hold.begin("a"))
            hold.release("a")
        }
        assertEquals(1.25f, rate)
    }

    @Test fun neverSlowsFasterPlaybackOrTargetsMissingItem() = runBlocking {
        val hold = BrinkHoldSpeed(this, { if (it == "a") 2.5f else null }, { fail() })
        assertFalse(hold.begin("a"))
        assertFalse(hold.begin("b"))
    }
}
