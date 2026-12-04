package de.xbg.chamelcon.falcon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FalconProtocolTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun pullStreamParamsMatchesXbotGoApp() {
        // _startPushStream as sent by the XbotGo app 5.4.0 to Falcon 6.2.1
        val captured = hex("08d20910d30918d409220c3139322e3136382e352e39382a0f086410800a18d005201e28c08db7012a0e086410800a18d005201e2880897a2a0e086410800a18d005201e28d5b0512a0e086410800518e802201e28b8a03630d8dc03")
        val ours = FalconProtocol.pullStreamParams(listOf("192.168.5.98"), 61016, listOf(
            FalconProtocol.Level(1280, 720, 30, 3_000_000), FalconProtocol.Level(1280, 720, 30, 2_000_000),
            FalconProtocol.Level(1280, 720, 30, 1_333_333), FalconProtocol.Level(640, 360, 30, 888_888)))
        assertArrayEquals(captured, ours)
    }

    @Test fun falconIdFromSsid() {
        assertEquals("Xbt-F-1a2b3c", FalconProtocol.idFromSsid("\"Xbt-F-1a2b3c\""))
        assertNull(FalconProtocol.idFromSsid("\"HomeWifi\""))
        assertNull(FalconProtocol.idFromSsid("<unknown ssid>"))
        assertTrue(FalconProtocol.isFalconId("Xbt-F-ABCDEF"))
        assertFalse(FalconProtocol.isFalconId("Xbt-F-b916b"))
    }

    @Test fun hotspotPassword() {
        // Reference: echo -n "<ssid>DragonflySalt" | sha256sum | cut -c1-11 (firmware 6.2.1 script)
        assertEquals("d3e1ed008f7", FalconProtocol.hotspotPassword("Xbt-F-1a2b3c"))
        assertEquals("d3e1ed008f7", FalconProtocol.hotspotPassword(" Xbt-F-1A2B3C "))
        // Factory fallback SSID; equals the password in /oem/usr/conf/wps_hostapd.conf
        assertEquals("cd20d767bbe", FalconProtocol.hotspotPassword("Xbt-F-000000"))
        assertEquals("Xbt-F-abcdef", FalconProtocol.canonicalId("Xbt-F-ABCDEF"))
    }

    @Test fun bluetoothAdvert() {
        // as captured from a Falcon 6.2.1 (alias replaced): flag, 192.168.5.1, 6.2.1.0, colour 3, live 1, len 12, alias
        val a = FalconProtocol.parseAdvert(hex("01c0a805010602010003010c") + "Xbt-F-1a2b3c".toByteArray())!!
        assertEquals("Xbt-F-1a2b3c", a.id); assertEquals("6.2.1", a.firmware); assertTrue(a.live)
        assertNull(FalconProtocol.parseAdvert(hex("01c0a8050106020100030120") + "Xbt-F-1a2b3c".toByteArray()))  // length beyond the data
        assertNull(FalconProtocol.parseAdvert(hex("0102")))
        assertNull(FalconProtocol.parseAdvert(null))
    }

    @Test fun version() {
        assertEquals("6.2.1", FalconProtocol.parseVersion(hex("0602010a3933")))
        assertEquals("3.1.5", FalconProtocol.parseVersion(hex("0301050a")))
    }

    @Test fun versionAnswerNamesTheFalcon() {
        // AZA layout as a 6.2.1 Falcon sends it: version bytes, CPU serial, device serial, NUL padding
        // (serials made up; the id follows from SHA-256 of the CPU serial, as in the firmware)
        val aza = hex("0602010a") + "0123456789abcdefSMFaTEST0001".toByteArray() + ByteArray(8)
        val v = FalconProtocol.parseVersionInfo(aza)!!
        assertEquals("6.2.1", v.firmware); assertEquals(10, v.hardware)
        assertEquals("0123456789abcdef", v.cpuSerial); assertEquals("SMFaTEST0001", v.deviceSerial)
        assertEquals("Xbt-F-76929f", v.id)
        assertEquals("Xbt-F-76929f", FalconProtocol.idFromCpuSerial(" 0123456789abcdef "))
        // no CPU serial: no id, but still the firmware
        val bare = FalconProtocol.parseVersionInfo(hex("0301050a") + "SMFaTEST".toByteArray())!!
        assertEquals("3.1.5", bare.firmware); assertNull(bare.id); assertEquals("SMFaTEST", bare.deviceSerial)
        assertNull(FalconProtocol.parseVersionInfo(hex("0602")))
    }

    @Test fun wifiJsonEscapesSsidAndBase64EncodesPassword() {
        // "a\\b" -> Base64 "YVxi"; the Falcon decodes the password before using it
        assertEquals("{\"ssid\":\"My \\\"Net\\\"\",\"password\":\"YVxi\"}", FalconProtocol.wifiConfigJson("My \"Net\"", "a\\b"))
        assertEquals("{\"ssid\":\"Home\",\"password\":\"c2VjcmV0MTIz\"}", FalconProtocol.wifiConfigJson("Home", "secret123"))
    }
}
