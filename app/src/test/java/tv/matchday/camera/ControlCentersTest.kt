package tv.matchday.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.matchday.camera.ControlCenters.Advice

class ControlCentersTest {
    private val laptop = ControlCenter("Matchday Control Center on field-laptop", listOf("192.168.8.10", "192.168.8.20"), 5000, 8890, 1)
    private val other = ControlCenter("Matchday Control Center on spare", listOf("192.168.8.11"), 5000, 8890, 1)

    @Test fun announcementPortsComeFromTheTxtRecordOrTheUsualOnes() {
        val txt = mapOf("srt" to "9000".toByteArray(), "api" to "1".toByteArray(), "path" to "/".toByteArray())
        val c = ControlCenters.fromAnnouncement("Matchday Control Center on x", listOf("10.0.0.5"), 5000, txt)
        assertEquals(9000, c.srtPort)
        assertEquals(1, c.api)
        assertEquals("10.0.0.5:9000", c.addressText())
        // an older Control Center has no TXT entries; a broken one is ignored
        val old = ControlCenters.fromAnnouncement("Matchday dashboard on x", listOf("10.0.0.5"), 5000,
            mapOf("srt" to "nope".toByteArray(), "api" to null))
        assertEquals(StreamTarget.SRT_PORT, old.srtPort)
        assertNull(old.api)
        assertEquals("10.0.0.5", old.addressText())
    }

    @Test fun labelShowsTheComputerAndItsFirstAddress() {
        assertEquals("field-laptop · 192.168.8.10", laptop.label())
        assertEquals("Matchday dashboard on x · 1.2.3.4", ControlCenter("Matchday dashboard on x", listOf("1.2.3.4"), 5000, 8890, null).label())
    }

    @Test fun searchingUntilPatienceRunsOut() {
        assertEquals(Advice.Searching, ControlCenters.advise("", emptyList(), searchedLongEnough = false))
        assertEquals(Advice.NoneFound, ControlCenters.advise("", emptyList(), searchedLongEnough = true))
        assertEquals(Advice.NoneFound, ControlCenters.advise("192.168.1.50", emptyList(), searchedLongEnough = true))
    }

    @Test fun emptyFieldIsFilledOnlyWhenOneAnswers() {
        assertEquals(Advice.Fill(laptop), ControlCenters.advise("  ", listOf(laptop), false))
        assertEquals(Advice.Offer(listOf(laptop, other)), ControlCenters.advise("", listOf(laptop, other), false))
    }

    @Test fun typedAddressThatAnswersIsConfirmed() {
        assertEquals(Advice.Matches(laptop), ControlCenters.advise("192.168.8.10", listOf(other, laptop), false))
        assertEquals(Advice.Matches(laptop), ControlCenters.advise("192.168.8.10:8890", listOf(laptop), false))
        // its second address (cable and Wi-Fi on the same network) counts as well
        assertEquals(Advice.Matches(laptop), ControlCenters.advise("192.168.8.20", listOf(laptop), false))
        assertEquals(Advice.Matches(laptop),
            ControlCenters.advise("srt://192.168.8.10:8890?streamid=publish%3Acam2&latency=400000", listOf(laptop), false))
    }

    @Test fun otherAddressOrPortGetsAnOffer() {
        // the laptop moved to a new address, or the field has a different port
        assertEquals(Advice.Offer(listOf(laptop)), ControlCenters.advise("192.168.1.50", listOf(laptop), false))
        assertEquals(Advice.Offer(listOf(laptop)), ControlCenters.advise("192.168.8.10:9999", listOf(laptop), false))
        assertEquals(Advice.Offer(listOf(laptop)), ControlCenters.advise("not an address/", listOf(laptop), false))
    }

    @Test(expected = IllegalArgumentException::class)
    fun aControlCenterWithoutAddressIsRefused() {
        ControlCenter("x", emptyList(), 5000, 8890, 1)
    }
}
