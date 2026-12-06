package tv.matchday.camera.falcon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic packets in the Falcon's format (layout taken from a real 6.2.1 stream). */
class FalconDepayTest {
    private class Rec : FalconDepay.Sink {
        val frames = ArrayList<Triple<List<ByteArray>, Boolean, Long>>()
        val audio = ArrayList<Pair<ByteArray, Int>>()
        override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) { frames.add(Triple(nals, keyFrame, ptsMs)) }
        override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) { audio.add(aac to sampleRate) }
    }

    private var seq = 0
    private fun rtp(ssrc: Int, pt: Int, ts: Long, payload: ByteArray): ByteArray {
        val h = ByteArray(12)
        h[0] = 0x80.toByte(); h[1] = pt.toByte(); h[2] = (seq shr 8).toByte(); h[3] = seq.toByte(); seq++
        for (i in 0..3) h[4 + i] = (ts shr (24 - 8 * i)).toByte()
        for (i in 0..3) h[8 + i] = (ssrc shr (24 - 8 * i)).toByte()
        return h + payload
    }
    private val sc = byteArrayOf(0, 0, 0, 1)
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun assemblesFramesLikeTheFalconSendsThem() {
        val r = Rec(); val d = FalconDepay(r)
        val sps = b(0x67, 0x64, 0x00, 0x28, 0xAC); val pps = b(0x68, 0xEE, 0x31)
        val idr1 = b(0x65, 0xB8, 0x00, 0x04); val idr2 = b(0x11, 0x22, 0x33)
        // frame 0: SPS and PPS raw, then IDR split over two prefixed packets
        d.push(rtp(1234, 96, 0, sc + sps))
        d.push(rtp(1234, 96, 0, sc + pps))
        d.push(rtp(1234, 96, 0, b(0x9C, 0x65) + sc + idr1))
        d.push(rtp(1234, 96, 0, b(0x1C, 0x65) + idr2))
        // audio: varint len + AudioPayloadHeader{payloadLength=3, codecConfig{sampleRate 48000, channels 2}} + AAC
        val hdr = b(0x08, 0x03, 0x1A, 0x06, 0x10, 0x80, 0xF7, 0x02, 0x18, 0x02)
        d.push(rtp(1235, 98, 10, b(hdr.size) + hdr + b(0xDE, 0x02, 0x00)))
        // frame 1: P slice in one prefixed packet; its arrival closes frame 0
        d.push(rtp(1234, 96, 33, b(0x9C, 0x41) + sc + b(0x41, 0x9A, 0x01)))
        d.flush()

        assertEquals(2, r.frames.size)
        val (nals0, key0, ts0) = r.frames[0]
        assertTrue(key0); assertEquals(0L, ts0)
        assertEquals(1, nals0.size)
        assertArrayEquals(idr1 + idr2, nals0[0])
        assertArrayEquals(sps, d.sps); assertArrayEquals(pps, d.pps)
        assertFalse(r.frames[1].second); assertEquals(33L, r.frames[1].third)
        assertEquals(1, r.audio.size)
        assertArrayEquals(b(0xDE, 0x02, 0x00), r.audio[0].first)
        assertEquals(48_000, r.audio[0].second)
    }

    /** Firmware 6.2.1 packs two AAC frames per RTP packet, each with its own header (seen in captures). */
    @Test fun twoAudioFramesPerPacket() {
        val got = ArrayList<Pair<ByteArray, Long>>()
        val d = FalconDepay(object : FalconDepay.Sink {
            override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {}
            override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) { got.add(aac to ptsMs) }
        })
        // header{payloadLength=3, timestamp=21246 µs} / header{payloadLength=2, timestamp=42580 µs}
        val h1 = b(0x08, 0x03, 0x10, 0xFE, 0xA5, 0x01)
        val h2 = b(0x08, 0x02, 0x10, 0xD4, 0xCC, 0x02)
        d.push(rtp(1235, 98, 42, b(h1.size) + h1 + b(0x21, 0x1B, 0x4F) + b(h2.size) + h2 + b(0x21, 0x2B)))
        assertEquals(2, got.size)
        assertArrayEquals(b(0x21, 0x1B, 0x4F), got[0].first); assertEquals(21L, got[0].second)
        assertArrayEquals(b(0x21, 0x2B), got[1].first); assertEquals(42L, got[1].second)
    }

    @Test fun splitsAnnexB() {
        val nals = FalconDepay.splitAnnexB(b(0, 0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2, 0, 0, 0, 1, 0x65, 3))
        assertEquals(3, nals.size)
        assertArrayEquals(b(0x67, 1), nals[0]); assertArrayEquals(b(0x68, 2), nals[1]); assertArrayEquals(b(0x65, 3), nals[2])
    }

    @Test fun ignoresOtherSsrcsAndGarbage() {
        val r = Rec(); val d = FalconDepay(r)
        d.push(b(1, 2, 3))
        d.push(rtp(1236, 99, 0, b(0x0A, 0x00)))
        d.flush()
        assertEquals(0, r.frames.size); assertEquals(0, r.audio.size)
    }
}
