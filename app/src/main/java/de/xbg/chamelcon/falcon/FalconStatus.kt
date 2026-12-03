package de.xbg.chamelcon.falcon

import de.xbg.chamelcon.Modes

/**
 * Binary status messages of the Falcon (firmware 6.2.1, matched against the XbotGo app 5.4.0).
 *
 *   BPR 03       -> BPA  u16 current mode, then 3-byte entries (u16 mode id, u8 flag)
 *   AVR u16 mode -> AVA  01 = accepted                       (set sport mode)
 *   CTR 01       -> AJR  u8 battery %, u8 charging           (AJR also arrives unasked)
 *   AKR 01       -> AKA  record state (same layout as the AMR event)
 *   AMR          record event: u8 state (0 recording, 1 paused, 2 idle, 3 saving), u16 error code
 *   ALR          record command: cmd (0 start, 1 pause, 2 resume, 3 stop), cmd_origin 1,
 *                ai_analyze_flag, elec_fences_flag
 *   CSR 01       -> CSA  SD card info (all zero = no card)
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

    enum class RecState(val label: String) { RECORDING("Recording"), PAUSED("Paused"), IDLE("Not recording"), SAVING("Saving …"), UNKNOWN("?") }
    data class Record(val state: RecState, val errorCode: Int)

    fun parseRecord(b: ByteArray): Record? {
        if (b.isEmpty()) return null
        val s = when (b[0].toInt() and 0xFF) { 0 -> RecState.RECORDING; 1 -> RecState.PAUSED; 2 -> RecState.IDLE; 3 -> RecState.SAVING; else -> RecState.UNKNOWN }
        return Record(s, if (b.size >= 3) u16(b, 1) else 0)
    }

    /** Error codes seen so far; others are shown as numbers. */
    fun recordError(code: Int): String? = when (code) {
        0 -> null
        1001 -> "no SD card or SD card not ready"
        else -> "error $code"
    }

    enum class RecordCmd(val code: Int) { START(0), PAUSE(1), RESUME(2), STOP(3) }
    fun recordPayload(cmd: RecordCmd, aiAnalysis: Boolean = false, useFieldBoundary: Boolean = true) =
        byteArrayOf(cmd.code.toByte(), 1, if (aiAnalysis) 1 else 0, if (useFieldBoundary) 1 else 0)

    /** True when the CSA answer says a card is present (any non-zero byte). */
    fun sdPresent(b: ByteArray) = b.any { it.toInt() != 0 }

    /**
     * Falcon mode ids beyond the Chameleon list, from ModeConfig in the XbotGo app 5.4.0
     * (defpackage/cam.java): 36-39 basketball multi-player with ShotType.HighAngle
     * (5-8 are the LowAngle versions), 41-44 basketball TrackType.KPT, no age split.
     */
    private val extraLabels = mapOf(
        36 to "Basketball full court, high angle", 37 to "Basketball full court, high angle (U14)",
        38 to "Basketball half court, high angle", 39 to "Basketball half court, high angle (U14)",
        41 to "Basketball half court, player tracking (low)", 42 to "Basketball full court, player tracking (low)",
        43 to "Basketball half court, player tracking (high)", 44 to "Basketball full court, player tracking (high)",
    )
    /** 0 is what the Falcon reports after power-on, before any mode was set. */
    fun modeLabel(id: Int): String = if (id == 0) "none selected" else Modes.all.firstOrNull { it.id == id }?.label ?: extraLabels[id] ?: "Mode $id"

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
}
