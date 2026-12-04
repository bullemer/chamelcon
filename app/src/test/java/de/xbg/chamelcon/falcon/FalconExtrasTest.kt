package de.xbg.chamelcon.falcon

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scoreboard, aim, highlights: answers as a Falcon 6.2.1 sent them (names made up). */
class FalconExtrasTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun scoreboardRequestHasTheFalconsShape() {
        val b = FalconScoreboard.Board(FalconScoreboard.Team("HOME", 2, 0xFF0000), FalconScoreboard.Team("AWAY", 1, 0xFFFFFF), "Cup", period = 1, periodMinutes = 40)
        val o = JSONObject(b.setRequest())
        assertEquals(5, o.getInt("Style")); assertEquals(2400, o.getInt("SectionLength"))
        val c = o.getJSONObject("Content")
        assertEquals(0, c.getInt("Hide")); assertEquals("Cup", c.getString("GameName"))
        assertEquals(2, c.getJSONObject("HomeInfo").getInt("Score")); assertEquals(0xFF0000, c.getJSONObject("HomeInfo").getInt("TeamColor"))
        assertEquals(0xFFFFFF, c.getJSONObject("HomeInfo").getInt("TextColor"))   // white on red
        assertEquals(0x000000, c.getJSONObject("AwayInfo").getInt("TextColor"))   // black on white
        assertEquals("2nd half", c.getJSONObject("Section").getString("Txt")); assertEquals(2, c.getJSONObject("Section").getInt("Value"))
        assertEquals(1, JSONObject(b.copy(shown = false).setRequest()).getJSONObject("Content").getInt("Hide"))
    }

    @Test fun scoreboardGetAnswer() {
        val r = """{"ErrCode":0,"Style":5,"SectionLength":2700,"Content":{"Hide":0,"GameName":"Test","HomeInfo":{"Name":"HOME","TextColor":16777215,"TeamColor":16711680,"Score":2},"AwayInfo":{"Name":"AWAY","TextColor":16777215,"TeamColor":255,"Score":1},"Section":{"Txt":"1st half","Value":1},"Clock":{"State":"STOP"},"Rect":{"X":83,"Y":148,"W":3828,"H":1194}}}"""
        val b = FalconScoreboard.parseGet(r)!!
        assertEquals("HOME", b.home.name); assertEquals(2, b.home.score); assertEquals(0xFF0000, b.home.color)
        assertEquals(1, b.away.score); assertEquals(0, b.period); assertEquals(45, b.periodMinutes); assertTrue(b.shown)
        assertEquals("STOP", FalconScoreboard.clockState(r))
        assertNull(FalconScoreboard.parseGet("""{"ErrCode":0,"Style":5,"SectionLength":2700}"""))  // none set yet
        assertEquals("RUNNING", FalconScoreboard.clockState("""{"ErrCode":0,"State":"RUNNING"}"""))
        assertEquals(1234, FalconScoreboard.seconds("""{"ErrCode":0,"Value":1234}"""))
        assertEquals(-1, FalconScoreboard.errCode("""{"ErrCode":-1}"""))
        assertEquals("20:34", FalconScoreboard.clockText(1234)); assertEquals("100:00", FalconScoreboard.clockText(6000))
    }

    @Test fun aimMarkAndAngles() {
        assertArrayEquals(hex("0201"), FalconStatus.aimPayload(FalconStatus.Aim.LEFT, 1))
        assertArrayEquals(hex("0302"), FalconStatus.aimPayload(FalconStatus.Aim.RIGHT, 2))
        assertEquals(FalconStatus.MarkResult(false, 0), FalconStatus.parseMark(hex("010000")))  // not recording
        assertEquals(FalconStatus.MarkResult(true, 2), FalconStatus.parseMark(hex("000002")))
        assertNull(FalconStatus.parseMark(hex("00")))
        assertEquals(Pair(-21.52, 0.0), FalconStatus.parseMotorAngles(hex("0000fffff798000000000000")))
        // AKA with two marks at bytes 10-11
        assertEquals(Pair(0.05, -0.41), FalconStatus.parseMotorAngles(hex("00000000000500ffffffd700")))
        // AKA while recording, two marks: state, u32 seconds, ai, boundary, origin, u16 countdown, u16 marks
        val aka = FalconStatus.parseRecordState(hex("00" + "0000000c" + "00" + "00" + "00" + "0000" + "0002"))!!
        assertEquals(12, aka.seconds); assertEquals(2, aka.marks)
    }

    @Test fun ownLiveStream() {
        val p = FalconStatus.selfLivePayload("rtmp://192.168.1.50/live/cam3", FalconStatus.SelfQuality.P1080)
        assertEquals(513, p.size); assertEquals(1, p[512].toInt())
        assertEquals("rtmp://192.168.1.50/live/cam3", String(p, 0, 29)); assertEquals(0, p[29].toInt())
        assertEquals(0, FalconStatus.selfLivePayload("rtmp://x/y", FalconStatus.SelfQuality.P720)[512].toInt())
        assertTrue(runCatching { FalconStatus.selfLivePayload("rtmp://" + "a".repeat(510), FalconStatus.SelfQuality.P720) }.isFailure)
        // as the Falcon 6.2.1 answered: 0 live, 1 start failed, 6 idle, 0x98 right after power-on
        assertEquals(FalconStatus.SelfLive.LIVE, FalconStatus.parseSelfLive(hex("00")))
        assertEquals(FalconStatus.SelfLive.FAILED, FalconStatus.parseSelfLive(hex("01")))
        assertEquals(FalconStatus.SelfLive.IDLE, FalconStatus.parseSelfLive(hex("06")))
        assertEquals(FalconStatus.SelfLive.IDLE, FalconStatus.parseSelfLive(hex("98")))
        assertNull(FalconStatus.parseSelfLive(ByteArray(0)))
    }

    @Test fun highlightMarks() {
        val json = """[{"type":"start","time":0},{"type":"click","time":10},{"type":"click","time":6}]"""
        assertEquals(listOf(6, 10), FalconHighlights.parse(json))
        assertTrue(FalconHighlights.parse("not json").isEmpty())
        assertEquals("20261204/.data/VID_20261204_111925_01_01.mark", FalconHighlights.markPath("20261204/VID_20261204_111925_01_01.mp4"))
        assertEquals(".data/VID_x.mark", FalconHighlights.markPath("VID_x.mp4"))
        assertFalse(FalconHighlights.parse("[]").isNotEmpty())
    }
}
