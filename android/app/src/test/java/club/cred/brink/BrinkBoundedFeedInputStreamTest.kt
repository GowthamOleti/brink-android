package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class BrinkBoundedFeedInputStreamTest {
    @Test fun exactBudgetCanReachEofAndZeroLengthReadConsumesNothing() {
        val stream = BrinkBoundedFeedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        assertEquals(0, stream.read(ByteArray(1), 0, 0))
        assertArrayEquals(byteArrayOf(1, 2, 3), stream.readBytes())
    }
    @Test fun oversizedResponseFailsDuringConsumptionBeforeAnAggregateBufferCanGrow() {
        val stream = BrinkBoundedFeedInputStream(ByteArrayInputStream(ByteArray(100)), 12)
        val buffer = ByteArray(8)
        assertEquals(8, stream.read(buffer))
        assertTrue(runCatching { stream.read(buffer) }.exceptionOrNull() is IOException)
    }
}
