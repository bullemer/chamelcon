package tv.matchday.camera

/**
 * A Matchday Control Center that announced itself on the network (Bonjour service
 * `_matchday._tcp`, see docs/camera-interface.md in the Control Center repository).
 */
data class ControlCenter(val name: String, val hosts: List<String>, val httpPort: Int, val srtPort: Int, val api: Int?) {
    init { require(hosts.isNotEmpty()) }

    /** The address to use. A laptop can answer with several (Wi-Fi and cable on the same network). */
    val host get() = hosts.first()

    fun answersAt(address: String) = hosts.any { it.equals(address, ignoreCase = true) }

    /** What goes into the address field: the host, plus the SRT port only when it is not the usual one. */
    fun addressText() = if (srtPort == StreamTarget.SRT_PORT) host else "$host:$srtPort"

    /** "carsten-laptop · 192.168.8.10" */
    fun label() = "${name.removePrefix(NAME_PREFIX).ifBlank { name }} · $host"

    companion object {
        const val NAME_PREFIX = "Matchday Control Center on "
    }
}

/** What the search line under the address field shows, decided without Android classes. */
object ControlCenters {
    const val SERVICE_TYPE = "_matchday._tcp"
    /** After this long without an answer the line says that none was found. */
    const val PATIENCE_MS = 6_000L

    /** A port from the TXT record; missing or unusable means the usual one. */
    fun port(txt: Map<String, ByteArray?>, key: String, usual: Int): Int =
        txt[key]?.let { String(it, Charsets.UTF_8).trim().toIntOrNull() }?.takeIf { it in 1..65535 } ?: usual

    fun api(txt: Map<String, ByteArray?>): Int? = txt["api"]?.let { String(it, Charsets.UTF_8).trim().toIntOrNull() }

    fun fromAnnouncement(name: String, hosts: List<String>, httpPort: Int, txt: Map<String, ByteArray?>) = ControlCenter(
        name = name, hosts = hosts, httpPort = httpPort,
        srtPort = port(txt, "srt", StreamTarget.SRT_PORT), api = api(txt),
    )

    sealed interface Advice {
        /** Still looking, nothing found yet. */
        object Searching : Advice
        /** Looked long enough: no Control Center answers on this network. */
        object NoneFound : Advice
        /** The address field is empty and exactly one answered: put it in. */
        data class Fill(val center: ControlCenter) : Advice
        /** The typed address is a Control Center that answers. */
        data class Matches(val center: ControlCenter) : Advice
        /** The typed address is something else (or several answered): offer what was found. */
        data class Offer(val centers: List<ControlCenter>) : Advice
    }

    fun advise(addressText: String, found: List<ControlCenter>, searchedLongEnough: Boolean): Advice {
        if (found.isEmpty()) return if (searchedLongEnough) Advice.NoneFound else Advice.Searching
        val typed = addressText.trim()
        if (typed.isEmpty()) return if (found.size == 1) Advice.Fill(found[0]) else Advice.Offer(found)
        // A pasted srt:// link is turned into the fields by the text watcher; compare its host.
        val target = runCatching { StreamTarget.parseSrt(typed)?.let { it.host to it.port } ?: StreamTarget.address(typed) }.getOrNull()
        val match = target?.let { (host, port) -> found.firstOrNull { it.answersAt(host) && it.srtPort == port } }
        return if (match != null) Advice.Matches(match) else Advice.Offer(found)
    }
}
