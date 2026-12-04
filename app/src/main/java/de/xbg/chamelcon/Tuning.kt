package de.xbg.chamelcon

/**
 * How far and how fast a camera turns while it follows the play.
 *
 * Chameleon (the phone on the gimbal): both values travel in one command, 'r' =
 * setCaptureParameters(speed, 0, range, 0), sent before tracking starts and again when a value
 * changes. The limits are those of the XbotGo app 5.4.0 for this gimbal ("Camera Rotation
 * Angle" 60° to 150°, "Acceleration" 200 to 1000); the defaults are what that app sent in the
 * captures (122°, 1000).
 *
 * Falcon: the rotation range is part of its record settings and is kept per sport mode
 * (factory 40° to 120°; the XbotGo app offers 60° to 150°). It also stores a speed value, but
 * firmware 6.2.1 never uses it (the motor runs from a fixed table of speeds), so the app does
 * not offer one.
 */
object Tuning {
    val CHAMELEON_RANGE = 60..150
    const val CHAMELEON_RANGE_DEFAULT = 122
    val CHAMELEON_SPEED = 200..1000
    const val CHAMELEON_SPEED_DEFAULT = 1000
    val FALCON_RANGE = 40..150
    /** The Falcon's value in modes that turn all the way round. */
    const val FALCON_NO_LIMIT = 65535

    /** Slider steps of 5° / 50, so a value can be set by thumb. */
    const val RANGE_STEP = 5
    const val SPEED_STEP = 50

    fun range(v: Int, limits: IntRange = CHAMELEON_RANGE) = v.coerceIn(limits.first, limits.last)
    fun speed(v: Int) = v.coerceIn(CHAMELEON_SPEED.first, CHAMELEON_SPEED.last)

    /** Slider position (0 …) of [value] and back; values between two steps go to the nearer one. */
    fun toStep(value: Int, limits: IntRange, step: Int) = ((value.coerceIn(limits.first, limits.last) - limits.first) + step / 2) / step
    fun fromStep(position: Int, limits: IntRange, step: Int) = (limits.first + position * step).coerceIn(limits.first, limits.last)
    fun steps(limits: IntRange, step: Int) = (limits.last - limits.first) / step

    fun rangeText(v: Int) = if (v == FALCON_NO_LIMIT) "no limit" else "$v°"
    /** The speed as a share of the fastest, which is what the number means to a user. */
    fun speedText(v: Int) = "${speed(v) * 100 / CHAMELEON_SPEED.last} %"
}
