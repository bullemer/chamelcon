package de.xbg.chameleonstream

import de.xbg.chameleonstream.GimbalWrites.Action
import de.xbg.chameleonstream.GimbalWrites.Result
import org.junit.Assert.*
import org.junit.Test

class GimbalWritesTest {
    @Test fun busyCommandRetainsItsPosition() {
        val queue = GimbalWrites()
        val first = Protocol.modelType(11)
        val second = Protocol.tracking(true)
        queue.add(first)
        queue.add(second)
        assertEquals(Action.RETRY, queue.pump { assertArrayEquals(first, it); Result.BUSY })
        assertEquals(Action.WAIT, queue.pump { assertArrayEquals(first, it); Result.ACCEPTED })
        queue.pump { error("Concurrent write") }
        queue.completed(true)
        queue.pump { assertArrayEquals(second, it); Result.ACCEPTED }
    }

    @Test fun disconnectWaitsForInflightThenSendsOnlyStop() {
        val queue = GimbalWrites()
        queue.add(Protocol.modelType(11))
        queue.pump { Result.ACCEPTED }
        queue.add(Protocol.tracking(true))
        queue.stopAfterCurrent()
        queue.stopAfterCurrent()
        queue.add(Protocol.motor(1, 100))
        queue.pump { error("Stop sent before pending write finished") }
        queue.completed(true)
        assertEquals(Action.RETRY, queue.pump { assertArrayEquals(Protocol.tracking(false), it); Result.BUSY })
        assertEquals(Action.WAIT, queue.pump { assertArrayEquals(Protocol.tracking(false), it); Result.ACCEPTED })
        queue.pump { error("Disconnected before stop completion") }
        queue.completed(true)
        assertEquals(Action.CLOSE, queue.pump { error("Unexpected write") })
    }

    @Test fun persistentBusyFailsAfterBoundedRetries() {
        val queue = GimbalWrites()
        queue.stopAfterCurrent()
        repeat(5) { assertEquals(Action.RETRY, queue.pump { Result.BUSY }) }
        assertEquals(Action.FAILED, queue.pump { Result.BUSY })
    }
}
