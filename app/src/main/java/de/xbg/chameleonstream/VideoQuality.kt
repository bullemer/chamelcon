package de.xbg.chameleonstream

/**
 * Resolution sent to the server. Bitrates follow the broadcast-control recommendations
 * (match camera 1080p 6 Mbit/s, reporter 720p 3 Mbit/s); H.264, 30 fps, keyframe every second.
 */
data class VideoQuality(val id: String, val width: Int, val height: Int, val bitrate: Int) {
    val label: String
        get() = "${height}p  ($width×$height · ${bitrate / 1_000_000} Mbit/s)"

    companion object {
        const val FPS = 30
        val all = listOf(
            VideoQuality("720p", 1280, 720, 3_000_000),
            VideoQuality("1080p", 1920, 1080, 6_000_000),
            VideoQuality("1440p", 2560, 1440, 10_000_000),
            VideoQuality("2160p", 3840, 2160, 16_000_000),
        )
        const val DEFAULT_ID = "1080p"

        fun byId(id: String?) = all.firstOrNull { it.id == id } ?: all.first { it.id == DEFAULT_ID }
    }
}
