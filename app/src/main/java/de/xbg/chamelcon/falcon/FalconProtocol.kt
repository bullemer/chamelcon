package de.xbg.chamelcon.falcon

import java.io.ByteArrayOutputStream

/**
 * XbotGo Falcon wire protocol as far as this app needs it (verified against Falcon firmware 6.2.1).
 *
 * Control and signalling run over the Falcon's own MQTT broker (port 1883, no login).
 * Signalling topics carry the Falcon id (its hotspot SSID, e.g. `Xbt-F-1a2b3c`) and a
 * controller id we choose:
 *   capture/<falcon>/<controller>/_connect          ConnectMessagePayload{protocolVersion = 1}
 *   monitor/<controller>/<falcon>/_connack          same
 *   capture/<falcon>/<controller>/_startPushStream  PullStreamParams (protobuf, see [pullStreamParams])
 *   capture/<falcon>/<controller>/_keepPushStream   empty, every 2 s
 *   capture/<falcon>/<controller>/_stopPushStream   empty
 * The Falcon then connects as SRT caller to our listener and sends one RTP packet per SRT
 * message (see [FalconDepay]).
 *
 * Plain request/answer topics (no ids): AZR -> AZA firmware version, ULWCR -> ULWCA set the
 * Falcon's client Wi-Fi ("upload Wi-Fi"), ULGWIR -> ULGWIA list it.
 */
object FalconProtocol {
    const val DEFAULT_HOST = "192.168.5.1"
    const val MQTT_PORT = 1883
    const val DEFAULT_SRT_PORT = 61016
    const val VIDEO_SSRC = 1234
    const val AUDIO_SSRC = 1235
    const val DATA_SSRC = 1236
    /** VideoCodecConfig.format the XbotGo app sends; the Falcon answers with H.264. */
    const val FORMAT_H264 = 100

    val CONNECT_PAYLOAD = byteArrayOf(0x08, 0x01)

    data class Level(val width: Int, val height: Int, val fps: Int, val bitrate: Int) {
        val label get() = "${width}×${height} · ${fps} fps · ${"%.1f".format(bitrate / 1_000_000.0)} Mbit/s"
    }

    /**
     * Quality choices for the stream the Falcon sends (and the phone forwards unchanged).
     * Each entry is a ladder: the Falcon uses the first level and may step down the list when
     * the link to the phone is weak (its adaptive bitrate). Tested: 1080p 8 Mbit/s and 720p 3 Mbit/s.
     */
    val qualities = listOf(
        listOf(Level(1920, 1080, 30, 8_000_000), Level(1920, 1080, 30, 6_000_000), Level(1280, 720, 30, 3_000_000)),
        listOf(Level(1920, 1080, 30, 6_000_000), Level(1920, 1080, 30, 4_000_000), Level(1280, 720, 30, 2_000_000)),
        listOf(Level(1920, 1080, 30, 4_000_000), Level(1280, 720, 30, 3_000_000), Level(1280, 720, 30, 2_000_000)),
        listOf(Level(1280, 720, 30, 4_000_000), Level(1280, 720, 30, 3_000_000), Level(1280, 720, 30, 2_000_000)),
        listOf(Level(1280, 720, 30, 3_000_000), Level(1280, 720, 30, 2_000_000), Level(1280, 720, 30, 1_333_333), Level(640, 360, 30, 888_888)),
        listOf(Level(1280, 720, 30, 2_000_000), Level(1280, 720, 30, 1_333_333), Level(640, 360, 30, 888_888)),
        listOf(Level(640, 360, 30, 1_000_000), Level(640, 360, 30, 700_000)),
    )

    fun captureTopic(falcon: String, controller: String, name: String) = "capture/$falcon/$controller/$name"
    fun monitorTopic(controller: String, falcon: String, name: String) = "monitor/$controller/$falcon/$name"

    /** Falcon ids look like the hotspot SSID: `Xbt-F-` plus 6 hex digits. */
    fun isFalconId(s: String) = Regex("Xbt-F-[0-9a-fA-F]{6}").matches(s)

