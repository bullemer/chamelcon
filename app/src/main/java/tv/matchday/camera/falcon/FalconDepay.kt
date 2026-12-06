package tv.matchday.camera.falcon

import java.io.ByteArrayOutputStream

/**
 * Turns the Falcon's RTP packets into H.264 access units and AAC frames.
 *
 * Video (ssrc 1234, PT 96) is NOT RFC 6184: a packet that starts with 00 00 00 01 holds raw
 * Annex-B bytes; any other packet has a 2-byte prefix (byte 0 = 0x1C/0x9C, i.e. FU-A type with
 * bit 7 marking the first packet of a frame; byte 1 = NAL header) followed by raw Annex-B
 * bytes. Stripping the prefix and concatenating gives a valid Annex-B stream. The marker bit
 * is never set, so a frame ends when the RTP timestamp changes. Timestamps are milliseconds,
 * shared with audio, starting near 0.
 *
 * Audio (ssrc 1235, PT 98): varint length + AudioPayloadHeader protobuf
 * {payloadLength, timestamp, codecConfig{format, sampleRate, channels, audioSpecificConfig}}
 * followed by one raw AAC frame.
 */
class FalconDepay(private val sink: Sink) {

    interface Sink {
        /** [nals] without start codes, SPS/PPS/AUD/SEI removed. */
        fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?)
        fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int)
    }

    var sps: ByteArray? = null; private set
    var pps: ByteArray? = null; private set
    var videoFrames = 0L; private set
    var audioFrames = 0L; private set
    var bytesIn = 0L; private set

    private val frame = ByteArrayOutputStream(256 * 1024)
    private var frameTs = -1L

    /** Feed one SRT message (= one RTP packet). */
    fun push(packet: ByteArray, len: Int = packet.size) {
        if (len < 12 || (packet[0].toInt() and 0xC0) != 0x80) return
        bytesIn += len
        val cc = packet[0].toInt() and 0x0F
        val hasExt = packet[0].toInt() and 0x10 != 0
        val padding = packet[0].toInt() and 0x20 != 0
        val ts = u32(packet, 4)
        val ssrc = u32(packet, 8)
        var off = 12 + 4 * cc
        if (hasExt) {
            if (off + 4 > len) return
            off += 4 + 4 * u16(packet, off + 2)
        }
        val end = if (padding) len - (packet[len - 1].toInt() and 0xFF) else len
        if (off > end) return
        when (ssrc) {
            FalconProtocol.VIDEO_SSRC.toLong() -> video(packet, off, end, ts)
            FalconProtocol.AUDIO_SSRC.toLong() -> audio(packet, off, end, ts)
        }
    }

    /** Emit the frame being assembled (call when the stream ends). */
    fun flush() {
        if (frameTs >= 0 && frame.size() > 0) emitFrame(frame.toByteArray(), frameTs)
        frame.reset(); frameTs = -1
    }

    private fun video(p: ByteArray, off: Int, end: Int, ts: Long) {
        if (ts != frameTs) { flush(); frameTs = ts }
        val n = end - off
        if (n >= 4 && p[off].toInt() == 0 && p[off + 1].toInt() == 0 && p[off + 2].toInt() == 0 && p[off + 3].toInt() == 1) {
            frame.write(p, off, n)
        } else if (n > 2 && (p[off].toInt() and 0x1F) == 28) {
            frame.write(p, off + 2, n - 2)
        }
    }

    private fun emitFrame(au: ByteArray, ts: Long) {
        val keep = ArrayList<ByteArray>(2)
        var key = false
        for (nal in splitAnnexB(au)) {
            when (nal[0].toInt() and 0x1F) {
                7 -> sps = nal
                8 -> pps = nal
                6, 9 -> {}  // SEI, access unit delimiter
                5 -> { key = true; keep.add(nal) }
                else -> keep.add(nal)
            }
        }
        if (keep.isEmpty()) return
        videoFrames++
        sink.onVideo(keep, key, ts, sps, pps)
    }

    /**
     * One RTP packet carries several AAC frames (two on firmware 6.2.1), each as
     * varint length + AudioPayloadHeader{payloadLength, timestamp µs, codecConfig} + raw AAC
     * of payloadLength bytes. Treating the rest of the packet as one frame breaks every frame.
     */
    private fun audio(p: ByteArray, off: Int, end: Int, rtpTs: Long) {
        var pos = off
        while (pos < end) {
            val (hLen, hStart) = FalconProtocol.readVarint(p, pos, end) ?: return
            val hEnd = hStart + hLen.toInt()
            if (hLen <= 0 || hEnd > end) return
            val h = parseAudioHeader(p, hStart, hEnd)
            val len = h.payloadLength.takeIf { it > 0 } ?: (end - hEnd)  // no length: the rest
            val fEnd = hEnd + len
            if (fEnd > end) return
            if (h.channels != null) channels = h.channels
            if (h.sampleRate != null) sampleRate = h.sampleRate
            if (fEnd > hEnd) {  // a header without payload carries no frame
                audioFrames++
                sink.onAudio(p.copyOfRange(hEnd, fEnd), h.timestampUs?.let { it / 1000 } ?: rtpTs, sampleRate, channels)
            }
            pos = fEnd
        }
    }

    private var sampleRate = 48_000
    private var channels = 2

    private class AudioHeader(val payloadLength: Int, val timestampUs: Long?, val sampleRate: Int?, val channels: Int?)

    private fun parseAudioHeader(p: ByteArray, from: Int, to: Int): AudioHeader {
        var len = 0; var ts: Long? = null; var rate: Int? = null; var ch: Int? = null
        var i = from
        while (i < to) {
            val (key, a) = FalconProtocol.readVarint(p, i, to) ?: break
            i = a
            val f = (key shr 3).toInt(); val w = (key and 7).toInt()
            if (w == 0) {
                val (v, b) = FalconProtocol.readVarint(p, i, to) ?: break
                i = b
                if (f == 1) len = v.toInt()
                if (f == 2) ts = v
                continue
            }
            if (w != 2) break
            val (l, st) = FalconProtocol.readVarint(p, i, to) ?: break
            val e = st + l.toInt()
            if (f == 3) {  // AudioCodecConfig{format 1, sampleRate 2, channels 3, asc 4}
                var j = st
                while (j < e) {
                    val (k2, b) = FalconProtocol.readVarint(p, j, e) ?: break
                    j = b
                    val f2 = (k2 shr 3).toInt(); val w2 = (k2 and 7).toInt()
                    if (w2 == 0) {
                        val (v, c) = FalconProtocol.readVarint(p, j, e) ?: break
                        j = c
                        if (f2 == 2) rate = v.toInt()
                        if (f2 == 3) ch = v.toInt()
                    } else if (w2 == 2) {
                        val (l2, c) = FalconProtocol.readVarint(p, j, e) ?: break
                        j = c + l2.toInt()
                    } else break
                }
            }
            i = e
        }
        return AudioHeader(len, ts, rate, ch)
    }

    companion object {
        fun u32(b: ByteArray, o: Int): Long =
            ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
                ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
        fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

        /** Splits an Annex-B buffer (3- or 4-byte start codes) into NAL units without start codes. */
        fun splitAnnexB(b: ByteArray): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            var start = -1
            var i = 0
            while (i + 2 < b.size) {
                if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) {
                    if (start >= 0) {
                        var e = i
                        if (e > start && b[e - 1].toInt() == 0) e--  // 4-byte start code
                        if (e > start) out.add(b.copyOfRange(start, e))
                    }
                    i += 3; start = i
                } else i++
            }
            if (start in 0 until b.size) out.add(b.copyOfRange(start, b.size))
            return out
        }
    }
}
