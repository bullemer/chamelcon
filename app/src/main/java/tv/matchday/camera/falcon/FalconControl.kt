package tv.matchday.camera.falcon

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
        /** What the Falcon says about itself (firmware, hardware revision, serials); null until it has. */
        val device: FalconProtocol.Version? = null,
        /** Gimbal self-centring state (CUR/CWR); null until the Falcon reports it. */
        val calibration: FalconStatus.Calibration? = null,
        val battery: FalconStatus.Battery? = null,
        val modes: FalconStatus.ModeList? = null,
        val record: FalconStatus.Record? = null,
        val sd: FalconStatus.SdCard? = null,
        val streaming: Boolean = false,
        /** Zoom as the Falcon reports it (10 = 1.0x … 30 = 3.0x); null until it has. */
        val zoom: Int? = null,
        val error: String? = null,
        /** The Falcon's own live stream (no phone in between); null until it has answered. */
        val selfLive: FalconStatus.SelfLive? = null,
        /** The last own-stream start failed (kept until the next start). */
        val selfLiveFailed: Boolean = false,
        /** Heat / cold warnings the Falcon has raised (CGA, retained; see [FalconStatus.Heat]). */
        val heat: Set<FalconStatus.Heat> = emptySet(),
    ) {
        /** null until the Falcon has answered. */
        val sdPresent get() = sd?.present
    }

    @Volatile var state = State(); private set
    @Volatile private var running = false
    @Volatile private var link: FalconLink? = null
    /** Time of a start that asked for the pitch boundary and has not been answered yet (0 = none). */
    @Volatile private var boundaryStartAt = 0L
    private var thread: Thread? = null

    private fun update(f: (State) -> State) { onChange(synchronized(this) { f(state).also { state = it } }) }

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
                l.publish("IBJR", byteArrayOf(1))       // own live stream -> IBJA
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
        // The retained CGA arrives right after subscribing: start from nothing on every link.
        update { it.copy(heat = emptySet()) }
        l.subscribe("CGA") { _, p -> update { it.copy(heat = FalconStatus.afterHeatWarning(it.heat, p)) } }
        l.subscribe("AJR") { _, p -> FalconStatus.parseBattery(p)?.let { b -> update { it.copy(battery = b) } } }
        l.subscribe("AKA") { _, p -> FalconStatus.parseRecordState(p)?.let { r -> update { it.copy(record = FalconStatus.afterStateAnswer(it.record, r)) } } }
        l.subscribe("AMR") { _, p -> FalconStatus.parseRecordEvent(p)?.let(::onRecordEvent) }
        l.subscribe("CSA") { _, p -> FalconStatus.parseSdCard(p)?.let { sd -> update { it.copy(sd = sd) } } }
        l.subscribe("DCA") { _, p -> FalconStatus.parseZoom(p)?.let { z -> update { it.copy(zoom = z) } } }
        for (t in listOf("IBJA", "IBLR")) l.subscribe(t) { _, p ->
            FalconStatus.parseSelfLive(p)?.let { s ->
                update { it.copy(selfLive = s, selfLiveFailed = it.selfLiveFailed || s == FalconStatus.SelfLive.FAILED) }
            }
        }
        l.subscribe("SrtStreamStatus") { _, p -> update { it.copy(streaming = String(p).contains(":1")) } }
        // Gimbal (Hall) calibration state: pushed on CWR, and answered on CUA after a CUR query.
        for (t in listOf("CWR", "CUA")) l.subscribe(t) { _, p -> update { it.copy(calibration = FalconStatus.parseCalibration(p)) } }
        link = l
        val device = l.versionInfo()
        val fw = device?.firmware ?: l.firmwareVersion()
        l.publish("CUR", byteArrayOf(1))   // ask for the current calibration state (arrives on CUA/CWR)
        // No _connect probe here: the Falcon serves one controller at a time and ignores it while
        // busy (pitch setup, a session that has not timed out yet), which looked like a wrong id.
        // Wrong ids are caught when searching and when the stream starts.
        // The record state is asked again: what was shown before the link dropped may be over.
        update { it.copy(connected = true, firmware = fw, device = device, error = null, record = null) }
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

    /** The record settings of the sport mode in use (rotation range …); null without an answer. Blocking. */
    fun recordParams(): FalconStatus.RecordParams? =
        link?.request("ANR", "ANA", byteArrayOf(1), 4000)?.let(FalconStatus::parseRecordParams)

    /**
     * Changes record settings of the current sport mode (rotation range, auto zoom, auto
     * tracking, anti-flicker, recording quality) and returns what the Falcon then reports. The
     * Falcon keeps them per mode and takes them only while it is not recording. Blocking.
     */
    fun changeRecordParams(change: (FalconStatus.RecordParams) -> FalconStatus.RecordParams): FalconStatus.RecordParams? {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        if (state.record?.active == true) throw IllegalStateException("stop the recording on the Falcon first")
        val now = recordParams() ?: throw IllegalStateException("the Falcon did not send its settings")
        l.publish("AOR", change(now).payload())
        Thread.sleep(600)   // AOR has no answer of its own
        return recordParams()
    }

    /** Anti-flicker choices of this Falcon (0 auto, 1 = 50 Hz, 2 = 60 Hz); null without an answer. Blocking. */
    fun flickerChoices(): List<Int>? = link?.request("CRR", "CRA", byteArrayOf(1), 4000)?.let(FalconStatus::parseFlickerList)

    /** Is the white balance locked? null when the Falcon does not answer (older firmware). Blocking. */
    fun whiteBalanceLocked(): Boolean? =
        link?.request("GWBLR", "GWBLA", "{}".toByteArray(), 4000)?.let { FalconStatus.jsonBool(String(it), "enable") }

    /** Locks or frees the white balance; returns the state the Falcon then reports. Blocking. */
    fun lockWhiteBalance(on: Boolean): Boolean? {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        val answer = l.request("WBLR", "WBLA", "{\"enable\":$on}".toByteArray(), 6000) ?: throw IllegalStateException("the Falcon did not answer")
        if (FalconStatus.jsonBool(String(answer), "success") == false) throw IllegalStateException("the Falcon refused")
        return whiteBalanceLocked()
    }

    /** Format of the SD recording ([FalconStatus.CODEC_H264] / [FalconStatus.CODEC_H265]); null without an answer. Blocking. */
    fun recordingCodec(): Int? = link?.request("CMGR", "CMGA", "{}".toByteArray(), 4000)?.let { FalconStatus.jsonInt(String(it), "mode") }

    fun setRecordingCodec(mode: Int): Int? {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        if (state.record?.active == true) throw IllegalStateException("stop the recording on the Falcon first")
        l.request("CMSR", "CMSA", "{\"mode\":$mode}".toByteArray(), 6000) ?: throw IllegalStateException("the Falcon did not answer")
        return recordingCodec()
    }

    /**
     * Has the Falcon format the card in it (exFAT, everything on it is erased) and returns the
     * card as the Falcon then reports it. The Falcon answers when it is done, which takes up to
     * a minute and a half; whether it worked is read from the card state, not from that answer.
     * Blocking.
     */
    fun formatSdCard(): FalconStatus.SdCard? {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        if (state.record?.active == true || state.record?.saving == true) throw IllegalStateException("stop the recording on the Falcon first")
        if (state.sd?.present == false) throw IllegalStateException("there is no SD card in the Falcon")
        val answer = l.request("AGR", "AGA", byteArrayOf(1), 90_000)
        var card: FalconStatus.SdCard? = null
        for (i in 1..10) {   // the Falcon mounts the fresh card a moment after it answers
            card = l.request("CSR", "CSA", byteArrayOf(1), 3000)?.let(FalconStatus::parseSdCard)
            if (card?.ready == true) break
            Thread.sleep(1500)
        }
        card?.let { c -> update { it.copy(sd = c) } }
        if (answer == null && card?.ready != true) throw IllegalStateException("the Falcon did not answer")
        return card
    }

    /** One zoom step in (+1) or out (-1); the new zoom arrives in [State.zoom]. */
    // ---------------------------------------------------------------- aim, highlights, power off, scoreboard
    /** Starts (true) or stops (false) turning the Falcon in [d]; it keeps turning until stopped. */
    fun aim(d: FalconStatus.Aim, moving: Boolean) { link?.publish("AYR", FalconStatus.aimPayload(d, if (moving) 1 else 2)) }

    /** Marks a highlight in the running SD recording; null without an answer. Blocking. */
    fun markHighlight(): FalconStatus.MarkResult? =
        link?.request("APR", "APA", byteArrayOf(1), 4000)?.let(FalconStatus::parseMark)?.also { m ->
            if (m.marked) update { it.copy(record = it.record?.copy(marks = m.count)) }
        }

    /**
     * The Falcon streams to [url] by itself; the phone may leave afterwards. A stream still
     * running (also one to a receiver that is gone) is stopped first, or the start fails. Blocking.
     */
    fun selfLiveStart(url: String, q: FalconStatus.SelfQuality) {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        val payload = FalconStatus.selfLivePayload(url, q)
        update { it.copy(selfLiveFailed = false) }
        if (state.selfLive == FalconStatus.SelfLive.LIVE) { l.publish("IBKR", byteArrayOf(1)); Thread.sleep(1500) }
        l.publish("IBIR", payload)
        l.publish("IBJR", byteArrayOf(1))
    }

    fun selfLiveStop() {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        l.publish("IBKR", byteArrayOf(1))
        l.publish("IBJR", byteArrayOf(1))
    }

    /** Asks the Falcon for its gimbal calibration state again (answer arrives on CUA/CWR). */
    fun askCalibration() { link?.publish("CUR", byteArrayOf(1)) }

    /**
     * Asks the Falcon to re-centre its gimbal (Hall calibration, CVR): the motors sweep to find
     * their mechanical zero, so the camera must be free to move. Not the lens optics. The new
     * state arrives on CUA/CWR.
     */
    fun recenter() {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        l.publish("CVR", byteArrayOf(1))
        l.publish("CUR", byteArrayOf(1))
    }

    /** Switches the Falcon off (it stops a recording first). True when it confirmed. Blocking. */
    fun powerOff(): Boolean = link?.request("CXR", "CXA", byteArrayOf(0), 5000) != null

    /** One JSON request to the scoreboard; the answer text, or an exception. Blocking. */
    fun scoreboard(req: String, json: String): String {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        val rsp = req.removeSuffix("Req") + "Rsp"
        // The answers come NUL-padded.
        return l.request(req, rsp, json.toByteArray(), 5000)?.let { String(it).trim { c -> c <= ' ' } } ?: throw IllegalStateException("the Falcon did not answer")
    }

    fun zoomStep(direction: Int) { link?.publish("DBR", FalconStatus.zoomStep(direction)); link?.publish("DCR", byteArrayOf(1)) }
    /** Jump to 1x, 2x or 3x. */
    fun zoomTo(times: Int) { link?.publish("DBR", FalconStatus.zoomTo(times)); link?.publish("DCR", byteArrayOf(1)) }
    fun askZoom() { link?.publish("DCR", byteArrayOf(1)) }

    /**
     * Recording command; the result arrives as AMR (see [State.record]). A start first asks the
     * Falcon to keep to the pitch boundary. Without a boundary the Falcon refuses that
     * ([FalconStatus.NO_BOUNDARY]); the start is then sent again without it, see [onRecordEvent].
     */
    fun record(cmd: FalconStatus.RecordCmd) {
        val l = link ?: throw IllegalStateException("not connected to the Falcon")
        val start = cmd == FalconStatus.RecordCmd.START
        if (start) update { it.copy(record = it.record?.copy(errorCode = 0)) }
        boundaryStartAt = if (start) System.currentTimeMillis() else 0L
        l.publish("ALR", FalconStatus.recordPayload(cmd, useFieldBoundary = start))
        l.publish("AKR", byteArrayOf(1))
    }

    private fun onRecordEvent(r: FalconStatus.Record) {
        val asked = boundaryStartAt
        if (r.errorCode != 0 || r.active) boundaryStartAt = 0L   // this is the answer to the start
        if (r.errorCode == FalconStatus.NO_BOUNDARY && asked != 0L && System.currentTimeMillis() - asked < BOUNDARY_ANSWER_MS) {
            // Not from this thread: it is the MQTT client's own and must not wait for a publish.
            Thread({
                runCatching { link?.publish("ALR", FalconStatus.recordPayload(FalconStatus.RecordCmd.START, useFieldBoundary = false)) }
                    .onFailure { e -> update { it.copy(record = r, error = e.message ?: e.javaClass.simpleName) } }
            }, "falcon-record-start").start()
            return
        }
        val hot = FalconStatus.heatFromRecordError(r.errorCode)
        update { it.copy(record = r, heat = if (hot != null) it.heat + hot else it.heat) }
    }

    private companion object { const val BOUNDARY_ANSWER_MS = 5000L }
}
