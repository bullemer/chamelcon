package de.xbg.chameleonstream

import java.net.URLDecoder

/**
 * Builds the URL handed to RootEncoder.
 *
 * SRT targets the Matchday Control Center (broadcast-control): MediaMTX listens on UDP 8890,
 * stream id `publish:camN` (or `publish:camN:<user>:<password>` when a camera password is set),
 * optional AES passphrase.
 *
 * RootEncoder's SRT client reads `streamid`, `latency` and `passphrase` from the query string
 * but does NOT URL-decode them and expects latency in milliseconds, while links copied from
 * broadcast-control (ffmpeg/OBS style) are URL-encoded and give latency in microseconds.
 * [normalize] converts such links.
 */
object StreamTarget {

    const val SRT_PORT = 8890
    const val DEFAULT_LATENCY_MS = 300
    const val CAMERA_USER = "camera"
    val cameras = listOf("cam1", "cam2", "cam3", "cam4", "cam5", "cam6")

    data class Srt(
        val host: String,
        val port: Int = SRT_PORT,
        val camera: String = "cam1",
        val latencyMs: Int = DEFAULT_LATENCY_MS,
        val passphrase: String = "",
        val cameraPassword: String = "",
    ) {
        val streamId: String
            get() = if (cameraPassword.isEmpty()) "publish:$camera" else "publish:$camera:$CAMERA_USER:$cameraPassword"

        /** URL in the form RootEncoder understands (raw stream id, latency in ms). */
        fun url(): String {
            val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val sb = StringBuilder("srt://$h:$port?streamid=$streamId&latency=$latencyMs")
            if (passphrase.isNotEmpty()) sb.append("&passphrase=").append(passphrase)
            return sb.toString()
        }

        /** Returns an error text, or null when the settings are usable. */
        fun validate(): String? = when {
            host.isBlank() -> "Enter the laptop address (e.g. 192.168.1.50)"
            host.any { it.isWhitespace() || it in "/?#&" } -> "Laptop address must be an IP or host name only"
            port !in 1..65535 -> "Port must be 1-65535"
            latencyMs !in 20..8000 -> "Latency must be 20-8000 ms"
            passphrase.isNotEmpty() && passphrase.length !in 10..79 -> "Passphrase must be 10-79 characters"
            (passphrase + cameraPassword).any { it in "&= " } -> "Passphrase/password must not contain & = or spaces"
            else -> null
        }
    }

    /** Parse the shared address field and imported links without guessing a mistyped port. */
    fun address(text: String): Pair<String, Int> {
        val authority = text.trim()
        require(authority.isNotEmpty()) { "Enter the laptop address" }
        var host = authority
        var portText: String? = null
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            require(end > 1) { "Invalid bracketed IPv6 address" }
            host = authority.substring(1, end)
            val rest = authority.substring(end + 1)
            require(rest.isEmpty() || rest.startsWith(':')) { "Use [IPv6]:port" }
            if (rest.isNotEmpty()) portText = rest.substring(1)
        } else if (authority.count { it == ':' } == 1) {
            host = authority.substringBefore(':')
            portText = authority.substringAfter(':')
        }
        require(host.isNotEmpty() && host.none { it.isWhitespace() || it in "/?#&@[]" }) { "Invalid laptop address" }
        if (host.contains(':') || authority.startsWith("[")) {
            require(runCatching { java.net.URI("srt://[$host]").host }.getOrNull() != null) { "Invalid IPv6 address" }
        }
        val port = if (portText == null) SRT_PORT else {
            require(portText.matches(Regex("[0-9]+"))) { "Port must be 1-65535" }
            requireNotNull(portText.toIntOrNull()?.takeIf { it in 1..65535 }) { "Port must be 1-65535" }
        }
        return host to port
    }

    /** Parses an srt:// link (e.g. copied from broadcast-control) into settings; null if it isn't one. */
    fun parseSrt(link: String): Srt? {
        val s = link.trim()
        if (!s.startsWith("srt://", ignoreCase = true)) return null
        val rest = s.substring(6)
        val hostPort = rest.substringBefore('?').substringBefore('/')
        val (host, port) = address(hostPort)
        val q = query(s)
        val sid = q["streamid"] ?: rest.substringBefore('?').substringAfter('/', "").takeIf { it.isNotEmpty() }
        // "publish:cam3" or "publish:cam3:camera:secret" (MediaMTX syntax); "#!::r=cam3,m=publish" not handled.
        val parts = sid?.split(':') ?: emptyList()
        val camera = parts.getOrNull(1)?.takeIf { parts.firstOrNull() == "publish" } ?: parts.firstOrNull() ?: "cam1"
        val password = if (parts.size >= 4 && parts[0] == "publish") parts.subList(3, parts.size).joinToString(":") else ""
        return Srt(
            host = host,
            port = port,
            camera = camera,
            latencyMs = q["latency"]?.toLongOrNull()?.let(::latencyToMs) ?: DEFAULT_LATENCY_MS,
            passphrase = q["passphrase"] ?: "",
            cameraPassword = password,
        )
    }

    /**
     * URL ready for RootEncoder. SRT links are rebuilt (decoded stream id, latency in ms);
     * everything else is passed through.
     */
    fun normalize(url: String): String = parseSrt(url)?.url() ?: url.trim()

    /** ffmpeg/libsrt URLs use microseconds, srt-live-transmit/RootEncoder milliseconds. */
    private fun latencyToMs(v: Long): Int = (if (v > 10_000) v / 1000 else v).toInt().coerceIn(20, 8000)

    private fun query(url: String): Map<String, String> =
        url.substringAfter('?', "").split('&').filter { '=' in it }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=')
            k to try { URLDecoder.decode(v, "UTF-8") } catch (e: IllegalArgumentException) { v }
        }
}
