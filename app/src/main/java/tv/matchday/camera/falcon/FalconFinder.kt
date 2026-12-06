package tv.matchday.camera.falcon

import android.content.SharedPreferences
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Finds Falcons on the networks this phone is on, without Bluetooth: every host with the MQTT
 * port open is asked for its version (AZR), and a Falcon's answer carries its CPU serial, from
 * which its id follows ([FalconProtocol.idFromCpuSerial]). Blocking: background threads only.
 */
class FalconFinder(private val net: FalconNet, private val prefs: SharedPreferences) {

    /** A Falcon that answered; [id] is null only for a firmware whose answer has no CPU serial. */
    data class Found(val ip: String, val id: String?, val firmware: String, val via: FalconNet.Via) {
        fun label() = "${id ?: "Falcon (id unknown)"} · $ip · firmware $firmware"
    }

    /**
     * The Falcons on the phone's networks. Known addresses are asked first; when one of them is
     * [wanted] (or nothing is wanted and one answers), the search ends there. Otherwise every
     * /24 the phone is on (Wi-Fi, its own hotspot) is searched.
     */
    fun locate(wanted: String?, onProgress: (String) -> Unit): List<Found> {
        val found = LinkedHashMap<String, Found>()
        // Known addresses: a version request only (a second _connect could disturb a running preview).
        val known = listOfNotNull(prefs.getString("falconHost", null), prefs.getString("falconLanHost", null)).distinct()
        for (k in known) {
            if (!net.isLocal(k)) continue  // e.g. the hotspot address while on the router: would only time out
            val p = net.pathTo(k)
            if (p.via == FalconNet.Via.NONE) continue
            ask(k, p.socketFactory, p.via, wanted)?.let { found[k] = it }
        }
        found.values.firstOrNull { wanted == null || it.id.equals(wanted, ignoreCase = true) }?.let { return listOf(it) }

        for (sn in net.subnets().filter { it.prefixLength >= 16 }) {
            val prefix = sn.localIp.hostAddress!!.substringBeforeLast('.')
            onProgress("Searching the network $prefix.x (${sn.path.via.label}) …")
            val open = openHosts(prefix, sn)
            if (open.isEmpty()) continue
            onProgress("Asking ${open.size} device${if (open.size == 1) "" else "s"} in $prefix.x which Falcon ${if (open.size == 1) "it is" else "they are"} …")
            val pool = Executors.newFixedThreadPool(open.size.coerceAtMost(16))
            val answers = open.map { ip -> pool.submit<Found?> { ask(ip, sn.path.socketFactory, sn.path.via, wanted) } }
            pool.shutdown()
            answers.mapNotNull { runCatching { it.get(15, TimeUnit.SECONDS) }.getOrNull() }.forEach { found.putIfAbsent(it.ip, it) }
            pool.shutdownNow()  // a device that never answered does not keep its thread
        }
        found.values.firstOrNull { it.id != null && it.id.equals(wanted, ignoreCase = true) }?.let { prefs.edit().putString("falconLanHost", it.ip).apply() }
        return found.values.toList()
    }

    /** Hosts in [prefix].1-254 with the MQTT port open. */
    private fun openHosts(prefix: String, sn: FalconNet.Subnet): List<String> {
        // 128 at a time: an address with nothing behind it costs the full timeout, so the /24
        // takes two rounds (about 2-3 s) instead of eight.
        val pool = Executors.newFixedThreadPool(128)
        val open = java.util.Collections.synchronizedList(ArrayList<String>())
        for (i in 1..254) pool.execute {
            val ip = "$prefix.$i"
            if (ip == sn.localIp.hostAddress) return@execute
            runCatching {
                // Network.socketFactory has no unconnected createSocket(); bind a plain socket instead.
                // A Falcon in Wi-Fi power save can take > 150 ms to answer, hence the long timeout.
                java.net.Socket().use { s -> sn.path.network?.bindSocket(s); s.connect(InetSocketAddress(ip, FalconProtocol.MQTT_PORT), 1500) }
                open.add(ip)
            }
        }
        pool.shutdown(); if (!pool.awaitTermination(30, TimeUnit.SECONDS)) pool.shutdownNow()
        return open.sorted()
    }

    /**
     * The Falcon at [ip], or null when it is not one (another MQTT broker does not answer AZR).
     * An answer without CPU serial is matched against [wanted] with the _connect handshake.
     */
    private fun ask(ip: String, f: SocketFactory?, via: FalconNet.Via, wanted: String?): Found? = runCatching {
        val v = FalconLink(ip, f).use { it.versionInfo() } ?: return null
        val id = v.id ?: wanted?.takeIf { answers(ip, it, f) }
        Found(ip, id, v.firmware, via)
    }.getOrNull()

    /** True when the MQTT broker at [ip] is the Falcon [id] (it answers _connect only with its own id). */
    private fun answers(ip: String, id: String, f: SocketFactory?) = runCatching {
        FalconLink(ip, f).use { l ->
            val cid = UUID.randomUUID().toString().replace("-", "")
            val got = CountDownLatch(1)
            l.subscribe(FalconProtocol.monitorTopic(cid, id, "_connack")) { _, _ -> got.countDown() }
            l.publish(FalconProtocol.captureTopic(id, cid, "_connect"), FalconProtocol.CONNECT_PAYLOAD)
            val ok = got.await(3, TimeUnit.SECONDS)
            runCatching { l.publish(FalconProtocol.captureTopic(id, cid, "_disconnect"), ByteArray(0)) }
            ok
        }
    }.getOrDefault(false)
}
