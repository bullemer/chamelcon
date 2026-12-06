package tv.matchday.camera.cloud

/** Reads the picture size from an H.264 SPS (NAL without start code). */
object H264Sps {
    fun size(nal: ByteArray): Pair<Int, Int>? = runCatching {
        val r = Bits(unescape(nal))
        r.skip(8)  // NAL header
        val profile = r.u(8); r.skip(16)  // constraint flags + level
        r.ue()  // seq_parameter_set_id
        var chroma = 1
        if (profile in listOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
            chroma = r.ue()
            if (chroma == 3) r.skip(1)
            r.ue(); r.ue(); r.skip(1)  // bit depths, qpprime bypass
            if (r.u(1) == 1) for (i in 0 until if (chroma == 3) 12 else 8) if (r.u(1) == 1) scalingList(r, if (i < 6) 16 else 64)
        }
        r.ue()  // log2_max_frame_num
        when (r.ue()) {  // pic_order_cnt_type
            0 -> r.ue()
            1 -> { r.skip(1); r.se(); r.se(); repeat(r.ue()) { r.se() } }
        }
        r.ue(); r.skip(1)  // max_num_ref_frames, gaps
        val wMbs = r.ue() + 1
        val hMapUnits = r.ue() + 1
        val frameMbsOnly = r.u(1)
        if (frameMbsOnly == 0) r.skip(1)
        r.skip(1)  // direct_8x8
        var w = wMbs * 16
        var h = (2 - frameMbsOnly) * hMapUnits * 16
        if (r.u(1) == 1) {  // cropping
            val l = r.ue(); val rt = r.ue(); val t = r.ue(); val b = r.ue()
            val cx = if (chroma == 0) 1 else 2
            val cy = (if (chroma == 1) 2 else 1) * (2 - frameMbsOnly)
            w -= (l + rt) * cx; h -= (t + b) * cy
        }
        w to h
    }.getOrNull()

    private fun scalingList(r: Bits, n: Int) {
        var last = 8; var next = 8
        for (j in 0 until n) {
            if (next != 0) next = (last + r.se() + 256) % 256
            last = if (next == 0) last else next
        }
    }

    /** Removes emulation-prevention bytes (00 00 03 -> 00 00). */
    private fun unescape(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(b.size)
        var zeros = 0
        for (x in b) {
            val v = x.toInt() and 0xFF
            if (zeros >= 2 && v == 3) { zeros = 0; continue }
            out.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class Bits(val b: ByteArray) {
        var pos = 0
        fun u(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or bit() }; return v }
        fun skip(n: Int) { pos += n }
        private fun bit(): Int {
            if (pos >= b.size * 8) throw IndexOutOfBoundsException()
            val v = (b[pos / 8].toInt() shr (7 - pos % 8)) and 1; pos++; return v
        }
        fun ue(): Int { var z = 0; while (bit() == 0) { z++; if (z > 31) throw IllegalStateException() }; return (1 shl z) - 1 + u(z) }
        fun se(): Int { val k = ue(); return if (k % 2 == 1) (k + 1) / 2 else -(k / 2) }
    }
}
