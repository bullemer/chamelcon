package de.xbg.chameleonstream

/**
 * Tracking modes = ModeConfig IDs from the XbotGo app (defpackage/cam.java, app 5.4.0),
 * sent to the gimbal with command 'p'. Verified on the Chameleon: 11 (Soccer 11v11).
 * Others are taken from the app's table; whether the Chameleon firmware supports each one is
 * shown at runtime (gimbal answers 'F <mode> ...').
 */
data class Mode(val id: Int, val label: String)

object Modes {
    const val DEFAULT_ID = 11

    val all = listOf(
        Mode(11, "Football 11v11"),
        Mode(12, "Football 11v11 (U14)"),
        Mode(3, "Football 7v7"),
        Mode(4, "Football 7v7 (U14)"),
        Mode(1, "Football 5v5"),
        Mode(2, "Football 5v5 (U14)"),
        Mode(13, "Football court / futsal"),
        Mode(14, "Football court / futsal (U14)"),
        Mode(5, "Basketball full court"),
        Mode(6, "Basketball full court (U14)"),
        Mode(7, "Basketball half court"),
        Mode(8, "Basketball half court (U14)"),
        Mode(17, "Ice hockey"),
        Mode(18, "Ice hockey (U14)"),
        Mode(25, "Handball full court"),
        Mode(26, "Handball full court (U14)"),
        Mode(27, "Handball half court"),
        Mode(28, "Handball half court (U14)"),
        Mode(40, "Volleyball"),
        Mode(15, "Lacrosse"),
        Mode(16, "Lacrosse (U14)"),
        Mode(45, "American football (close)"),
        Mode(46, "American football (mid)"),
        Mode(47, "American football (far)"),
        Mode(48, "Rugby"),
        Mode(49, "Flag football"),
        Mode(50, "Baseball"),
        Mode(23, "Tennis doubles"),
        Mode(24, "Tennis singles"),
        Mode(31, "Pickleball doubles"),
        Mode(32, "Pickleball singles"),
        Mode(33, "Badminton doubles"),
        Mode(34, "Badminton singles"),
        Mode(20, "Single person (follow me)"),
    )

    fun indexOf(id: Int) = all.indexOfFirst { it.id == id }.coerceAtLeast(0)
}
