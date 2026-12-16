package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class BrinkWakeTest {
    @Test fun expiredReplayedWrongInstallationAndMalformedPushCannotWake() {
        val nonce = UUID.randomUUID().toString()
        val proof = UUID.randomUUID().toString()
        assertTrue(BrinkWake.accepts(nonce, proof, proof, null, 200))
        assertFalse(BrinkWake.accepts(nonce, proof, proof, nonce, 200))
        assertFalse(BrinkWake.accepts(nonce, proof, proof, null, 15001))
        assertFalse(BrinkWake.accepts(nonce, proof, proof, null, -10000))
        assertFalse(BrinkWake.accepts(nonce, proof, "other", null, 50))
        assertFalse(BrinkWake.accepts(nonce, null, null, null, 50))
        assertFalse(BrinkWake.accepts("invalid", proof, proof, null, 100))
    }

    @Test fun standbyCanBeWokenAloneOrAsOneStepOfTransfer() {
        val source = BrinkPeer("a", "Phone", "Episode", true, true, 10000, 20000, 1.5, 1000, 5)
        val tv = BrinkPeer("b", "TV", "", false, false, 0, 0, 1.0, 0, 0, sleeping = true)
        val state = BrinkDevicesState("a", listOf(source, tv))
        assertEquals("Standby", tv.status(0))
        assertEquals("wake", state.actions(tv).single().action)
        val move = state.actions(source).single { it.to == tv.id }
        assertEquals("wake", move.action)
        assertEquals(source.rev, move.rev)
        assertEquals(source.id, move.from)
        val busy = state.copy(peers = state.peers + source.copy(id = "c"))
        assertFalse(busy.actions(source).any { it.to == tv.id })
    }
}
