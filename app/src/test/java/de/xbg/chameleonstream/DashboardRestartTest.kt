package de.xbg.chameleonstream

import org.junit.Assert.*
import org.junit.Test

class DashboardRestartTest {
    @Test fun disruptiveChangesRequireConfirmedStandby() {
        for (tally in listOf(null, "live", "secondary", "returning", "unrecognized")) {
            assertFalse("Unexpected restart with tally $tally", dashboardRestartAllowed(tally))
        }
        assertTrue(dashboardRestartAllowed(""))
        assertTrue(dashboardRestartAllowed("selected"))
    }
}
