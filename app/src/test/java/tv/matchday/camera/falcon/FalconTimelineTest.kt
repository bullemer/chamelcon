package tv.matchday.camera.falcon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FalconTimelineTest {
    @Test fun passesNormalStreamThrough() {
        val t = FalconTimeline()
        // video and audio interleaved, audio slightly behind video
        assertEquals(0L, t.map(0)); assertEquals(33L, t.map(33)); assertEquals(21L, t.map(21)); assertEquals(66L, t.map(66))
        assertEquals(0, t.restarts)
    }

    @Test fun continuesAfterClockRestart() {
        val t = FalconTimeline()
        t.map(0); t.map(60_000)  // forward jump of a minute: also a restart
        assertEquals(1, t.restarts)
        val before = t.map(60_033)  // next frame on that clock
        // the Falcon starts the push stream again: its clock is back at 0
        val a = t.map(0); val b = t.map(33); val audio = t.map(21)
        assertTrue(a > before); assertEquals(33L, b - a); assertEquals(21L, audio - a)
        assertEquals(2, t.restarts)
    }
}
