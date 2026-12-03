package de.xbg.chameleonstream.falcon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FalconFilesTest {
    @Test fun sortsByDateNotByWeekdayName() {
        val wed = FalconFiles.parseTime("Wed, 02 Dec 2026 22:14:36 GMT")
        val thu = FalconFiles.parseTime("Thu, 03 Dec 2026 08:00:00 GMT")
        val fri = FalconFiles.parseTime("Fri, 27 Nov 2026 10:00:00 GMT")
        assertTrue(thu > wed && wed > fri)          // as text "Wed" > "Thu" > "Fri" would be wrong
        assertEquals(0L, FalconFiles.parseTime("garbage"))
    }
}
