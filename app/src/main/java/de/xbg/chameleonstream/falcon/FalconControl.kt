package de.xbg.chameleonstream.falcon

import javax.net.SocketFactory

/**
 * Persistent control connection to one Falcon: keeps an MQTT link open, polls the status and
 * listens to the Falcon's own notifications. All callbacks come from background threads.
 */
class FalconControl(
    private val host: String,
    private val socketFactory: SocketFactory?,
    private val onChange: (State) -> Unit,
) {
    data class State(
        val connected: Boolean = false,
        val firmware: String? = null,
        val battery: FalconStatus.Battery? = null,
        val modes: FalconStatus.ModeList? = null,
        val record: FalconStatus.Record? = null,
        val sdPresent: Boolean? = null,
        val streaming: Boolean = false,
        val error: String? = null,
    )

    @Volatile var state = State(); private set
    @Volatile private var running = false
    @Volatile private var link: FalconLink? = null
    private var thread: Thread? = null

    private fun update(f: (State) -> State) { synchronized(this) { state = f(state) }; onChange(state) }

    fun start() {
        running = true
        thread = Thread({ loop() }, "falcon-control").apply { isDaemon = true; start() }
    }

    /** Returns at once; the MQTT disconnect runs off the UI thread. */
    fun stop() {
        running = false
        thread?.interrupt()
        val l = link; link = null
        if (l != null) Thread({ runCatching { l.close() } }, "falcon-control-stop").start()
    }

    private fun loop() {
        try { poll() } finally {
            // stop() during a connect: the new link arrives after stop() cleared the old one
            link?.let { l -> runCatching { l.close() } }; link = null
        }
    }

    private fun poll() {
        var n = 0
        while (running) {
            try {
                // A dropped link is closed and replaced (fresh subscriptions), not left behind.
                val l = link?.takeIf { it.connected } ?: run { link?.let { old -> runCatching { old.close() } }; link = null; connect() }
                if (!running) break
                if (n % 6 == 0) refreshSlow(l)          // every ~30 s
                l.publish("CTR", byteArrayOf(1))        // battery (answer arrives as AJR)
                l.publish("AKR", byteArrayOf(1))        // record state -> AKA
                l.publish("CSR", byteArrayOf(1))        // SD card -> CSA
                n++
                Thread.sleep(5000)
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                runCatching { link?.close() }; link = null
                update { it.copy(connected = false, error = e.message ?: e.javaClass.simpleName) }
                try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun connect(): FalconLink {
        val l = FalconLink(host, socketFactory)
        l.subscribe("AJR") { _, p -> FalconStatus.parseBattery(p)?.let { b -> update { it.copy(battery = b) } } }
        l.subscribe("AKA") { _, p -> FalconStatus.parseRecord(p)?.let { r -> update { it.copy(record = r) } } }
        l.subscribe("AMR") { _, p -> FalconStatus.parseRecord(p)?.let { r -> update { it.copy(record = r) } } }
        l.subscribe("CSA") { _, p -> update { it.copy(sdPresent = FalconStatus.sdPresent(p)) } }
        l.subscribe("SrtStreamStatus") { _, p -> update { it.copy(streaming = String(p).contains(":1")) } }
        link = l
        val fw = l.firmwareVersion()
        // No _connect probe here: the Falcon serves one controller at a time and ignores it while
        // busy (pitch setup, a session that has not timed out yet), which looked like a wrong id.
        // Wrong ids are caught when searching and when the stream starts.
        update { it.copy(connected = true, firmware = fw, error = null) }
        return l
    }

    private fun refreshSlow(l: FalconLink) {
        l.request("BPR", "BPA", byteArrayOf(3))?.let(FalconStatus::parseModeList)?.let { m -> update { it.copy(modes = m) } }
    }

    /** Switch sport mode; true when the Falcon accepted it. Blocking. */
    fun setMode(mode: Int): Boolean {
        val l = link ?: return false
        val ok = l.request("AVR", "AVA", FalconStatus.setModePayload(mode), 5000)?.firstOrNull()?.toInt() == 1
        if (ok) refreshSlow(l)
        return ok
    }

    /** Recording command; the result arrives as AMR (see [State.record]). */
    fun record(cmd: FalconStatus.RecordCmd) {
        link?.publish("ALR", FalconStatus.recordPayload(cmd))
        link?.publish("AKR", byteArrayOf(1))
    }
}
