package tv.matchday.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TuningTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun defaultsAreWhatTheXbotGoAppSent() {
        // captured: r e8 03 00 00 7a 00 00 00
        val frame = Protocol.sdkConfig(Tuning.CHAMELEON_SPEED_DEFAULT, Tuning.CHAMELEON_RANGE_DEFAULT)
        assertArrayEquals(hex("e80300007a000000"), frame.copyOfRange(5, 13))
    }

    @Test fun valuesStayInsideTheGimbalsLimits() {
        assertEquals(60, Tuning.range(10)); assertEquals(150, Tuning.range(400)); assertEquals(90, Tuning.range(90))
        assertEquals(200, Tuning.speed(0)); assertEquals(1000, Tuning.speed(5000)); assertEquals(650, Tuning.speed(650))
        assertEquals(40, Tuning.range(10, Tuning.FALCON_RANGE))
    }

    @Test fun sliderSteps() {
        assertEquals(18, Tuning.steps(Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP))
        assertEquals(16, Tuning.steps(Tuning.CHAMELEON_SPEED, Tuning.SPEED_STEP))
        assertEquals(60, Tuning.fromStep(0, Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP))
        assertEquals(150, Tuning.fromStep(18, Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP))
        // 122° is between two steps: the slider shows the nearer one (120°)
        assertEquals(12, Tuning.toStep(122, Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP))
        assertEquals(120, Tuning.fromStep(12, Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP))
        for (p in 0..16) assertEquals(p, Tuning.toStep(Tuning.fromStep(p, Tuning.CHAMELEON_SPEED, Tuning.SPEED_STEP), Tuning.CHAMELEON_SPEED, Tuning.SPEED_STEP))
    }

    @Test fun texts() {
        assertEquals("120°", Tuning.rangeText(120))
        assertEquals("no limit", Tuning.rangeText(Tuning.FALCON_NO_LIMIT))
        assertEquals("100 %", Tuning.speedText(1000)); assertEquals("20 %", Tuning.speedText(200)); assertEquals("65 %", Tuning.speedText(650))
    }
}
