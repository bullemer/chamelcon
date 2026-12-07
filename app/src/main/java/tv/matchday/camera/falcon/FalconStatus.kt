package tv.matchday.camera.falcon

import tv.matchday.camera.Modes

/**
 * Binary status messages of the Falcon (firmware 6.2.1).
 *
 *   BPR 03       -> BPA  u16 current mode, then 3-byte entries (u16 mode id, u8 flag)
 *   AVR u16 mode -> AVA  01 = accepted                       (set sport mode)
 *   CTR 01       -> AJR  u8 battery %, u8 charging           (AJR also arrives unasked)
 *   ALR          record command: cmd (0 start, 1 pause, 2 resume, 3 stop), cmd_origin 1,
 *                ai_analyze_flag, elec_fences_flag
 *   AMR          record event, also the answer to ALR: u8 state, u16 error code, u32 seconds,
 *                u8 origin, u8 saving, u8 ai, u8 boundary, u16 countdown
 *   AKR 01       -> AKA  record state: u8 state, u32 seconds, u8 ai, u8 boundary, u8 origin,
 *                u16 countdown, u16 marks. No error code: only AMR carries one.
 *                state: 0 recording, 1 paused, 2 idle, 3 countdown of a scheduled recording
 *   ANR 01       -> ANA  record settings of the current sport mode (339 bytes): u16 mode,
 *                u8 time stamp, u8 mute, u8 resolution id, 64-byte resolution name, u8 auto zoom,
 *                u8 auto tracking, u16 rotation range (degrees, 65535 = no limit), u16 speed
 *                (stored, not used by the firmware), u16 countdown, u8 anti-flicker, u8 count
 *                and the list of resolutions
 *   AOR          sets them: the same block. Only taken while nothing is recorded.
 *   CRR 01       -> CRA  anti-flicker choices, one byte each: 0 auto, 1 = 50 Hz, 2 = 60 Hz
 *   WBLR {"enable":bool} -> WBLA {"success":bool}; GWBLR {} -> GWBLA {"enable":bool}   white balance lock
 *   CMSR {"mode":n} -> CMSA; CMGR {} -> CMGA {"mode":n}   format of the SD recording: 0 = H.264,
 *                1 = H.265 (factory setting). The live picture stays H.264.
 *   DBR  u8 type, i8 value   zoom: type 0 = one step in (+1) or out (-1), type 1 = jump to
 *                1x, 2x or 3x (value 1..3). Inside the Falcon the zoom runs from 10 to 30 (1.0x to 3.0x).
 *   DCR 01       -> DCA  current zoom (also sent when it changes)
 *   CSR 01       -> CSA  SD card: i8 mount (0 none, 1 ready, other = must be formatted),
 *                u32 size and u32 free space in tenths of a GB, u32 card speed. Unlike the
 *                other messages these numbers are little-endian (a 32 GB card after formatting:
 *                01 29010000 28010000 00000000 = ready, 29.7 GB, 29.6 GB free); a card the
 *                Falcon cannot mount gave mount -5 (fb) and zeros.
 *
 * The layouts and the conditions of a recording start are read from the firmware (multi_media,
 * recorder.c): a start with elec_fences_flag 1 is refused with error 1070 when no pitch boundary
 * is set, with ai_analyze_flag 1 and no pitch marking with 1060; then the card (1001, 1002,
 * 1000 under 1 GB free), the battery (1010 under 5 %), heat (1080, 1081) and busy (1030).
 */
object FalconStatus {
    data class ModeList(val current: Int, val supported: List<Int>)

    fun parseModeList(b: ByteArray): ModeList? {
        if (b.size < 2) return null
        val current = u16(b, 0)
        val ids = ArrayList<Int>()
        var i = 2
        while (i + 3 <= b.size) { ids.add(u16(b, i)); i += 3 }
        return ModeList(current, ids)
    }

    fun setModePayload(mode: Int) = byteArrayOf((mode shr 8).toByte(), mode.toByte())

    data class Battery(val percent: Int, val charging: Boolean)
    fun parseBattery(b: ByteArray): Battery? =
        if (b.isEmpty()) null else Battery(b[0].toInt() and 0xFF, b.size > 1 && b[1].toInt() != 0)

