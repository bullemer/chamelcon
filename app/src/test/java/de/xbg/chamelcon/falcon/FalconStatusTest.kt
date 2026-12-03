package de.xbg.chamelcon.falcon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Payloads as captured from a Falcon 6.2.1. */
class FalconStatusTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun modeList() {
        val m = FalconStatus.parseModeList(hex("000b000100000200000300000400000500000600000700000800000b00000c00002d01003200"))!!
        assertEquals(11, m.current)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 11, 12, 45, 50), m.supported)
        assertEquals("Football 11v11", FalconStatus.modeLabel(11))
        assertEquals("Mode 99", FalconStatus.modeLabel(99))
        assertEquals("none selected", FalconStatus.modeLabel(0))
    }

    @Test fun commands() {
        assertArrayEquals(hex("000b"), FalconStatus.setModePayload(11))
        // start with field boundary, as the XbotGo app sends it
        assertArrayEquals(hex("00010001"), FalconStatus.recordPayload(FalconStatus.RecordCmd.START))
        assertArrayEquals(hex("03010001"), FalconStatus.recordPayload(FalconStatus.RecordCmd.STOP))
    }

    @Test fun statusMessages() {
        assertEquals(FalconStatus.Battery(56, false), FalconStatus.parseBattery(hex("3800")))
        val idle = FalconStatus.parseRecord(hex("020000000000000000000000"))!!
        assertEquals(FalconStatus.RecState.IDLE, idle.state); assertEquals(0, idle.errorCode)
        val noCard = FalconStatus.parseRecord(hex("0203e900000000010000000000"))!!
        assertEquals(1001, noCard.errorCode)
        assertEquals("no SD card or SD card not ready", FalconStatus.recordError(noCard.errorCode))
        assertFalse(FalconStatus.sdPresent(ByteArray(13)))
        assertTrue(FalconStatus.sdPresent(hex("0100")))
    }
}
