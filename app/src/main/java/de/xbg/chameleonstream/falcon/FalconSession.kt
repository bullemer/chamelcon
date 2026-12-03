package de.xbg.chameleonstream.falcon

import io.github.thibaultbee.srtdroid.core.Srt
import io.github.thibaultbee.srtdroid.core.enums.SockOpt
import io.github.thibaultbee.srtdroid.core.models.SrtSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Pulls the Falcon's live stream: SRT listener on [srtPort], MQTT signalling, RTP into [depay].
 * Runs its own threads; [stop] ends everything. Reconnects by itself when the stream stalls.
 */
class FalconSession(
    private val host: String,
    private val falconId: String,
    private val levels: List<FalconProtocol.Level>,
    private val localIp: String,
    private val basePort: Int,
    private val socketFactory: SocketFactory?,
    sink: FalconDepay.Sink,
    private val onStatus: (String) -> Unit,
) {
    val depay = FalconDepay(sink)
    private val controller = UUID.randomUUID().toString().replace("-", "")
    @Volatile private var running = false
    @Volatile var srtPort = basePort; private set
    /** False once the session gave up (Falcon not answering) or was stopped. */
    val alive get() = running
    @Volatile private var link: FalconLink? = null
    @Volatile private var listener: SrtSocket? = null
    @Volatile private var peer: SrtSocket? = null
    private var worker: Thread? = null
    private var keeper: Thread? = null

    private fun cap(name: String) = FalconProtocol.captureTopic(falconId, controller, name)

    fun start() {
        running = true
        worker = Thread({ run() }, "falcon-session").apply { start() }
    }

    fun stop() {
        running = false
        link?.let { l ->
            runCatching { l.publish(cap("_stopPushStream"), ByteArray(0)) }
            runCatching { l.publish(cap("_disconnect"), ByteArray(0)) }
        }
        runCatching { peer?.close() }
        runCatching { listener?.close() }
        keeper?.interrupt(); worker?.interrupt()
        runCatching { link?.close() }
        link = null
    }

    private fun run() {
        try {
            Srt.startUp()
            // A previous session may still hold the port for a moment: take the next free one
            // (the port is announced to the Falcon in _startPushStream anyway).
            var l: SrtSocket? = null
            for (port in basePort until basePort + 20) {
                val sock = SrtSocket()
                try { sock.setSockFlag(SockOpt.RCVSYN, true); sock.bind("0.0.0.0", port); sock.listen(1); l = sock; srtPort = port; break }
                catch (e: Exception) { runCatching { sock.close() } }
            }
            val lsock = l ?: error("no free port for the video ($basePort–${basePort + 19})")
            listener = lsock
            onStatus("Connecting to Falcon $falconId at $host …")
            val mq = FalconLink(host, socketFactory)
            link = mq
            val connack = CountDownLatch(1)
            mq.subscribe(FalconProtocol.monitorTopic(controller, falconId, "#")) { t, _ ->
                if (t.endsWith("/_connack")) connack.countDown()
            }
            mq.publish(cap("_connect"), FalconProtocol.CONNECT_PAYLOAD)
            if (!connack.await(5, TimeUnit.SECONDS)) {
                onStatus("Falcon did not answer — check the Falcon id ($falconId) and address")
                running = false
                return
            }
            keeper = Thread({ keepAlive() }, "falcon-keepalive").apply { start() }
            val buf = ByteArray(2048)
            while (running) {
                mq.publish(cap("_startPushStream"), FalconProtocol.pullStreamParams(listOf(localIp), srtPort, levels))
                onStatus("Waiting for the Falcon's video …")
                val accepted = runCatching { lsock.accept() }.getOrNull() ?: if (running) { Thread.sleep(1000); continue } else break
                val p = accepted.first
                peer = p
                runCatching { p.setSockFlag(SockOpt.RCVTIMEO, 3000) }
                onStatus("Receiving video from the Falcon")
                try {
                    while (running) {
                        val n = p.recv(buf, 0, buf.size)
                        if (n <= 0) break
                        depay.push(buf, n)
                    }
                } catch (e: Exception) {
                    if (running) onStatus("Falcon stream interrupted (${e.message}), restarting …")
                } finally {
                    depay.flush()
                    runCatching { p.close() }
                    peer = null
                }
                if (running) runCatching { mq.publish(cap("_stopPushStream"), ByteArray(0)) }
            }
        } catch (e: Exception) {
            if (running) onStatus("Falcon error: ${e.message ?: e.javaClass.simpleName}")
            running = false
        }
    }

    private fun keepAlive() {
        var n = 0
        try {
            while (running) {
                link?.let { l ->
                    runCatching { l.publish(cap("_keepPushStream"), ByteArray(0)) }
                    if (n % 2 == 0) runCatching { l.publish(cap("_ping"), ByteArray(0)) }
                }
                n++
                Thread.sleep(2000)
            }
        } catch (_: InterruptedException) {}
    }
}