    enum class RecState(val label: String) { RECORDING("Recording"), PAUSED("Paused"), IDLE("Not recording"), COUNTDOWN("Recording starts soon"), UNKNOWN("?") }
    /** [seconds] recorded so far, [saving] = the Falcon is still writing the file after a stop. */
    /** [marks] = highlights marked in this recording (AKA only). */
    data class Record(val state: RecState, val errorCode: Int = 0, val seconds: Int = 0, val saving: Boolean = false, val marks: Int = 0) {
        val active get() = state == RecState.RECORDING || state == RecState.PAUSED
        /** What the status lines show: state, time, and why a start was refused. */
        fun text(): String = when {
            active -> state.label + " " + clock(seconds)
            saving -> "Saving the recording …"
            else -> state.label
        } + (recordError(errorCode)?.let { ": $it" } ?: "")
    }

    private fun recState(b: Int) = when (b) { 0 -> RecState.RECORDING; 1 -> RecState.PAUSED; 2 -> RecState.IDLE; 3 -> RecState.COUNTDOWN; else -> RecState.UNKNOWN }

    /** AMR: what happened to a record command, or a change the Falcon reports by itself. */
    fun parseRecordEvent(b: ByteArray): Record? {
        if (b.isEmpty()) return null
        return Record(recState(b[0].toInt() and 0xFF), if (b.size >= 3) u16(b, 1) else 0,
            if (b.size >= 7) u32(b, 3) else 0, b.size >= 9 && b[8].toInt() != 0)
    }

    /** AKA: the answer to the state question: state, u32 seconds, ai, boundary, origin, u16 countdown, u16 marks. No error code. */
    fun parseRecordState(b: ByteArray): Record? {
        if (b.isEmpty()) return null
        return Record(recState(b[0].toInt() and 0xFF), 0, if (b.size >= 5) u32(b, 1) else 0, marks = if (b.size >= 12) u16(b, 10) else 0)
    }

    // ---------------------------------------------------------------- the Falcon's own live stream
    /**
     * The Falcon streams by itself (firmware RTMPPushService, librtmp in its FFmpeg with OpenSSL):
     * IBIR = start (rtmp(s) address NUL-padded to 512 bytes + resolution), IBKR = stop,
     * IBJR -> IBJA = state, IBLR = state changes. State byte: 0 live, 1 start failed, 6 idle
     * (anything else, e.g. right after power-on: idle). 4K is refused. H.264 + AAC, 30 fps.
     */
    enum class SelfLive { IDLE, LIVE, FAILED }
    fun parseSelfLive(b: ByteArray): SelfLive? = when (b.firstOrNull()?.toInt()?.and(0xFF)) {
        null -> null; 0 -> SelfLive.LIVE; 1 -> SelfLive.FAILED; else -> SelfLive.IDLE
    }
    /** Resolution of the Falcon's own stream (bitrates as measured: the Falcon chooses them). */
    enum class SelfQuality(val code: Int, val label: String) { P1080(1, "1080p · about 3 Mbit/s"), P720(0, "720p · about 1.6 Mbit/s") }
    const val SELF_URL_MAX = 511
    fun selfLivePayload(url: String, q: SelfQuality): ByteArray {
        val u = url.trim().toByteArray(Charsets.UTF_8)
        require(u.size <= SELF_URL_MAX) { "the address is too long for the Falcon (at most $SELF_URL_MAX characters)" }
        return u + ByteArray(512 - u.size) + byteArrayOf(q.code.toByte())
    }

    // ---------------------------------------------------------------- heat warnings
    /**
     * The Falcon watches its own temperatures (firmware 6.2.1, misc_app) but never sends the
     * values, only warnings on CGA: one signed byte, published RETAINED, so a new subscription
     * gets the current one at once.
     *   -3 chip (SoC, thermal_zone0, checked every 10 s) over 115 °C. The firmware then stops
     *      watching, and nothing clears it until the Falcon is restarted.
     *   -2 battery over 65 °C, -4 battery below 0 °C, +2 battery back to normal.
     *   +3 would clear the chip warning (multi_media handles it, misc_app never sends it).
     * On -2 / -3 the Falcon stops its SD recording (error 1080 / 1081) and its own live stream,
     * and refuses to start them again while the warning is set.
     */
    enum class Heat(val code: Int, val text: String) {
        CHIP_HOT(-3, "The Falcon is overheating (chip over 115 °C): it has stopped its SD recording and its own stream. Switch it off and let it cool down in the shade."),
        BATTERY_HOT(-2, "The Falcon's battery is too hot (over 65 °C): SD recording and the Falcon's own stream are stopped. Shade it and unplug the charger."),
        BATTERY_COLD(-4, "The Falcon's battery is too cold (below 0 °C): it may stop charging or switch off. Keep it warm."),
    }

