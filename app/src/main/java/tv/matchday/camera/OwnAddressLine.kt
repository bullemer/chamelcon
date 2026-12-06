package tv.matchday.camera

import android.content.Context
import android.widget.TextView

/** "This phone: 192.168.1.x (Wi-Fi)": the phone's own address(es), so it can be found in the router or on the dashboard. */
internal class OwnAddressLine(private val a: MainActivity, private val ownIp: TextView) {
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    fun start() {
        val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        fun show() {
            val net = cm.activeNetwork
            val lp = net?.let { cm.getLinkProperties(it) }
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            val kind = when {
                caps == null -> ""
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> " (Wi-Fi)"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> " (cable)"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> " (mobile data)"
                else -> ""
            }
            val ips = lp?.linkAddresses?.map { it.address }?.filterIsInstance<java.net.Inet4Address>()?.map { it.hostAddress }
            ownIp.text = if (ips.isNullOrEmpty()) "This phone: no network" else "This phone: ${ips.joinToString()}$kind"
        }
        show()
        netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) { a.runOnUiThread { show() } }
            override fun onLost(network: android.net.Network) { a.runOnUiThread { show() } }
            override fun onAvailable(network: android.net.Network) { a.runOnUiThread { show() } }
        }.also { cm.registerDefaultNetworkCallback(it) }
    }

    fun stop() {
        netCallback?.let { (a.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(it) }
    }
}
