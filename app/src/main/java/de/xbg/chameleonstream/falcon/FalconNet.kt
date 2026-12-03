package de.xbg.chameleonstream.falcon

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.net.SocketFactory

/**
 * How this phone reaches the Falcon:
 *   FALCON_HOTSPOT  phone joined the Falcon's own Wi-Fi (Xbt-F-…, Falcon = 192.168.5.1)
 *   WIFI            phone and Falcon on the same Wi-Fi (router at the pitch, home network)
 *   PHONE_HOTSPOT   the Falcon joined this phone's hotspot (no Wi-Fi network object on Android:
 *                   plain sockets, the kernel routes the tethering subnet)
 */
class FalconNet(private val ctx: Context) {
    enum class Via(val label: String) { FALCON_HOTSPOT("Falcon hotspot"), WIFI("Wi-Fi"), PHONE_HOTSPOT("this phone's hotspot"), NONE("no network") }

    /** [localIp] = this phone's address facing the Falcon (announced as SRT target). */
    data class Path(val via: Via, val ssid: String?, val localIp: String?, val network: Network?) {
        val socketFactory: SocketFactory? get() = network?.socketFactory
        val text get() = when (via) {
            Via.FALCON_HOTSPOT -> "via the Falcon hotspot${ssid?.let { " ($it)" } ?: ""}"
            Via.WIFI -> "via Wi-Fi${ssid?.let { " \"$it\"" } ?: ""}"
            Via.PHONE_HOTSPOT -> "via this phone's hotspot"
            Via.NONE -> "no network to the Falcon"
        }
    }

    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    fun wifiNetwork(): Network? = cm.allNetworks.firstOrNull {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /** SSID of the joined Wi-Fi (needs location permission; null if unknown). */
    @SuppressLint("MissingPermission")
    fun ssid(): String? = runCatching {
        @Suppress("DEPRECATION")
        (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo?.ssid
    }.getOrNull()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

    /** Subnets this phone can scan for a Falcon: the joined Wi-Fi and its own hotspot. */
    data class Subnet(val localIp: Inet4Address, val prefixLength: Int, val path: Path)

    fun subnets(): List<Subnet> {
        val out = ArrayList<Subnet>()
        val wifi = wifiNetwork()
        val ssid = ssid()
        val wifiIfName = wifi?.let { cm.getLinkProperties(it)?.interfaceName }
        wifi?.let { cm.getLinkProperties(it) }?.linkAddresses?.forEach { la ->
            val a = la.address as? Inet4Address ?: return@forEach
            val via = if (FalconProtocol.idFromSsid(ssid) != null) Via.FALCON_HOTSPOT else Via.WIFI
            out.add(Subnet(a, la.prefixLength, Path(via, ssid, a.hostAddress, wifi)))
        }
        // Tethering (phone hotspot) interfaces are not Networks; find them by name/address.
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback && it.name != wifiIfName && !it.name.startsWith("rmnet") && !it.name.startsWith("dummy") }
                .filter { n -> listOf("ap", "swlan", "wlan", "softap").any { n.name.startsWith(it) } }
                .forEach { n ->
                    n.interfaceAddresses.forEach { ia ->
                        val a = ia.address as? Inet4Address ?: return@forEach
                        out.add(Subnet(a, ia.networkPrefixLength.toInt(), Path(Via.PHONE_HOTSPOT, null, a.hostAddress, null)))
                    }
                }
        }
        return out
    }

    /** True when [host] is an address on one of this phone's own subnets (Wi-Fi or its hotspot). */
    fun isLocal(host: String): Boolean {
        val target = runCatching { InetAddress.getByName(host) as? Inet4Address }.getOrNull() ?: return false
        return subnets().any { inSubnet(target, it.localIp, it.prefixLength) }
    }

    /** Classifies the path to [host]; NONE when no local subnet contains it. */
    fun pathTo(host: String): Path {
        val target = runCatching { InetAddress.getByName(host) as? Inet4Address }.getOrNull()
        val nets = subnets()
        if (target != null) nets.firstOrNull { inSubnet(target, it.localIp, it.prefixLength) }?.let { return it.path }
        // Not on a local subnet (routed address): try over Wi-Fi if there is one.
        return nets.firstOrNull { it.path.via != Via.PHONE_HOTSPOT }?.path ?: Path(Via.NONE, null, null, null)
    }

    companion object {
        fun inSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
            val x = a.address; val y = b.address
            var bits = prefix.coerceIn(0, 32)
            for (i in 0 until 4) {
                val m = when { bits >= 8 -> 0xFF; bits <= 0 -> 0; else -> (0xFF shl (8 - bits)) and 0xFF }
                if ((x[i].toInt() and m) != (y[i].toInt() and m)) return false
                bits -= 8
            }
            return true
        }
    }
}
