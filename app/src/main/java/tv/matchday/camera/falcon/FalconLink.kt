package tv.matchday.camera.falcon

import org.eclipse.paho.client.mqttv3.IMqttMessageListener
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * MQTT connection to the Falcon's broker. Blocking calls: use from a background thread.
 * [socketFactory] lets the caller pin the connection to the Wi-Fi network (needed while the
 * phone sits on the Falcon hotspot, which has no internet, and Android routes elsewhere).
 */
class FalconLink(host: String, socketFactory: SocketFactory? = null) : AutoCloseable {
    private val client = MqttClient("tcp://$host:${FalconProtocol.MQTT_PORT}",
        "chameleon-" + UUID.randomUUID().toString().take(8), MemoryPersistence())

    init {
        val o = MqttConnectOptions().apply {
            isCleanSession = true
            connectionTimeout = 5
            keepAliveInterval = 15
            // No automatic reconnect: with a clean session Paho would come back without the
            // subscriptions, i.e. connected but deaf. The owners reconnect and subscribe again.
            isAutomaticReconnect = false
            if (socketFactory != null) this.socketFactory = socketFactory
        }
        client.timeToWait = 5000
        client.connect(o)
    }

    val connected get() = client.isConnected

    fun publish(topic: String, payload: ByteArray) = client.publish(topic, payload, 0, false)

    private val router: TopicRouter = TopicRouter(
        sub = { f -> client.subscribe(f, 0, IMqttMessageListener { t, m -> router.deliver(f, t, m.payload) }) },
        unsub = { f -> runCatching { client.unsubscribe(f) } })

    /** The standing handler for [filter]; replaces an earlier one. Requests on the same topic share it. */
    fun subscribe(filter: String, handler: (topic: String, payload: ByteArray) -> Unit) = router.setHandler(filter, handler)

    fun unsubscribe(filter: String) = router.setHandler(filter, null)

    /**
     * Publish [req] and wait for the first message on [resp]; null on timeout.
     * The Falcon's answers carry no request id, so requests waiting on the same answer topic run
     * one after the other; a standing [subscribe] on that topic keeps working throughout.
     */
    fun request(req: String, resp: String, payload: ByteArray, timeoutMs: Long = 3000): ByteArray? =
        router.await(resp, timeoutMs) { publish(req, payload) }

    fun firmwareVersion(): String? = request("AZR", "AZA", byteArrayOf(1))?.let(FalconProtocol::parseVersion)

    /** Firmware, CPU serial and with it the Falcon's id; null when nothing answers. */
    fun versionInfo(timeoutMs: Long = 3000): FalconProtocol.Version? =
        request("AZR", "AZA", byteArrayOf(1), timeoutMs)?.let(FalconProtocol::parseVersionInfo)

    /** Saves a client Wi-Fi on the Falcon; returns the raw answer text (or null on timeout). */
    /** Answer waits for the Falcon's connection attempt (about 10 s; wrong key -> UC01). */
    fun setWifi(ssid: String, password: String): String? =
        request("ULWCR", "ULWCA", FalconProtocol.wifiConfigJson(ssid, password).toByteArray(), 20000)?.let { String(it) }

    fun savedWifi(): String? = request("ULGWIR", "ULGWIA", "{}".toByteArray())?.let { String(it) }

    /** Networks the Falcon sees: ULWSR {} -> ULWSA {"wifi_list":[{"ssid","rssi","password":bool}],"wifi_number"}. */
    fun scanWifi(): List<FalconWifi.Net>? =
        request("ULWSR", "ULWSA", "{}".toByteArray(), 15000)?.let { FalconWifi.parseScan(String(it)) }

    /** Saved networks and the one in use: ULGWIR {} -> ULGWIA {"current_using_wifi":{id,ssid},"wifi_info":[{id,ssid}]}. */
    fun savedWifiList(): FalconWifi.Saved? = savedWifi()?.let(FalconWifi::parseSaved)

    /** Forget saved networks: ULCWR {"clean_all":false,"list":[{"id":…}]} -> ULCWA. */
    fun forgetWifi(ids: List<String>): String? =
        request("ULCWR", "ULCWA", FalconWifi.forgetJson(ids).toByteArray(), 8000)?.let { String(it) }

    override fun close() {
        runCatching { if (client.isConnected) client.disconnect(1000) }
        runCatching { client.close(true) }
    }
}

/**
 * One broker subscription per topic, shared by a standing handler and waiting requests, so a
 * finished request no longer unsubscribes a topic someone else still listens to.
 * [sub]/[unsub] talk to the broker; [deliver] is called with every message for a subscribed filter.
 */
internal class TopicRouter(private val sub: (String) -> Unit, private val unsub: (String) -> Unit) {
    private class Route {
        @Volatile var handler: ((String, ByteArray) -> Unit)? = null
        val waiters = CopyOnWriteArrayList<LinkedBlockingQueue<ByteArray>>()
        val turn = Any()
    }
    private val routes = ConcurrentHashMap<String, Route>()
    private val lock = Any()

    fun deliver(filter: String, topic: String, payload: ByteArray) {
        val r = routes[filter] ?: return
        for (w in r.waiters) w.offer(payload)
        r.handler?.invoke(topic, payload)
    }

    fun setHandler(filter: String, handler: ((String, ByteArray) -> Unit)?) {
        if (handler != null) attach(filter) { it.handler = handler } else detach(filter) { it.handler = null }
    }

    /** Runs [send], then waits for the next message on [filter]; one waiter per topic at a time. */
    fun await(filter: String, timeoutMs: Long, send: () -> Unit): ByteArray? {
        val turn = synchronized(lock) { routes.getOrPut(filter) { Route() } }.turn
        synchronized(turn) {
            val q = LinkedBlockingQueue<ByteArray>()
            attach(filter) { it.waiters.add(q) }
            try {
                send()
                return q.poll(timeoutMs, TimeUnit.MILLISECONDS)
            } finally { detach(filter) { it.waiters.remove(q) } }
        }
    }

    private val Route.subscribed get() = handler != null || waiters.isNotEmpty()

    private fun attach(filter: String, edit: (Route) -> Unit) = synchronized(lock) {
        val r = routes.getOrPut(filter) { Route() }
        val was = r.subscribed
        edit(r)
        if (!was) try { sub(filter) } catch (e: Exception) { r.handler = null; r.waiters.clear(); throw e }
    }

    private fun detach(filter: String, edit: (Route) -> Unit) = synchronized(lock) {
        val r = routes[filter] ?: return@synchronized
        val was = r.subscribed
        edit(r)
        if (was && !r.subscribed) unsub(filter)
    }
}
