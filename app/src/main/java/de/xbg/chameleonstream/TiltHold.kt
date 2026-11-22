package de.xbg.chameleonstream

import kotlin.math.abs
import kotlin.math.sign

/**
 * Brings the gimbal back to the user's tilt after tracking starts.
 *
 * Findings (2026-11-22, firmware SDK V3.3.3): the 11v11 "Soccerbase" profile (modes 4/11/12)
 * re-centres the pitch and drives it to its built-in pitchInit 12° (positive = down) on every
 * tracking start. A manual pitch move *during* tracking is kept. So: wait until the firmware's
 * own move has settled, then drive to [target] with motor commands, closed loop on the "Pit"
 * value of the gimbal's 10 fps debug text.
 *
 * [onPitch] is called with each reported pitch and returns the motor speed to send
 * (negative = up, 0 = stop) or null for "send nothing".
 */
class TiltHold(
    private val settleFrames: Int = 10,      // ~1 s without movement = firmware's move done
    private val timeoutFrames: Int = 150,    // give up after ~15 s
) {
    var target: Float? = null
    var active = false
        private set

    private var last = Float.NaN
    private var still = 0
    private var frames = 0
    private var driving = false

    /** Call when tracking has (re)started. */
    fun arm() {
        active = target != null
        last = Float.NaN; still = 0; frames = 0; driving = false
    }

    /** User took over (aim buttons) or tracking stopped. */
    fun cancel() {
        active = false
        driving = false
    }

    fun onPitch(pitch: Float): Int? {
        val t = target
        if (!active || t == null) return null
        if (++frames > timeoutFrames) {
            cancel(); return 0
        }
        if (!driving) {
            still = if (!last.isNaN() && abs(pitch - last) < 0.05f) still + 1 else 0
            last = pitch
            if (still < settleFrames) return null
            driving = true
        }
        val err = t - pitch
        if (abs(err) <= TOLERANCE) {
            cancel(); return 0
        }
        // ~4°/s at 300; slow down close to the target to avoid overshoot.
        val speed = (abs(err) * 60f).coerceIn(MIN_SPEED, MAX_SPEED)
        return (sign(err) * speed).toInt()
    }

    companion object {
        const val TOLERANCE = 0.4f
        const val MIN_SPEED = 80f
        const val MAX_SPEED = 300f

        private val pitchRe = Regex("""Pit(-?\d+(?:\.\d+)?)""")
        private val targetsRe = Regex("""SZ(\d+) """)

        fun parsePitch(debugText: String): Float? = pitchRe.find(debugText)?.groupValues?.get(1)?.toFloatOrNull()
        fun parseTargets(debugText: String): Int? = targetsRe.find(debugText)?.groupValues?.get(1)?.toIntOrNull()

        /** Human-readable tilt: firmware pitch is positive downwards. */
        fun describe(pitch: Float): String = when {
            pitch > 0.3f -> "%.1f° down".format(pitch)
            pitch < -0.3f -> "%.1f° up".format(-pitch)
            else -> "level"
        }
    }
}
