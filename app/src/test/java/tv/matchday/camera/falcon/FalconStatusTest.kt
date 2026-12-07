package tv.matchday.camera.falcon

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
        assertEquals("no sport mode", FalconStatus.modeLabel(0))
    }

    @Test fun commands() {
        assertArrayEquals(hex("000b"), FalconStatus.setModePayload(11))
        // A start that asks for the pitch boundary, as the XbotGo app sent it with a boundary set.
        assertArrayEquals(hex("00010001"), FalconStatus.recordPayload(FalconStatus.RecordCmd.START, useFieldBoundary = true))
        // Without a boundary the Falcon refuses that (1070): the start must be possible without.
        assertArrayEquals(hex("00010000"), FalconStatus.recordPayload(FalconStatus.RecordCmd.START))
        assertArrayEquals(hex("03010000"), FalconStatus.recordPayload(FalconStatus.RecordCmd.STOP))
    }

    @Test fun battery() {
        assertEquals(FalconStatus.Battery(56, false), FalconStatus.parseBattery(hex("3800")))
    }

    /** AMR: state, u16 error, u32 seconds, origin, saving, ai, boundary, u16 countdown. */
    @Test fun recordEvents() {
        val noCard = FalconStatus.parseRecordEvent(hex("0203e900000000010000000000"))!!   // captured
        assertEquals(FalconStatus.RecState.IDLE, noCard.state)
        assertEquals(1001, noCard.errorCode)
        assertEquals("Not recording: no SD card in the Falcon", noCard.text())

        val noBoundary = FalconStatus.parseRecordEvent(hex("02042e00000000010000000000"))!!
        assertEquals(FalconStatus.NO_BOUNDARY, noBoundary.errorCode)
        assertEquals("Not recording: no pitch boundary is set", noBoundary.text())

        val running = FalconStatus.parseRecordEvent(hex("0000000000004b010000010000"))!!
        assertTrue(running.active); assertEquals(75, running.seconds)
        assertEquals("Recording 1:15", running.text())

        val saving = FalconStatus.parseRecordEvent(hex("02000000000000010100000000"))!!
        assertFalse(saving.active); assertTrue(saving.saving)
        assertEquals("Saving the recording …", saving.text())

        assertEquals("Not recording: error 4321", FalconStatus.Record(FalconStatus.RecState.IDLE, 4321).text())
        assertEquals(null, FalconStatus.parseRecordEvent(ByteArray(0)))
    }

    /** AKA: state, u32 seconds, ai, boundary, origin, u16 countdown, u16 marks. No error code. */
    @Test fun recordStateAnswers() {
        val idle = FalconStatus.parseRecordState(hex("020000000000000000000000"))!!   // captured
        assertEquals(FalconStatus.RecState.IDLE, idle.state); assertEquals(0, idle.errorCode)

        // 20 hours: the upper bytes of the seconds must not be read as an error code.
        val long = FalconStatus.parseRecordState(hex("000001194000010100000000"))!!
        assertTrue(long.active); assertEquals(0, long.errorCode); assertEquals(72000, long.seconds)
        assertEquals("Recording 20:00:00", long.text())

        assertEquals(FalconStatus.RecState.PAUSED, FalconStatus.parseRecordState(hex("010000003c000001000000"))!!.state)
        assertEquals(FalconStatus.RecState.COUNTDOWN, FalconStatus.parseRecordState(hex("030000000000000800050000"))!!.state)
    }

    /** The answer to the state question must not wipe the reason of a refused start. */
    @Test fun refusalStaysUntilARecordingRuns() {
        val refused = FalconStatus.Record(FalconStatus.RecState.IDLE, 1002)
        val idle = FalconStatus.Record(FalconStatus.RecState.IDLE)
        val running = FalconStatus.Record(FalconStatus.RecState.RECORDING, seconds = 3)
        assertEquals(1002, FalconStatus.afterStateAnswer(refused, idle).errorCode)
        assertEquals(0, FalconStatus.afterStateAnswer(refused, running).errorCode)
        assertEquals(0, FalconStatus.afterStateAnswer(running, idle).errorCode)
        assertEquals(idle, FalconStatus.afterStateAnswer(null, idle))
        // still writing the file after a stop
        assertTrue(FalconStatus.afterStateAnswer(idle.copy(saving = true), idle).saving)
    }

    /** ANA as captured from a Falcon 6.2.1 in mode 11 (football 11v11); the XbotGo app set it with the same block as AOR. */
    @Test fun recordParams() {
        val ana = hex("000b010003" + "344b2f3330667073".padEnd(128, '0') + "0101" + "0078" + "03e8" + "003c" + "00" + "04") + ByteArray(260)
        assertEquals(339, ana.size)
        val p = FalconStatus.parseRecordParams(ana)!!
        assertEquals(11, p.mode); assertEquals(120, p.rotationRange)
        assertTrue(p.autoZoom); assertTrue(p.autoTracking)

        val changed = p.withRotationRange(90).payload()
        assertEquals(90, FalconStatus.parseRecordParams(changed)!!.rotationRange)
        // only the two bytes of the range differ: nothing else on the Falcon is touched
        assertEquals(listOf(72), ana.indices.filter { ana[it] != changed[it] })
        assertEquals(120, p.rotationRange)   // the original is not modified

        val allRound = FalconStatus.parseRecordParams(ana.copyOf().also { it[71] = -1; it[72] = -1 })!!
        assertEquals(tv.matchday.camera.Tuning.FALCON_NO_LIMIT, allRound.rotationRange)
        assertEquals(null, FalconStatus.parseRecordParams(ByteArray(20)))
    }

    /** The settings block as captured, with its list of four recording qualities. */
    private fun capturedParams(): ByteArray {
        fun entry(id: Int, name: String) = byteArrayOf(id.toByte()) + name.toByteArray().copyOf(64)
        return hex("000b010000") + "1080P/30fps".toByteArray().copyOf(64) + hex("0101" + "0078" + "03e8" + "003c" + "00" + "04") +
            entry(0, "1080P/30fps") + entry(2, "2.7K/30fps") + entry(3, "4K/30fps") + entry(4, "1080P/60fps")
    }

    @Test fun cameraSettings() {
        val raw = capturedParams()
        assertEquals(339, raw.size)
        val p = FalconStatus.parseRecordParams(raw)!!
        assertEquals(FalconStatus.RecordParams.Resolution(0, "1080P/30fps"), p.resolution)
        assertEquals(listOf("1080P/30fps", "2.7K/30fps", "4K/30fps", "1080P/60fps"), p.resolutions.map { it.name })
        assertEquals(listOf(0, 2, 3, 4), p.resolutions.map { it.id })
        assertEquals(0, p.flicker)

        // The XbotGo app's own change to 4K: id 3 and the name, nothing else (captured AOR).
        val fourK = p.withResolution(p.resolutions[2])
        assertEquals("000b010003344b2f3330667073", fourK.payload().copyOf(13).joinToString("") { "%02x".format(it) })
        assertTrue(fourK.payload().copyOfRange(13, 69).all { it.toInt() == 0 })
        assertEquals(raw.copyOfRange(69, 339).toList(), fourK.payload().copyOfRange(69, 339).toList())
        assertEquals("4K/30fps", fourK.resolution.name)

        fun changed(q: FalconStatus.RecordParams) = raw.indices.filter { raw[it] != q.payload()[it] }
        assertTrue(p.timeStamp)
        assertEquals(listOf(2), changed(p.withTimeStamp(false))); assertFalse(p.withTimeStamp(false).timeStamp)
        assertFalse(p.withTimeStamp(false).sameSettings(p))
        assertEquals(listOf(69), changed(p.withAutoZoom(false)))
        assertEquals(listOf(70), changed(p.withAutoTracking(false)))
        assertEquals(listOf(77), changed(p.withFlicker(1)))
        assertFalse(p.withAutoTracking(false).autoTracking); assertFalse(p.withAutoZoom(false).autoZoom)
        assertEquals(2, p.withFlicker(2).flicker)

        // What the Falcon reports back may differ in bytes that are not settings.
        val reported = FalconStatus.parseRecordParams(fourK.payload().also { it[14] = 'p'.code.toByte() })!!
        assertTrue(reported.sameSettings(fourK)); assertFalse(reported.sameSettings(p))
    }

    @Test fun flickerWhiteBalanceCodecAndZoom() {
        assertEquals(listOf(0, 1, 2), FalconStatus.parseFlickerList(hex("010200")))   // captured CRA
        assertEquals("50 Hz (Europe)", FalconStatus.flickerLabel(1))
        assertEquals(false, FalconStatus.jsonBool("{\"enable\":false}", "enable"))   // captured GWBLA
        assertEquals(true, FalconStatus.jsonBool("{\"success\": true}", "success"))
        assertEquals(null, FalconStatus.jsonBool("{}", "enable"))
        assertEquals(1, FalconStatus.jsonInt("{\"mode\":1}", "mode"))                 // captured CMGA
        assertEquals("H.265 (smaller files)", FalconStatus.codecLabel(1))
        assertEquals("H.264 (plays everywhere)", FalconStatus.codecLabel(0))

        assertArrayEquals(hex("0001"), FalconStatus.zoomStep(1))
        assertArrayEquals(hex("00ff"), FalconStatus.zoomStep(-1))
        assertArrayEquals(hex("0102"), FalconStatus.zoomTo(2))
        assertArrayEquals(hex("0103"), FalconStatus.zoomTo(9))
        assertEquals(14, FalconStatus.parseZoom(hex("0e"))); assertEquals("1.4x", FalconStatus.zoomText(14))
        assertEquals(null, FalconStatus.parseZoom(hex("00")))
    }

    /** CSA: mount, u32 size and u32 free space in tenths of a GB, u32 card speed. */
    @Test fun sdCard() {
        val none = FalconStatus.parseSdCard(ByteArray(13))!!   // captured without a card
        assertFalse(none.present); assertEquals("no SD card", none.text())

        // captured from a Falcon 6.2.1 with a freshly formatted 32 GB card: the sizes are little-endian
        val ok = FalconStatus.parseSdCard(hex("01290100002801000000000000"))!!
        assertTrue(ok.present); assertTrue(ok.ready); assertFalse(ok.full)
        assertEquals(297, ok.totalTenthsGb); assertEquals(296, ok.freeTenthsGb)
        assertEquals("SD card 29 GB free", ok.text())
        assertEquals("SD card 119 GB free", ok.copy(freeTenthsGb = 1191).text())

        val full = ok.copy(freeTenthsGb = 9)   // the Falcon refuses to record under 1 GB
        assertTrue(full.full); assertEquals("SD card full", full.text())

        val unformatted = FalconStatus.parseSdCard(hex("fb000000000000000000000000"))!!   // captured: a card it could not mount
        assertTrue(unformatted.present); assertFalse(unformatted.ready)
        assertEquals("SD card must be formatted", unformatted.text())
        assertEquals(null, FalconStatus.parseSdCard(ByteArray(0)))
    }

    @Test fun heatWarnings() {
        val h = FalconStatus.Heat.values().toList()
        var w = emptySet<FalconStatus.Heat>()
        w = FalconStatus.afterHeatWarning(w, hex("fd"))            // -3 chip over 115 °C
        assertEquals(setOf(FalconStatus.Heat.CHIP_HOT), w)
        w = FalconStatus.afterHeatWarning(w, hex("fe"))            // -2 battery over 65 °C
        assertEquals(setOf(FalconStatus.Heat.CHIP_HOT, FalconStatus.Heat.BATTERY_HOT), w)
        w = FalconStatus.afterHeatWarning(w, hex("02"))            // battery normal again
        assertEquals(setOf(FalconStatus.Heat.CHIP_HOT), w)
        w = FalconStatus.afterHeatWarning(w, hex("fc"))            // -4 battery below 0 °C
        assertTrue(FalconStatus.Heat.BATTERY_COLD in w)
        w = FalconStatus.afterHeatWarning(w, hex("fe"))            // hot replaces cold
        assertFalse(FalconStatus.Heat.BATTERY_COLD in w)
        w = FalconStatus.afterHeatWarning(w, hex("03"))            // chip normal (firmware would allow it)
        assertEquals(setOf(FalconStatus.Heat.BATTERY_HOT), w)
        assertEquals(w, FalconStatus.afterHeatWarning(w, hex("07")))      // unknown code
        assertEquals(w, FalconStatus.afterHeatWarning(w, ByteArray(0)))   // empty message
        assertEquals(FalconStatus.Heat.BATTERY_HOT, FalconStatus.heatFromRecordError(1080))
        assertEquals(FalconStatus.Heat.CHIP_HOT, FalconStatus.heatFromRecordError(1081))
        assertEquals(null, FalconStatus.heatFromRecordError(1070))
        assertEquals(3, h.size)
    }

    @Test fun calibration() {
        // Mapping observed on a real Falcon 6.2.1 (12-07): 0x00 not centred, 0x01 centring, 0x02 centred.
        assertEquals(FalconStatus.Calib.NEEDS, FalconStatus.parseCalibration(hex("00")).state)
        assertEquals(FalconStatus.Calib.BUSY, FalconStatus.parseCalibration(hex("01")).state)
        assertEquals(FalconStatus.Calib.OK, FalconStatus.parseCalibration(hex("02")).state)
        assertEquals(FalconStatus.Calib.UNKNOWN, FalconStatus.parseCalibration(hex("7f")).state)
        assertEquals(FalconStatus.Calib.UNKNOWN, FalconStatus.parseCalibration(ByteArray(0)).state)
        assertEquals("0x02", FalconStatus.parseCalibration(hex("02")).raw)
        assertEquals("Centred  ·  0x02", FalconStatus.parseCalibration(hex("02")).text())
        assertEquals("Reported state: 0x7f09", FalconStatus.parseCalibration(hex("7f09")).text())
    }
}
