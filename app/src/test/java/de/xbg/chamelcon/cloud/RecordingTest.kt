package de.xbg.chamelcon.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a recording goes: the switches "also record to the phone / to the cloud" and record only. */
class RecordingTest {
    private fun choose(recordOnly: Boolean, cloudOn: Boolean = false, cloudSetUp: Boolean = cloudOn, phoneOn: Boolean = false) =
        Recording.choose(recordOnly, cloudOn, cloudSetUp, phoneOn)

    @Test fun besideALiveStreamOnlyWhatIsTicked() {
        assertFalse(choose(recordOnly = false).any)
        assertFalse(choose(recordOnly = false, cloudSetUp = true).any)   // bucket set up, switch off
        assertEquals(Recording.Targets(cloud = false, phone = true), choose(recordOnly = false, phoneOn = true))
        assertEquals(Recording.Targets(cloud = true, phone = false), choose(recordOnly = false, cloudOn = true))
        assertEquals(Recording.Targets(cloud = true, phone = true), choose(recordOnly = false, cloudOn = true, phoneOn = true))
    }

    @Test fun recordOnlyAlwaysRecordsSomewhere() {
        // Nothing set up, nothing ticked: the phone. No bucket is needed to record.
        assertEquals(Recording.Targets(cloud = false, phone = true), choose(recordOnly = true))
        // A bucket is set up and nothing is ticked: the cloud, as before the phone could be chosen.
        assertEquals(Recording.Targets(cloud = true, phone = false), choose(recordOnly = true, cloudSetUp = true))
        // Ticked boxes decide.
        assertEquals(Recording.Targets(cloud = false, phone = true), choose(recordOnly = true, cloudSetUp = true, phoneOn = true))
        assertEquals(Recording.Targets(cloud = true, phone = true), choose(recordOnly = true, cloudOn = true, phoneOn = true))
        assertTrue(choose(recordOnly = true, cloudOn = true).cloud)
    }

    @Test fun labels() {
        assertEquals("the phone", Recording.Targets(cloud = false, phone = true).label())
        assertEquals("the cloud", Recording.Targets(cloud = true, phone = false).label())
        assertEquals("the phone and the cloud", Recording.Targets(cloud = true, phone = true).label())
    }

    @Test fun phoneFileNames() {
        assertEquals("Chamelcon_20261204_153000_falcon.mp4", PhoneRecording.fileName("20261204_153000_falcon", 1))
        assertEquals("Chamelcon_20261204_153000_falcon_2.mp4", PhoneRecording.fileName("20261204_153000_falcon", 2))
        assertTrue(CloudUploads.sessionName("phone").matches(Regex("\\d{8}_\\d{6}_phone")))
    }
}
