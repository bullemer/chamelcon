package de.xbg.chameleonstream

import java.io.ByteArrayOutputStream

/**
 * XbotGo Gen2 / Chameleon BLE protocol (reverse engineered, verified 2026-11-21 against
 * btsnoop captures of XbotGo 5.4.0 and live tests from a laptop).
 *
 * Frame: AA 55 | len u16 LE (= payload + 1) | cmd | payload | CRC-16/XMODEM LE (over all bytes before).
 * Written to characteristic AE01 (write without response), replies arrive on AE02 (notify).
 */
object Protocol {
    const val CMD_API_VERSION = 0x76       // 'v' -> reply 'w'
    const val CMD_FIRMWARE_VERSION = 0x58  // 'X' -> replies 'm' (per module) + 'W'
    const val CMD_UDID = 0x62              // 'b' -> reply 'c' (ASCII id)
    const val CMD_PITCH_TO_MID = 0x6B      // 'k'
    const val CMD_MODEL_TYPE = 0x70        // 'p' -> reply 'F' <mode> <tracking> <?>
    const val CMD_SDK_CONFIG = 0x72        // 'r' setCaptureParameters(maxSpan, 0, maxYaw, 0)
    const val CMD_TRACKING = 0x6F          // 'o' 01 start / 00 stop on-device tracking
    const val CMD_MOTOR = 0x41             // 'A' MotorCtrlInfo

    const val RX_TRACK_STATE = 0x46        // 'F'
    const val RX_DEBUG_TEXT = 0x78         // 'x'
    const val RX_API_VERSION = 0x77        // 'w'
    const val RX_UDID = 0x63               // 'c'
    const val RX_G = 0x67                  // 'g' every 10 s (battery %? unconfirmed)
    const val RX_F = 0x66                  // 'f' every 10 s
    const val RX_ZOOM = 0x71               // 'q' zoom target: int32 LE / 1000 (camera zoom ratio)

    fun crc16(data: ByteArray, len: Int = data.size): Int {
        var crc = 0
        for (i in 0 until len) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    fun frame(cmd: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        val out = ByteArrayOutputStream()
        val len = payload.size + 1
        out.write(0xAA); out.write(0x55)
        out.write(len and 0xFF); out.write((len shr 8) and 0xFF)
        out.write(cmd)
        out.write(payload)
        val body = out.toByteArray()
        val crc = crc16(body)
        return body + byteArrayOf((crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte())
    }

    private fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    fun modelType(modeId: Int) = frame(CMD_MODEL_TYPE, byteArrayOf(modeId.toByte()))
    fun sdkConfig(maxSpan: Int, maxYaw: Int) = frame(CMD_SDK_CONFIG, u16(maxSpan) + u16(0) + u16(maxYaw) + u16(0))
    fun tracking(on: Boolean) = frame(CMD_TRACKING, byteArrayOf(if (on) 1 else 0))

    /** axis 0 = yaw (pan), 1 = pitch (tilt). speed > 0 right/down, < 0 left/up, 0 stop. */
    fun motor(axis: Int, speed: Int): ByteArray {
        val dir = when {
            speed > 0 -> 'f'.code
            speed < 0 -> 'b'.code
            else -> 's'.code
        }
        return frame(CMD_MOTOR, byteArrayOf(axis.toByte(), dir.toByte()) + u16(kotlin.math.abs(speed)) + u16(if (speed != 0) 250 else 0))
    }

    data class Packet(val cmd: Int, val payload: ByteArray)

    /** Reassembles notifications (frames can be split or concatenated) and validates the CRC. */
    class Parser {
        private val buf = ArrayList<Byte>()

        fun feed(chunk: ByteArray): List<Packet> {
            chunk.forEach { buf.add(it) }
            val out = ArrayList<Packet>()
            while (true) {
                var start = -1
                for (i in 0 until buf.size - 1) {
                    if (buf[i] == 0xAA.toByte() && buf[i + 1] == 0x55.toByte()) { start = i; break }
                }
                if (start < 0) { if (buf.size > 1) buf.subList(0, buf.size - 1).clear(); break }
                if (start > 0) buf.subList(0, start).clear()
                if (buf.size < 4) break
                val len = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
                val total = 4 + len + 2
                if (len == 0 || len > 4096) { buf.subList(0, 2).clear(); continue }
                if (buf.size < total) break
                val f = ByteArray(total) { buf[it] }
                val crc = (f[total - 2].toInt() and 0xFF) or ((f[total - 1].toInt() and 0xFF) shl 8)
                if (crc16(f, total - 2) == crc) {
                    out.add(Packet(f[4].toInt() and 0xFF, f.copyOfRange(5, total - 2)))
                    buf.subList(0, total).clear()
                } else {
                    buf.subList(0, 2).clear()
                }
            }
            return out
        }
    }
}
