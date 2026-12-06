package tv.matchday.camera

/**
 * Resolution sent to the server. H.264 bitrates follow the broadcast-control recommendations
 * (match camera 1080p 6 Mbit/s, reporter 720p 3 Mbit/s); H.265 needs ~40 % less for a similar
 * picture. The bitrates are for 30 fps; at 50 or 60 fps the app sends half as much again
 * (see Picture.bitrate). Keyframe every second.
 */
data class VideoQuality(val id: String, val width: Int, val height: Int, val h264: Int, val h265: Int) {
    fun bitrate(hevc: Boolean, fps: Int = Picture.DEFAULT_FPS) = Picture.bitrate(if (hevc) h265 else h264, fps)

    fun label(hevc: Boolean, fps: Int = Picture.DEFAULT_FPS) = "${height}p  ($width×$height · ${mbit(bitrate(hevc, fps))} Mbit/s)"

    companion object {
        val all = listOf(
            VideoQuality("480p", 854, 480, 1_000_000, 600_000),
            VideoQuality("720p", 1280, 720, 3_000_000, 1_800_000),
            VideoQuality("1080p", 1920, 1080, 6_000_000, 3_500_000),
            VideoQuality("1440p", 2560, 1440, 10_000_000, 6_000_000),
            VideoQuality("2160p", 3840, 2160, 16_000_000, 10_000_000),
        )
        const val DEFAULT_ID = "1080p"

        fun byId(id: String?, default: String = DEFAULT_ID) =
            all.firstOrNull { it.id == id } ?: all.first { it.id == default }

        private fun mbit(bps: Int) = "%.1f".format(java.util.Locale.ROOT, bps / 1_000_000.0).removeSuffix(".0")
    }
}

/** What the phone is used for. Each mode remembers its own resolution and camera slot. */
enum class CamMode(val key: String, val defaultQuality: String, val defaultSlot: String) {
    GIMBAL("gimbal", "1080p", "cam1"),   // XbotGo Chameleon tracks, auto zoom
    FIXED("fixed", "1080p", "cam2"),     // tripod, ultra-wide on the whole pitch
    REPORTER("reporter", "720p", "cam5"), // handheld, free framing, front/back camera
    ;

    companion object {
        fun byKey(k: String?) = entries.firstOrNull { it.key == k } ?: GIMBAL
    }
}