    /** The warnings after one CGA byte; an unknown code changes nothing. */
    fun afterHeatWarning(before: Set<Heat>, b: ByteArray): Set<Heat> = when (b.firstOrNull()?.toInt()) {
        -3 -> before + Heat.CHIP_HOT
        3 -> before - Heat.CHIP_HOT
        -2 -> before - Heat.BATTERY_COLD + Heat.BATTERY_HOT
        -4 -> before - Heat.BATTERY_HOT + Heat.BATTERY_COLD
        2 -> before - Heat.BATTERY_HOT - Heat.BATTERY_COLD
        else -> before
    }

    /** A refused or stopped recording tells the same (in case the CGA message was missed). */
    fun heatFromRecordError(code: Int): Heat? = when (code) {
        1080 -> Heat.BATTERY_HOT
        1081 -> Heat.CHIP_HOT
        else -> null
    }

    // ---------------------------------------------------------------- aim, highlights, power off
    /** AYR: hold-to-move like the XbotGo joystick. Direction 0 up, 1 down, 2 left, 3 right. */
    enum class Aim(val code: Int) { UP(0), DOWN(1), LEFT(2), RIGHT(3) }
    /** Operation: 1 = start moving, 2 = stop, 0 = one short step. */
    fun aimPayload(d: Aim, op: Int) = byteArrayOf(d.code.toByte(), op.toByte())

    /** APA (answer to a highlight mark, APR): u8 result (0 = marked, 1 = not recording), u16 marks so far. */
    data class MarkResult(val marked: Boolean, val count: Int)
    fun parseMark(b: ByteArray): MarkResult? = if (b.size < 3) null else MarkResult(b[0].toInt() == 0, u16(b, 1))


    /**
     * The record state after an AKA answer. The answer has no error code, so the reason why the
     * last start was refused stays on screen until a recording runs or a new command is sent.
     */
    fun afterStateAnswer(before: Record?, answer: Record): Record =
        if (before != null && !answer.active && !before.active) answer.copy(errorCode = before.errorCode, saving = before.saving) else answer

    const val NO_BOUNDARY = 1070
    /** Why the Falcon refused to record (codes from its firmware and the XbotGo app). */
    fun recordError(code: Int): String? = when (code) {
        0 -> null
        1000 -> "the SD card is full (less than 1 GB free)"
        1001 -> "no SD card in the Falcon"
        1002 -> "the Falcon cannot use this SD card, it has to be formatted"
        1003 -> "writing to the SD card failed"
        1010 -> "the battery is too low"
        1020 -> "the gimbal is locked"
        1030 -> "the Falcon is busy (update, pitch scan or multi-camera mode)"
        1040 -> "the Falcon is switching off"
        1060 -> "the pitch is not marked"
        NO_BOUNDARY -> "no pitch boundary is set"
        1080, 1081 -> "the Falcon is too hot"
        else -> "error $code"
    }

    enum class RecordCmd(val code: Int) { START(0), PAUSE(1), RESUME(2), STOP(3) }
    /**
     * [useFieldBoundary] on a start asks the Falcon to keep to the pitch boundary; it refuses the
     * start with [NO_BOUNDARY] when none is set. The other commands ignore the flags.
     */
    fun recordPayload(cmd: RecordCmd, aiAnalysis: Boolean = false, useFieldBoundary: Boolean = false) =
        byteArrayOf(cmd.code.toByte(), 1, if (aiAnalysis) 1 else 0, if (useFieldBoundary) 1 else 0)

