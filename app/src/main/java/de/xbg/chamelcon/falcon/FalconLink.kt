package de.xbg.chamelcon.falcon

import org.eclipse.paho.client.mqttv3.IMqttMessageListener
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID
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

    fun subscribe(filter: String, handler: (topic: String, payload: ByteArray) -> Unit) =
        client.subscribe(filter, 0, IMqttMessageListener { t, m -> handler(t, m.payload) })

    fun unsubscribe(filter: String) = runCatching { client.unsubscribe(filter) }

    /** Publish [req] and wait for the first message on [resp]; null on timeout. */
    fun request(req: String, resp: String, payload: ByteArray, timeoutMs: Long = 3000): ByteArray? {
        val q = LinkedBlockingQueue<ByteArray>()
        subscribe(resp) { _, p -> q.offer(p) }
        try {
            publish(req, payload)
            return q.poll(timeoutMs, TimeUnit.MILLISECONDS)
        } finally { unsubscribe(resp) }
    }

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
