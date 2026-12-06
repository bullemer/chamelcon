package tv.matchday.camera

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address

/**
 * Looks for Matchday Control Centers on the network the phone is on (Bonjour via Android's
 * NsdManager). [onChange] gets the current list on the main thread whenever it changes.
 * The laptop announces itself on every interface it has; only an IPv4 address the phone can
 * reach is kept. Known services are resolved again regularly: the laptop can get a new address.
 */
class ControlCenterFinder(ctx: Context, private val onChange: (List<ControlCenter>) -> Unit) {
    private val nsd = ctx.applicationContext.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private var run = 0
    // All below only on the main thread.
    private val services = LinkedHashMap<String, NsdServiceInfo>()   // by service name, as announced
    private val found = LinkedHashMap<String, ControlCenter>()        // by service name, resolved
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    val current: List<ControlCenter> get() = found.values.toList()

    fun start() {
        stop()
        val token = ++run
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                Log.w(TAG, "search failed to start ($code)")
                main.post { if (token == run) { listener = null; main.postDelayed({ if (token == run) start() }, RETRY_MS) } }
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { if (token == run) { services[info.serviceName] = info; queue(info, token) } }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    if (token != run) return@post
                    services.remove(info.serviceName)
                    if (found.remove(info.serviceName) != null) publish()
                }
            }
        }
        try {
            nsd.discoverServices(ControlCenters.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        } catch (e: RuntimeException) {
            Log.w(TAG, "search not possible", e)
        }
        main.postDelayed(object : Runnable {
            override fun run() {
                if (token != run) return
                services.values.forEach { queue(it, token) }
                main.postDelayed(this, REFRESH_MS)
            }
        }, REFRESH_MS)
    }

    fun stop() {
        run++
        main.removeCallbacksAndMessages(null)
        listener?.let { l -> runCatching { nsd.stopServiceDiscovery(l) } }
        listener = null
        services.clear(); waiting.clear(); resolving = false
        if (found.isNotEmpty()) { found.clear(); publish() }
    }

    private fun queue(info: NsdServiceInfo, token: Int) {
        if (waiting.none { it.serviceName == info.serviceName }) waiting.addLast(info)
        resolveNext(token)
    }

    // Before Android 14 NsdManager resolves one service at a time.
    @Suppress("DEPRECATION")
    private fun resolveNext(token: Int) {
        if (resolving || token != run) return
        val info = waiting.removeFirstOrNull() ?: return
        resolving = true
        val l = object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                main.post {
                    if (token != run) return@post
                    resolving = false
                    if (code == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        waiting.addLast(info)
                        main.postDelayed({ resolveNext(token) }, BUSY_MS)
                    } else resolveNext(token)
                }
            }
            override fun onServiceResolved(i: NsdServiceInfo) {
                main.post {
                    if (token != run) return@post
                    resolving = false
                    if (services.containsKey(i.serviceName)) {
                        val before = found[i.serviceName]
                        // Before Android 14 one answer holds one address: keep the ones seen before too.
                        val center = toControlCenter(i, before?.hosts.orEmpty())
                        if (center == null) { if (found.remove(i.serviceName) != null) publish() }
                        else if (center != before) { found[i.serviceName] = center; publish() }
                    }
                    resolveNext(token)
                }
            }
        }
        try {
            nsd.resolveService(info, l)
        } catch (e: RuntimeException) {
            resolving = false
            Log.w(TAG, "resolve not possible", e)
        }
    }

    private fun publish() = onChange(current)

    companion object {
        private const val TAG = "ControlCenterFinder"
        private const val REFRESH_MS = 20_000L
        private const val RETRY_MS = 10_000L
        private const val BUSY_MS = 1_000L
        private const val MAX_ADDRESSES = 4

        @Suppress("DEPRECATION")
        internal fun toControlCenter(i: NsdServiceInfo, seenBefore: List<String> = emptyList()): ControlCenter? {
            val addresses = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
            val v4 = addresses.filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }.mapNotNull { it.hostAddress }
            if (v4.isEmpty()) return null
            val hosts = (seenBefore.filter { it in v4 || Build.VERSION.SDK_INT < 34 } + v4).distinct().take(MAX_ADDRESSES)
            return ControlCenters.fromAnnouncement(i.serviceName, hosts, i.port, i.attributes)
        }
    }
}
