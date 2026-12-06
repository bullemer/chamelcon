package tv.matchday.camera

/**
 * Picture settings of the phone's camera (phone camera and Chameleon screens): brightness
 * (exposure compensation), exposure lock, white balance lock and the frame rate.
 */
object Picture {
    const val DEFAULT_FPS = 30
    /** Frame rates the app offers when the camera has them; 30 is always there. */
    private val FAST = listOf(50, 60)

    /**
     * Frame rates for the menu. [ranges] are the camera's exposure frame-rate ranges (low to
     * high), [maxAtSize] the fastest it delivers at the chosen resolution. A rate is offered
     * only when the camera can hold it steadily (a range that ends at it): an encoder set to
     * 50 on a camera that runs 30 or 60 would give a stuttering picture.
     */
    fun fpsChoices(ranges: List<Pair<Int, Int>>, maxAtSize: Int): List<Int> =
        listOf(DEFAULT_FPS) + FAST.filter { f -> f <= maxAtSize && ranges.any { it.second == f } }

    /** The saved rate if the camera still has it at this resolution, else 30. */
    fun fps(saved: Int, choices: List<Int>) = if (saved in choices) saved else DEFAULT_FPS

    /** More pictures per second need more data for the same sharpness: half as much again at 50/60. */
    fun bitrate(base: Int, fps: Int) = if (fps >= 50) (base * 1.5).toInt() else base

    /** Exposure compensation as photographers write it: steps of [stepEv] (often 1/6 or 1/3 EV). */
    fun evText(index: Int, stepEv: Float): String {
        val ev = index * stepEv
        return if (index == 0) "normal" else "%+.1f EV".format(java.util.Locale.ROOT, ev) + if (ev > 0) " (brighter)" else " (darker)"
    }

    /** The saved brightness inside what this camera allows. */
    fun exposure(saved: Int, min: Int, max: Int) = if (min > max) 0 else saved.coerceIn(min, max)
}