    /**
     * Password of the Falcon's own hotspot: the first 11 hex digits of SHA-256(SSID + "DragonflySalt").
     * The firmware writes it into its hostapd config on every start (dragonfly_wifi_init.sh, 6.2.1;
     * the factory fallback `Xbt-F-000000` uses the same rule) and the XbotGo app computes it the
     * same way, so it cannot be changed and needs no input. The SSID's hex digits are lower case.
     */
    fun hotspotPassword(id: String): String {
        val ssid = canonicalId(id)
        return java.security.MessageDigest.getInstance("SHA-256").digest((ssid + HOTSPOT_SALT).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(11)
    }
    private const val HOTSPOT_SALT = "DragonflySalt"

    /** `Xbt-F-` plus the hex digits in lower case, as the hotspot SSID spells it. */
    fun canonicalId(id: String) = id.trim().let { if (isFalconId(it)) "Xbt-F-" + it.substring(6).lowercase() else it }

    /** SSID as Android reports it (may be quoted) -> Falcon id, or null. */
    fun idFromSsid(ssid: String?): String? = ssid?.trim()?.removeSurrounding("\"")?.takeIf(::isFalconId)

    fun pullStreamParams(ips: List<String>, port: Int, levels: List<Level>): ByteArray {
        val out = ByteArrayOutputStream()
        field(out, 1, VIDEO_SSRC.toLong()); field(out, 2, AUDIO_SSRC.toLong()); field(out, 3, DATA_SSRC.toLong())
        ips.forEach { bytes(out, 4, it.toByteArray()) }
        levels.forEach { l ->
            val m = ByteArrayOutputStream()
            field(m, 1, FORMAT_H264.toLong()); field(m, 2, l.width.toLong()); field(m, 3, l.height.toLong())
            field(m, 4, l.fps.toLong()); field(m, 5, l.bitrate.toLong())
            bytes(out, 5, m.toByteArray())
        }
        field(out, 6, port.toLong())
        return out.toByteArray()
    }

    /** Company id of the Falcon's Bluetooth manufacturer data. */
    const val ADVERT_COMPANY = 0xFFFF

    data class Advert(val id: String, val firmware: String?, val live: Boolean)

    /**
     * Manufacturer data of the Falcon's Bluetooth advertisement (24 bytes on firmware 6.2.1):
     * flag, IPv4 (always the hotspot address), firmware a.b.c.d, colour, live status,
     * length of the alias, alias (= Falcon id).
     */
    fun parseAdvert(d: ByteArray?): Advert? {
        if (d == null || d.size < 12) return null
        val len = d[11].toInt() and 0xFF
        if (12 + len > d.size) return null
        val id = String(d, 12, len, Charsets.UTF_8).takeIf(::isFalconId) ?: return null
        return Advert(id, "${d[5].toInt() and 0xFF}.${d[6].toInt() and 0xFF}.${d[7].toInt() and 0xFF}", d[10].toInt() != 0)
    }

    /** AZA payload: api, sub, patch, hardware, then serial strings. */
    fun parseVersion(aza: ByteArray): String? =
        if (aza.size >= 3) "${aza[0].toInt() and 0xFF}.${aza[1].toInt() and 0xFF}.${aza[2].toInt() and 0xFF}" else null

    /** What a Falcon says about itself in AZA; [id] is null when the answer has no CPU serial. */
    data class Version(val firmware: String, val hardware: Int, val cpuSerial: String, val deviceSerial: String) {
        val id: String? get() = cpuSerial.takeIf { it.isNotEmpty() }?.let(::idFromCpuSerial)
    }

    /**
     * AZA in full: four version bytes (a.b.c, hardware), then the CPU serial (16 hex characters)
     * and the device serial, NUL-padded. Null for anything shorter (another MQTT broker, say).
     */
    fun parseVersionInfo(aza: ByteArray): Version? {
        if (aza.size < 4) return null
        val end = (4 until aza.size).firstOrNull { aza[it].toInt() == 0 } ?: aza.size
        val text = String(aza, 4, end - 4, Charsets.US_ASCII)
        val serial = text.take(16).takeIf { Regex("[0-9a-fA-F]{16}").matches(it) } ?: ""
        return Version("${aza[0].toInt() and 0xFF}.${aza[1].toInt() and 0xFF}.${aza[2].toInt() and 0xFF}",
            aza[3].toInt() and 0xFF, serial, if (serial.isEmpty()) text else text.substring(16))
    }

    /**
     * The Falcon's id (= its hotspot name) from its CPU serial: the firmware names its hotspot
     * "Xbt-F-" + the last six hex digits of SHA-256(serial) (get_cpuinfo.sh / dragonfly_wifi_init.sh).
     * So a Falcon found on the network tells which one it is, without Bluetooth.
     */
    fun idFromCpuSerial(serial: String): String =
        "Xbt-F-" + java.security.MessageDigest.getInstance("SHA-256").digest(serial.trim().toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it) }.takeLast(6)

    /**
     * JSON for ULWCR. The Falcon Base64-decodes `password` (falcon::Base64Decode in
     * falcon_uploader) before handing it to wpa_supplicant; a plain password ends up as junk
     * and the connection fails with WRONG_KEY (answer UC01). The SSID is sent as is.
     */
    fun wifiConfigJson(ssid: String, password: String) =
        "{\"ssid\":${jsonString(ssid)},\"password\":${jsonString(java.util.Base64.getEncoder().encodeToString(password.toByteArray(Charsets.UTF_8)))}}"

    fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    // --- protobuf helpers -------------------------------------------------------------
    internal fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            val b = (v and 0x7F).toInt(); v = v ushr 7
            if (v == 0L) { out.write(b); return }
            out.write(b or 0x80)
        }
    }
    private fun field(out: ByteArrayOutputStream, f: Int, v: Long) { varint(out, (f shl 3).toLong()); varint(out, v) }
    private fun bytes(out: ByteArrayOutputStream, f: Int, b: ByteArray) {
        varint(out, ((f shl 3) or 2).toLong()); varint(out, b.size.toLong()); out.write(b)
    }

    /** Reads a varint at [pos]; returns value and the next position, or null if truncated. */
    internal fun readVarint(b: ByteArray, pos: Int, end: Int = b.size): Pair<Long, Int>? {
        var r = 0L; var shift = 0; var i = pos
        while (i < end && shift < 64) {
            val x = b[i].toInt() and 0xFF; i++
            r = r or ((x and 0x7F).toLong() shl shift)
            if (x < 0x80) return r to i
            shift += 7
        }
        return null
    }
}
