package de.xbg.chamelcon.falcon

import android.content.SharedPreferences
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Finds the address of a Falcon with a known id on the networks this phone is on. Blocking. */
class FalconFinder(private val net: FalconNet, private val prefs: SharedPreferences) {

    /** Known addresses first, then every /24 the phone is on (Wi-Fi and its own hotspot). */
    fun find(id: String, onProgress: (String) -> Unit): String? {
        val known = listOfNotNull(prefs.getString("falconHost", null), prefs.getString("falconLanHost", null)).distinct()
        // Known addresses: a firmware answer is enough (the id was checked when they were found);
        // a second _connect could disturb a running preview session.
        for (k in known) {
            if (!net.isLocal(k)) continue  // e.g. the hotspot address while on the router: would only time out
            val p = net.pathTo(k)
            if (p.via != FalconNet.Via.NONE && runCatching { FalconLink(k, p.socketFactory).use { it.firmwareVersion() } }.getOrNull() != null) return k
        }
        for (sn in net.subnets().filter { it.prefixLength >= 16 }) {
            val prefix = sn.localIp.hostAddress!!.substringBeforeLast('.')
            onProgress("Searching for $id in $prefix.x (${sn.path.via.label}) …")
            val pool = Executors.newFixedThreadPool(32)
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
            pool.shutdown(); pool.awaitTermination(30, TimeUnit.SECONDS)
            open.firstOrNull { answers(it, id, sn.path.socketFactory) }?.let {
                prefs.edit().putString("falconLanHost", it).apply(); return it
            }
        }
        return null
    }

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