    /**
     * The Falcon's record settings of one sport mode, kept as the Falcon sent them: a change
     * sends its own block back with only the changed bytes replaced, so nothing else moves.
     */
    class RecordParams(private val raw: ByteArray) {
        val mode get() = u16(raw, 0)
        val autoZoom get() = raw[69].toInt() != 0
        val autoTracking get() = raw[70].toInt() != 0
        /** How far the Falcon turns, in degrees; [tv.matchday.camera.Tuning.FALCON_NO_LIMIT] in modes that turn all round. */
        val rotationRange get() = u16(raw, RANGE_AT)
        fun withRotationRange(degrees: Int) = RecordParams(raw.copyOf().also { it[RANGE_AT] = (degrees shr 8).toByte(); it[RANGE_AT + 1] = degrees.toByte() })
        /** The time of day the Falcon writes into the picture (bottom left), in the stream and on the card. */
        val timeStamp get() = raw[2].toInt() != 0
        fun withTimeStamp(on: Boolean) = with(2, if (on) 1 else 0)
        fun withAutoZoom(on: Boolean) = with(69, if (on) 1 else 0)
        fun withAutoTracking(on: Boolean) = with(70, if (on) 1 else 0)

        /** Anti-flicker: 0 auto, 1 = 50 Hz, 2 = 60 Hz. */
        val flicker get() = raw[FLICKER_AT].toInt() and 0xFF
        fun withFlicker(id: Int) = with(FLICKER_AT, id)

        /** Picture size and frame rate of the SD recording, e.g. 3 = "4K/30fps". */
        data class Resolution(val id: Int, val name: String)
        val resolution get() = Resolution(raw[4].toInt() and 0xFF, text(5))
        /** What this sport mode can record in. */
        val resolutions: List<Resolution> get() = (0 until (raw[78].toInt() and 0xFF)).mapNotNull { i ->
            val at = 79 + i * 65
            if (at + 65 <= raw.size) Resolution(raw[at].toInt() and 0xFF, text(at + 1)) else null
        }
        fun withResolution(r: Resolution) = RecordParams(raw.copyOf().also {
            it[4] = r.id.toByte()
            it.fill(0, 5, 69)
            r.name.toByteArray().copyInto(it, 5, 0, minOf(r.name.toByteArray().size, 63))
        })

        /** The same choices, whatever else the two blocks hold (the Falcon leaves old text behind a shorter name). */
        fun sameSettings(o: RecordParams) = mode == o.mode && timeStamp == o.timeStamp && autoZoom == o.autoZoom && autoTracking == o.autoTracking &&
            rotationRange == o.rotationRange && flicker == o.flicker && resolution.id == o.resolution.id

        fun payload() = raw.copyOf()
        private fun with(at: Int, v: Int) = RecordParams(raw.copyOf().also { it[at] = v.toByte() })
        private fun text(at: Int): String { val end = (at until at + 64).firstOrNull { raw[it].toInt() == 0 } ?: (at + 64); return String(raw, at, end - at) }
        private companion object { const val RANGE_AT = 71; const val FLICKER_AT = 77 }
    }

    fun flickerLabel(id: Int) = when (id) { 0 -> "Automatic"; 1 -> "50 Hz (Europe)"; 2 -> "60 Hz (America)"; else -> "Setting $id" }
    /** CRA: the anti-flicker choices of this Falcon, automatic first. */
    fun parseFlickerList(b: ByteArray): List<Int> = b.map { it.toInt() and 0xFF }.distinct().sorted()

