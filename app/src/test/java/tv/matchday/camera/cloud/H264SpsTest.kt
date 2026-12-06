package tv.matchday.camera.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class H264SpsTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /** SPS sent by the Falcon (firmware 6.2.1), High profile with frame cropping. */
    @Test fun falconSizes() {
        assertEquals(1280 to 720, H264Sps.size(hex("67640028ac1b1aa05005ba10000003001000000303c8f08042a0")))
        assertEquals(1920 to 1080, H264Sps.size(hex("67640028ac1b1aa0780227e584000003000400000300f23c2010a8")))
    }

    @Test fun aacConfig() {
        assertEquals("1190", FalconRecordingSink.audioSpecificConfig(48000, 2).joinToString("") { "%02x".format(it) })
    }

    @Test fun garbage() { assertNull(H264Sps.size(hex("6764"))) }
}
