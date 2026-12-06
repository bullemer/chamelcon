package tv.matchday.camera.falcon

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
    /** Network to the Falcon when it is not reached over the default route (see [FalconNet.createOn]). */
    private val network: android.net.Network?,
    private val net: FalconNet,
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

    /**
     * Ends the session. Returns at once: closing the sockets unblocks the worker, which tells
     * the Falcon and frees the port and the MQTT client (network calls must not run on the UI thread).
     */
    fun stop() {
        running = false
        val p = peer; val l = listener
        Thread({ runCatching { p?.close() }; runCatching { l?.close() } }, "falcon-session-stop").start()
        keeper?.interrupt(); worker?.interrupt()
    }

    private fun run() {
        var lsock: SrtSocket? = null
        var mq: FalconLink? = null
        try {
            srtLibrary
            // A previous session may still hold the port for a moment: take the next free one
            // (the port is announced to the Falcon in _startPushStream anyway).
            for (port in basePort until basePort + 20) {
                val sock = SrtSocket()
                // The UDP socket is created by bind(): tie it to the Falcon's network there.
                try { sock.setSockFlag(SockOpt.RCVSYN, true); net.createOn(network) { sock.bind("0.0.0.0", port) }; sock.listen(1); lsock = sock; srtPort = port; break }
                catch (e: Exception) { runCatching { sock.close() } }
            }
            val listen = lsock ?: error("no free port for the video ($basePort–${basePort + 19})")
            listener = listen
            if (!running) return
            onStatus("Connecting to Falcon $falconId at $host …")
            val m = FalconLink(host, socketFactory)
            mq = m; link = m
            if (!running) return
            val connack = CountDownLatch(1)
            m.subscribe(FalconProtocol.monitorTopic(controller, falconId, "#")) { t, _ ->
                if (t.endsWith("/_connack")) connack.countDown()
            }
            m.publish(cap("_connect"), FalconProtocol.CONNECT_PAYLOAD)
            if (!connack.await(5, TimeUnit.SECONDS)) {
                if (running) onStatus("The Falcon did not answer — is another app connected to it, or is the Falcon id ($falconId) wrong?")
                return
            }
            keeper = Thread({ keepAlive() }, "falcon-keepalive").apply { start() }
            val buf = ByteArray(2048)
            while (running) {
                m.publish(cap("_startPushStream"), FalconProtocol.pullStreamParams(listOf(localIp), srtPort, levels))
                onStatus("Waiting for the Falcon's video …")
                val accepted = runCatching { listen.accept() }.getOrNull() ?: if (running) { Thread.sleep(1000); continue } else break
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
                if (running) runCatching { m.publish(cap("_stopPushStream"), ByteArray(0)) }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            if (running) onStatus("Falcon error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            // Always: free the Falcon (it serves one controller), the port and the MQTT client.
            running = false
            keeper?.interrupt()
            mq?.let { m ->
                runCatching { m.publish(cap("_stopPushStream"), ByteArray(0)) }
                runCatching { m.publish(cap("_disconnect"), ByteArray(0)) }
                runCatching { m.close() }
            }
            runCatching { peer?.close() }; peer = null
            runCatching { lsock?.close() }; listener = null
            link = null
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

    private companion object {
        /**
         * libsrt is started once per process and stays up: every startUp() needs a matching
         * cleanUp(), and a cleanUp() racing the asynchronous socket close in [stop] could tear the
         * library down under a live socket.
         */
        val srtLibrary by lazy { Srt.startUp() }
    }
}
