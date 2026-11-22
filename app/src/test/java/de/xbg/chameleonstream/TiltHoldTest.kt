package de.xbg.chameleonstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TiltHoldTest {
    private val text = "Frame60 fps10 SZ2 Yaw0.0 Pit11.6\nAFilterP0 mot0"

    @Test fun parsesDebugText() {
        assertEquals(11.6f, TiltHold.parsePitch(text)!!, 0.001f)
        assertEquals(2, TiltHold.parseTargets(text))
        assertEquals(-7.8f, TiltHold.parsePitch("SZ0 Yaw0.0 Pit-7.8")!!, 0.001f)
        assertNull(TiltHold.parsePitch("SDKStart"))
    }

    @Test fun waitsForFirmwareMoveThenDrivesUp() {
        val h = TiltHold(settleFrames = 3)
        h.target = 4f
        h.arm()
        // firmware ramp 0 -> 11.6: nothing sent
        for (p in listOf(0f, 3f, 6f, 9f, 11f)) assertNull(h.onPitch(p))
        // settled at 11.6 for 3 frames
        assertNull(h.onPitch(11.6f)); assertNull(h.onPitch(11.6f)); assertNull(h.onPitch(11.6f))
        val s = h.onPitch(11.6f)!!
        assertTrue("up = negative speed", s < 0)
        assertEquals(-300, s)                     // far away: max speed
        assertEquals(-80, h.onPitch(4.8f))        // close: minimum speed
        assertEquals(0, h.onPitch(4.2f))          // within tolerance: stop
        assertFalse(h.active)
        assertNull(h.onPitch(4.2f))
    }

    @Test fun drivesDownWhenTargetBelow() {
        val h = TiltHold(settleFrames = 1)
        h.target = 20f
        h.arm()
        h.onPitch(11.6f); assertTrue(h.onPitch(11.6f)!! > 0)
    }

    @Test fun inactiveWithoutTargetOrAfterCancel() {
        val h = TiltHold(settleFrames = 1)
        h.arm(); assertFalse(h.active); assertNull(h.onPitch(5f))
        h.target = 0f; h.arm(); h.cancel(); assertNull(h.onPitch(5f))
    }

    @Test fun timesOut() {
        val h = TiltHold(settleFrames = 100, timeoutFrames = 5)
        h.target = 0f; h.arm()
        repeat(5) { h.onPitch(it.toFloat()) }
        assertEquals(0, h.onPitch(9f)); assertFalse(h.active)
    }

    @Test fun describe() {
        assertEquals("11.6° down", TiltHold.describe(11.6f))
        assertEquals("4.0° up", TiltHold.describe(-4f))
        assertEquals("level", TiltHold.describe(0.1f))
    }
}
