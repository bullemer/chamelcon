package tv.matchday.camera

/**
 * Live platforms reachable with a stream key. The user copies the key from the platform's
 * dashboard; the app adds the platform's ingest server. A pasted full rtmp(s):// URL is used
 * as it is (e.g. a backup server or a regional ingest).
 *
 * All servers use RTMPS (TLS), so the stream key does not travel in plain text.
 * They take H.264 + AAC only; key frames every 1-2 s (the app uses 1 s).
 */
object Destination {
    /**
     * [maxBitrate] (bit/s) and [maxHeight] (lines) are what the platform takes; 0 = no limit
     * the app enforces. The screens keep the stream within them.
     */
    enum class Platform(val key: String, val label: String, val server: String?, val keyHelp: String,
                        val maxBitrate: Int = 0, val maxHeight: Int = 0,
                        /** The platform's page where the user finds the stream key. */
                        val dashboard: String? = null, val dashboardLabel: String? = null) {
        YOUTUBE("youtube", "YouTube", "rtmps://a.rtmps.youtube.com/live2",
            "YouTube Studio → Create → Go live → Stream → \"Stream key\".",
            dashboard = "https://studio.youtube.com/", dashboardLabel = "Open YouTube Studio"),
        FACEBOOK("facebook", "Facebook", "rtmps://live-api-s.facebook.com:443/rtmp",
            "Facebook → Live video → Streaming software → \"Stream key\". Takes up to 1080p and about 6 Mbit/s; the app stays within that.",
            maxBitrate = 6_000_000, maxHeight = 1080,
            dashboard = "https://www.facebook.com/live/producer", dashboardLabel = "Open Facebook Live Producer"),
        TWITCH("twitch", "Twitch", "rtmps://ingest.global-contribute.live-video.net/app",
            "Twitch Creator Dashboard → Settings → Stream → \"Primary stream key\". Takes up to 1080p and 6 Mbit/s; the app stays within that.",
            maxBitrate = 6_000_000, maxHeight = 1080,
            dashboard = "https://dashboard.twitch.tv/settings/stream", dashboardLabel = "Open Twitch dashboard"),
        URL("url", "Other (RTMP/SRT URL)", null,
            "Full address incl. key, e.g. rtmp://server/app/key or srt://host:port?streamid=…"),
        RECORD("record", "Record only (no live stream)", null,
            "Nothing is sent live. The picture is recorded to the phone, to your cloud bucket or both, as ticked under \"Record\" below; with nothing ticked it goes to the phone (to the bucket if one is set up).");

        companion object {
            fun of(key: String?) = entries.firstOrNull { it.key == key } ?: YOUTUBE
        }
    }

    /** "Target" of [Platform.RECORD]: no live stream, the picture is only recorded. */
    const val RECORD_ONLY = "record://cloud"

    private val urlPattern = Regex("^(rtmps?|rtsps?|srt|udp)://.+", RegexOption.IGNORE_CASE)

    /** [s] is a full stream address rather than a bare key. */
    fun urlPatternMatches(s: String) = urlPattern.matches(s.trim())

    /** URL for the encoder, or null when [input] (key or URL) is unusable; see [problem]. */
    fun url(p: Platform, input: String): String? {
        val s = input.trim()
        if (p == Platform.RECORD) return RECORD_ONLY
        if (problem(p, s) != null) return null
        if (urlPattern.matches(s)) return StreamTarget.normalize(s)  // checked by problem()
        return "${p.server}/$s"
    }

    /** What is wrong with [input] for [p], or null. */
    fun problem(p: Platform, input: String): String? {
        val s = input.trim()
        return when {
            p == Platform.RECORD -> null
            s.isEmpty() -> if (p == Platform.URL) "Enter the stream URL" else "Enter the ${p.label} stream key"
            // An srt:// link is parsed (host, port); a mistyped one must not crash the screen.
            urlPattern.matches(s) -> try { StreamTarget.normalize(s); null } catch (e: IllegalArgumentException) {
                "Stream URL: ${e.message ?: "invalid address"}"
            }
            p == Platform.URL -> "The URL must start with rtmp://, rtmps://, rtsp:// or srt://"
            s.contains("://") -> "That is not a stream key; paste only the key (or a full rtmp:// URL)"
            s.any { it.isWhitespace() } -> "The stream key must not contain spaces"
            else -> null
        }
    }

    /**
     * Address safe to show in the status line and the notification: the stream key (last path
     * segment of an RTMP URL, or the query) is left out.
     */
    fun display(url: String): String {
        val s = url.trim()
        if (s == RECORD_ONLY) return "recording only"
        val scheme = s.substringBefore("://", "").lowercase()
        if (scheme.isEmpty()) return s
        val rest = s.substringAfter("://")
        // Without user:password@ (RTSP/RTMP credentials).
        val host = rest.substringBefore('/').substringBefore('?').substringAfterLast('@')
        platformOf(s)?.let { return it.label }
        return when (scheme) {
            "rtmp", "rtmps", "rtsp", "rtsps" -> if (rest.contains('/')) "$scheme://$host/…" else "$scheme://$host"
            else -> "$scheme://$host"
        }
    }

    /** The platform whose ingest server [url] uses, if any. */
    fun platformOf(url: String): Platform? =
        Platform.entries.firstOrNull { p -> p.server != null && url.trim().startsWith(p.server + "/", ignoreCase = true) }
}
