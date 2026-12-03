package de.xbg.chamelcon.falcon

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Joins the Falcon's own hotspot from inside the app (Android 10+), like the XbotGo app does:
 * a Wi-Fi network request with the SSID and the computed password ([FalconProtocol.hotspotPassword]).
 * Android asks the user once to confirm. The connection belongs to this app and lasts until
 * [leave]; other apps and the system default route keep using mobile data or the normal Wi-Fi,
 * so sockets to the Falcon must be bound to [network] (see [FalconNet]).
 *
 * Process-wide, so the connection survives the screen being recreated.
 */
object FalconHotspot {
    /** The joined Falcon hotspot, or null. */
    @Volatile var network: Network? = null; private set
    /** SSID (= Falcon id) of the hotspot requested or joined. */
    @Volatile var ssid: String? = null; private set
    /** Called on the main thread when the hotspot connects or drops. */
    var onChange: (() -> Unit)? = null

    val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    /** A join was requested and not ended: joining, joined, or lost and waiting to come back. */
    val active get() = callback != null
    val joining get() = callback != null && network == null

    private var callback: ConnectivityManager.NetworkCallback? = null
    private val main = Handler(Looper.getMainLooper())

    /**
     * Asks Android to join hotspot [id]. [done] runs on the main thread once: null when
     * connected, otherwise what went wrong. Main thread only.
     */
    fun join(ctx: Context, id: String, done: (String?) -> Unit) {
        if (!supported) { done("Needs Android 10 or newer. Join \"$id\" in the Wi-Fi settings with the password shown."); return }
        val want = FalconProtocol.canonicalId(id)
        if (!FalconProtocol.isFalconId(want)) { done("No Falcon id: tap Connect first (finds it over Bluetooth) or enter it"); return }
        if (ssid == want && network != null) { done(null); return }
        leave(ctx)
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(want).setWpa2Passphrase(FalconProtocol.hotspotPassword(want)).build())
            .build()
        var answered = false
        fun answer(r: String?) { if (!answered) { answered = true; done(r) } }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                main.post { if (callback === this) { network = n; answer(null); onChange?.invoke() } }
            }
            override fun onLost(n: Network) {
                main.post { if (callback === this && network == n) { network = null; onChange?.invoke() } }
            }
            override fun onUnavailable() {
                main.post {
                    if (callback !== this) return@post
                    callback = null; ssid = null
                    answer("Could not join \"$want\": not in range, or the request was cancelled")
                    onChange?.invoke()
                }
            }
        }
        callback = cb; ssid = want
        try {
            // The timeout covers Android's confirmation dialog and the Wi-Fi scan.
            cm.requestNetwork(request, cb, main, 60_000)
        } catch (e: Exception) {  // SecurityException, too many requests …
            callback = null; ssid = null
            answer("Could not join \"$want\": ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Drops the app's connection to the Falcon hotspot (Android may reconnect the normal Wi-Fi). */
    fun leave(ctx: Context) {
        val cb = callback ?: return
        callback = null; network = null; ssid = null
        runCatching { ctx.applicationContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        onChange?.invoke()
    }
}
