package de.xbg.chameleonstream.falcon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers as captured from a Falcon 6.2.1. */
class FalconWifiTest {
    @Test fun scan() {
        val nets = FalconWifi.parseScan("""{"wifi_list":[{"password":true,"rssi":-51,"ssid":"Home_5GHZ"},{"password":true,"rssi":-79,"ssid":"Home"},{"password":false,"rssi":-60,"ssid":"Open \"Cafe\""},{"password":true,"rssi":-70,"ssid":"Home"},{"password":true,"rssi":-90,"ssid":""}],"wifi_number":5}""")
        assertEquals(listOf("Home_5GHZ", "Open \"Cafe\"", "Home"), nets.map { it.ssid })
        assertEquals(-70, nets[2].rssi)            // strongest of the duplicates
        assertFalse(nets[1].secured)
        assertEquals(4, nets[0].bars); assertEquals(2, nets[2].bars)
    }

    @Test fun saved() {
        val s = FalconWifi.parseSaved("""{"current_using_wifi":{"id":"8eb0","ssid":"Home"},"wifi_info":[{"id":"8eb0","ssid":"Home"},{"id":"77aa","ssid":"Pitch"}]}""")
        assertEquals("Home", s.current?.ssid)
        assertEquals(listOf("8eb0", "77aa"), s.list.map { it.id })
        val none = FalconWifi.parseSaved("""{"wifi_info":[]}""")
        assertNull(none.current); assertTrue(none.list.isEmpty())
    }

    @Test fun forgetAndResults() {
        assertEquals("""{"clean_all":false,"list":[{"id":"8eb0"}]}""", FalconWifi.forgetJson(listOf("8eb0")))
        assertTrue(FalconWifi.connectResult("""{"success":true,"wifi_added":{"id":"x","ssid":"Home"}}""", "Home").first)
        assertFalse(FalconWifi.connectResult("""{"error_code":"UC01","success":false}""", "Home").first)
        assertFalse(FalconWifi.connectResult(null, "Home").first)
    }
}