    /** {"enable":true} / {"mode":1} / {"success":true}: one value of a small JSON answer, null when absent. */
    fun jsonBool(json: String, key: String): Boolean? = Regex("\"$key\"\\s*:\\s*(true|false)").find(json)?.groupValues?.get(1)?.toBoolean()
    fun jsonInt(json: String, key: String): Int? = Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)?.toInt()

    const val CODEC_H264 = 0
    const val CODEC_H265 = 1
    fun codecLabel(mode: Int) = if (mode == CODEC_H264) "H.264 (plays everywhere)" else "H.265 (smaller files)"

    val ZOOM_LEVELS = 10..30
    fun zoomStep(direction: Int) = byteArrayOf(0, (if (direction > 0) 1 else -1).toByte())
    fun zoomTo(times: Int) = byteArrayOf(1, times.coerceIn(1, 3).toByte())
    /** DCA: the zoom as the Falcon counts it (10 = 1.0x … 30 = 3.0x); null when the answer holds none. */
    fun parseZoom(b: ByteArray): Int? = b.map { it.toInt() and 0xFF }.lastOrNull { it in ZOOM_LEVELS }
    fun zoomText(level: Int) = "%.1fx".format(java.util.Locale.ROOT, level / 10.0)

    /** ANA; null when the answer is too short to hold the settings. */
    fun parseRecordParams(b: ByteArray): RecordParams? = if (b.size >= 79) RecordParams(b.copyOf()) else null

    /** [present] false = no card; [ready] false with a card = the Falcon wants it formatted. */
    data class SdCard(val mount: Int, val totalTenthsGb: Int, val freeTenthsGb: Int) {
        val present get() = mount != 0
        val ready get() = mount == 1
        val full get() = ready && freeTenthsGb < 10
        fun text(): String = when {
            !present -> "no SD card"
            !ready -> "SD card must be formatted"
            full -> "SD card full"
            else -> "SD card " + gb(freeTenthsGb) + " GB free"
        }
    }

    fun parseSdCard(b: ByteArray): SdCard? {
        if (b.isEmpty()) return null
        if (b.size < 9) return SdCard(if (b.any { it.toInt() != 0 }) 1 else 0, 0, 0)
        return SdCard(b[0].toInt(), u32le(b, 1), u32le(b, 5))
    }

    private fun gb(tenths: Int) = if (tenths >= 100) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    private fun clock(seconds: Int) = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(seconds / 60, seconds % 60)

    /**
     * Falcon mode ids beyond the Chameleon list: 36-39 basketball multi-player, high angle
     * (5-8 are the low-angle versions), 41-44 basketball keypoint tracking, no age split.
     */
    private val extraLabels = mapOf(
        36 to "Basketball full court, high angle", 37 to "Basketball full court, high angle (U14)",
        38 to "Basketball half court, high angle", 39 to "Basketball half court, high angle (U14)",
        41 to "Basketball half court, player tracking (low)", 42 to "Basketball full court, player tracking (low)",
        43 to "Basketball half court, player tracking (high)", 44 to "Basketball full court, player tracking (high)",
    )
    /** 0 is what the Falcon reports after power-on, before any mode was set. */
    fun modeLabel(id: Int): String = if (id == 0) "no sport mode" else Modes.all.firstOrNull { it.id == id }?.label ?: extraLabels[id] ?: "Mode $id"

    // ---------------------------------------------------------------- gimbal (Hall) calibration
    /**
     * The Falcon's gimbal self-centering ("Hall calibration"): on the firmware it reads the ADS1110
     * Hall sensor and runs a backlash sweep so the motors know their mechanical zero (firmware log:
     * "get CUR topic! Querying hall calibration state"). It is only the motors' centre — NOT the two
     * fisheye lenses' optical calibration, which is factory data in the device_data partition and is
     * not sent over this link.
     *
     * The query is CUR, a (re)calibration request is CVR, and the state is reported on CWR (and the
     * answer to CUR). The exact state byte is not documented by XbotGo; [parseCalibration] keeps the
     * raw bytes so the mapping can be confirmed against a real Falcon.
     */
    enum class Calib(val label: String, val colour: String) {
        OK("Centred", "#A5D6A7"),
        NEEDS("Needs centring", "#FFB74D"),
        BUSY("Centring…", "#80DEEA"),
        UNKNOWN("Reported", "#BDBDBD"),
    }

    data class Calibration(val state: Calib, val raw: String) {
        fun text() = if (state == Calib.UNKNOWN) "Reported state: $raw" else "${state.label}  ·  $raw"
    }

    /**
     * Reading of a CUR/CWR calibration-state payload. The first byte is the state code; the mapping
     * below was observed on a real Falcon 6.2.1 (12-07): a fresh link in mode 0 reports 0x00, a
     * re-centre (CVR) goes 0x00 -> 0x01 briefly -> 0x02, and 0x02 stays. The raw byte is kept in
     * [Calibration.raw] so an unexpected value is still legible.
     */
    fun parseCalibration(b: ByteArray): Calibration {
        val raw = "0x" + b.joinToString("") { "%02x".format(it) }.ifEmpty { "—" }
        val state = when (b.firstOrNull()?.toInt()?.and(0xFF)) {
            0 -> Calib.NEEDS   // not centred this session (motors parked until a sport mode is set)
            1 -> Calib.BUSY    // centring now (brief)
            2 -> Calib.OK      // centred
            else -> Calib.UNKNOWN
        }
        return Calibration(state, raw)
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, o: Int) = (u16(b, o) shl 16) or u16(b, o + 2)
    private fun u32le(b: ByteArray, o: Int) = (0..3).fold(0) { v, i -> v or ((b[o + i].toInt() and 0xFF) shl (8 * i)) }
}
