package de.xbg.chamelcon.falcon

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Spinner
import android.widget.TextView
import de.xbg.chamelcon.StreamService

/**
 * Live tab: preview of the Falcon's picture, sport mode, SD-card recording and live sending.
 *
 * One pull session ([FalconSession]) feeds both the preview and the relay through [FalconFanout].
 * It runs only while the preview is on screen or the stream is being sent.
 */
class FalconLiveTab(host: FalconHost) : FalconTab(host) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var modeSpinner: Spinner
    private var modeIds: List<Int> = emptyList()
    private var shownModes: List<Int>? = null
    private lateinit var recBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var stopRecBtn: Button
    private lateinit var recLine: TextView
    private lateinit var sendSummary: TextView
    private lateinit var quality: Spinner
    private lateinit var startBtn: Button
    private lateinit var cloudCheck: android.widget.CheckBox
    private lateinit var cloudLine: TextView
    private var cloud: de.xbg.chamelcon.cloud.CloudRecording? = null
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var previewView: SurfaceView
    private lateinit var previewMsg: TextView
    private lateinit var previewBtn: Button

    private var shown = false
    private var previewSurfaceReady = false
    private val previewOn get() = prefs.getBoolean("falconPreview", true)
    private val fanout = FalconFanout()
    private var session: FalconSession? = null
    private var relay: FalconRelay? = null
    /** "Record only": cloud recording without a live destination. */
    private var recordOnly = false
    /** Destination while sending: its platform may limit the bitrate (see [levels]). */
    private var liveTarget: String? = null
    private var sessionLevels: List<FalconProtocol.Level>? = null
    private var boundProcess = false
    private var lastBytes = 0L; private var lastFrames = 0L
    private var appliedQuality = -1
    override val view: View

    /** The stream is being sent to broadcast-control / RTMP, or recorded for the cloud only. */
    val sending get() = relay != null || recordOnly
    /** The Falcon's stream is being pulled (for the preview and/or sending). */
    val pulling get() = session != null

    init {
        view = ui.split(previewColumn(), controls(), 1.25f)
        quality.setSelection(prefs.getInt("falconQuality", 0).coerceIn(0, FalconProtocol.qualities.size - 1))
    }

    private fun previewColumn() = ui.column().apply {
        val box = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        previewView = SurfaceView(context)
        box.addView(previewView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        previewMsg = TextView(context).apply { setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; textSize = 14f }
        box.addView(previewMsg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(object : FrameLayout(context) {
            // keeps the preview at 16:9 of the column width
            override fun onMeasure(w: Int, h: Int) {
                val width = MeasureSpec.getSize(w)
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
            }
        }.apply { addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) })
        previewBtn = ui.button("") { togglePreview() }
        addView(previewBtn)
        previewView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { if (shown) { previewSurfaceReady = true; attachPreview() } }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { previewSurfaceReady = false; detachPreview() }
        })
    }

    private fun controls() = ui.column().apply {
        addView(ui.label("Sport mode", bold = true).apply { setPadding(0, 0, 0, ui.dp(2)) })
        modeSpinner = ui.spinner(listOf("(connect first)"))
        addView(ui.row(modeSpinner, ui.button("Apply") { applyMode() }))

        addView(ui.label("Recording on the Falcon's SD card", bold = true))
        recBtn = ui.button("● Record") { record(FalconStatus.RecordCmd.START) }
        pauseBtn = ui.button("Pause") {
            val paused = host.control?.state?.record?.state == FalconStatus.RecState.PAUSED
            record(if (paused) FalconStatus.RecordCmd.RESUME else FalconStatus.RecordCmd.PAUSE)
        }
        stopRecBtn = ui.button("■ Stop") { record(FalconStatus.RecordCmd.STOP) }
        addView(ui.row(recBtn, pauseBtn, stopRecBtn))
        recLine = ui.note("")
        addView(recLine)

        addView(ui.label("Send live", bold = true))
        sendSummary = ui.note("")
        addView(sendSummary)
        addView(ui.note("Resolution and bitrate of the outgoing stream (the Falcon encodes it, the phone forwards it unchanged; lower it if the Wi-Fi or upload is weak):"))
        quality = ui.spinner(FalconProtocol.qualities.map { it.first().label })
        quality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = applyQuality()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        addView(quality)
        cloudCheck = android.widget.CheckBox(context).apply {
            text = "Also record to the cloud"; setTextColor(Color.WHITE)
            // Taps only: a checked-change listener would also fire when renderCloud() sets the box.
            setOnClickListener {
                val c = de.xbg.chamelcon.cloud.CloudConfig.setEnabled(host.activity, isChecked)
                if (isChecked && !c.ready) de.xbg.chamelcon.cloud.CloudActivity.open(host.activity)
                renderCloud()
            }
        }
        addView(ui.row(cloudCheck, ui.button("Cloud …") { de.xbg.chamelcon.cloud.CloudActivity.open(host.activity) }))
        cloudLine = ui.note("")
        addView(cloudLine)
        startBtn = ui.button("Start sending") { if (sending) stop("Stopped") else start() }
        addView(startBtn)
        status = TextView(context).apply { setTextColor(Color.parseColor("#80CBC4")); textSize = 14f; setPadding(0, ui.dp(4), 0, 0) }
        stats = TextView(context).apply { setTextColor(Color.LTGRAY); textSize = 13f }
        addView(status); addView(stats)
    }

    fun setStatus(t: String) = host.post { status.text = t }

    private fun renderCloud() {
        val c = de.xbg.chamelcon.cloud.CloudConfig.load(host.activity)
        if (cloudCheck.isChecked != c.enabled) cloudCheck.isChecked = c.enabled
        val uploads = de.xbg.chamelcon.cloud.CloudUploads.statusLine(host.activity)
        cloudLine.text = de.xbg.chamelcon.cloud.CloudActivity.summary(host.activity) + (uploads?.let { "\n$it" } ?: "")
        cloudLine.setTextColor(Color.parseColor(if (uploads?.startsWith("⚠") == true) "#FFB74D" else "#9E9E9E"))
    }

    /** Keeps the upload line current while the tab is shown. */
    private val cloudTick = object : Runnable {
        override fun run() { renderCloud(); handler.postDelayed(this, 3000) }
    }
    private val chosenLevels get() = FalconProtocol.qualities[quality.selectedItemPosition.coerceAtLeast(0)]

    /**
     * The ladder asked of the Falcon: the chosen one, without the steps above what the live
     * platform takes (Twitch, Facebook: 6 Mbit/s). If nothing of it fits, the best ladder that does.
     */
    private val levels: List<FalconProtocol.Level> get() {
        val cap = liveTarget?.let(de.xbg.chamelcon.Destination::platformOf)?.maxBitrate ?: 0
        if (cap <= 0) return chosenLevels
        return chosenLevels.filter { it.bitrate <= cap }.ifEmpty {
            FalconProtocol.qualities.firstOrNull { it.first().bitrate <= cap } ?: chosenLevels
        }
    }

    // ---------------------------------------------------------------- tab lifecycle
    override fun onShown() {
        shown = true
        sendSummary.text = host.outputSummary()  // destination may have been edited under Setup
        handler.removeCallbacks(cloudTick); handler.post(cloudTick)
        if (previewView.holder.surface?.isValid == true) { previewSurfaceReady = true; attachPreview() }
    }

    /** The preview belongs to this tab: it stops when the tab is left. */
    override fun onHidden() { shown = false; previewSurfaceReady = false; handler.removeCallbacks(cloudTick); detachPreview() }

    /** The screen went to the background: without live sending nothing needs to run. */
    fun onScreenStopped() { if (!sending) { session?.stop(); session = null } }

    /** The screen is closed. */
    fun shutdown() {
        if (sending) stop("Stopped")
        fanout.preview?.release(); fanout.preview = null
        session?.stop(); session = null
        handler.removeCallbacks(tick); handler.removeCallbacks(cloudTick)
    }

    override fun render() {
        val s = host.control?.state
        val connected = host.connected
        val modes = s?.modes
        if (modes != null && modes.supported != shownModes) {
            shownModes = modes.supported
            modeIds = modes.supported
            modeSpinner.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, modeIds.map(FalconStatus::modeLabel))
            modeSpinner.tag = null
        }
        if (modes != null && modeSpinner.tag != modes.current) {
            modeSpinner.tag = modes.current
            modeIds.indexOf(modes.current).takeIf { it >= 0 }?.let { modeSpinner.setSelection(it) }
        }
        val rec = s?.record
        val recState = rec?.state
        val active = recState == FalconStatus.RecState.RECORDING || recState == FalconStatus.RecState.PAUSED
        recBtn.isEnabled = connected && (recState == null || recState == FalconStatus.RecState.IDLE)
        pauseBtn.isEnabled = connected && active
        pauseBtn.text = if (recState == FalconStatus.RecState.PAUSED) "Resume" else "Pause"
        stopRecBtn.isEnabled = connected && active
        recLine.text = when {
            !connected -> "Connect to control recording."
            s?.sdPresent == false -> "No SD card in the Falcon: recording is not possible."
            rec == null -> ""
            else -> rec.state.label + (FalconStatus.recordError(rec.errorCode)?.let { " — $it" } ?: "")
        }
        startBtn.isEnabled = connected || sending
        startBtn.text = if (recordOnly) "Stop recording" else if (sending) "Stop sending" else
            if (host.outputTarget() == de.xbg.chamelcon.Destination.RECORD_ONLY) "Start recording" else "Start sending"
        previewBtn.text = if (previewOn) "Hide preview" else "Show preview"
        if (!previewOn) previewMsg.text = "Preview off" else if (session == null) previewMsg.text = if (connected) "Starting preview …" else "Connect to see the picture"
        // Pull only when someone looks at it (preview on screen) or it is being sent.
        if (connected && session == null && ((previewOn && previewSurfaceReady) || sending)) ensureSession()
    }

    // ---------------------------------------------------------------- mode and recording
    private fun applyMode() {
        val c = host.control ?: return
        val m = modeIds.getOrNull(modeSpinner.selectedItemPosition) ?: return
        if (c.state.record?.state.let { it == FalconStatus.RecState.RECORDING || it == FalconStatus.RecState.PAUSED }) { setStatus("Stop recording before changing the mode"); return }
        setStatus("Setting ${FalconStatus.modeLabel(m)} …")
        host.bg({ status.text = "Error: $it" }) { setStatus(if (c.setMode(m)) "Mode set: ${FalconStatus.modeLabel(m)}" else "The Falcon did not accept the mode") }
    }

    private fun record(cmd: FalconStatus.RecordCmd) {
        val c = host.control ?: return
        if (cmd == FalconStatus.RecordCmd.START && c.state.sdPresent == false) { recLine.text = "No SD card in the Falcon"; return }
        host.bg({ recLine.text = "Recording command failed: $it" }) { c.record(cmd) }
    }

    // ---------------------------------------------------------------- pull session, preview
    /** New ladder for the Falcon: restarts the pull (and the output) so the change takes effect now. */
    private fun applyQuality() {
        val q = quality.selectedItemPosition
        if (q == appliedQuality) return
        val first = appliedQuality == -1
        appliedQuality = q
        prefs.edit().putInt("falconQuality", q).apply()
        if (first || session == null) return
        val wasSending = sending
        if (wasSending) stop("Changing quality …")
        session?.stop(); session = null
        if (wasSending) start() else ensureSession()
        setStatus("Quality: ${FalconProtocol.qualities[q].first().label}")
    }

    private fun ensureSession(): Boolean {
        session?.let { if (it.alive) return true; it.stop(); session = null }
        val h = host.address; val id = host.falconId
        if (h.isEmpty() || !FalconProtocol.isFalconId(id)) { setStatus("Connect to the Falcon first"); return false }
        val p = host.net.pathTo(h)
        val ip = p.localIp
        if (p.via == FalconNet.Via.NONE || ip == null) { setStatus("No network to the Falcon"); return false }
        val ladder = levels
        sessionLevels = ladder
        session = FalconSession(h, id, ladder, ip, FalconProtocol.DEFAULT_SRT_PORT, p.socketFactory, p.network, host.net, fanout) { t ->
            setStatus(t); host.post { if (!sending) previewMsg.text = if (t.startsWith("Receiving")) "" else t }
        }.also { it.start() }
        lastBytes = 0; lastFrames = 0
        handler.removeCallbacks(tick); handler.post(tick)
        return true
    }

    /** The pull runs only while it is sent or shown. */
    private fun stopSessionIfIdle() {
        if (sending || (previewOn && previewSurfaceReady)) return
        handler.removeCallbacks(tick)
        session?.stop(); session = null
        stats.text = ""
        if (status.text.startsWith("Receiving") || status.text.startsWith("Waiting")) status.text = ""
    }

    private fun attachPreview() {
        if (!previewOn || !previewSurfaceReady || fanout.preview != null) return
        fanout.preview = FalconPreview(previewView.holder.surface)
        host.render()
    }

    private fun detachPreview() {
        fanout.preview?.release(); fanout.preview = null
        stopSessionIfIdle()
    }

    private fun togglePreview() {
        prefs.edit().putBoolean("falconPreview", !previewOn).apply()
        if (previewOn) attachPreview()
        else {
            detachPreview(); previewMsg.text = "Preview off"
            previewView.visibility = View.INVISIBLE; previewView.visibility = View.VISIBLE  // clears the last frame
        }
        host.render()
    }

    // ---------------------------------------------------------------- live sending
    private fun start() {
        val target = host.outputTarget()
        if (target == null) { setStatus(host.outputProblem()); host.showTab("Setup"); return }
        host.saveSettings()
        sendSummary.text = host.outputSummary()
        if (target == de.xbg.chamelcon.Destination.RECORD_ONLY) { startRecordOnly(); return }
        liveTarget = target
        // A destination on one of the phone's Wi-Fi networks (laptop at the pitch) must be reached
        // over that network: Android would send it via mobile data when that Wi-Fi has no internet
        // (Falcon hotspot), and never routes to the app-only hotspot joined by the app.
        val outHost = runCatching { java.net.URI(target.substringBefore('?')).host?.trim('[', ']') }.getOrNull()
        val outNet = outHost?.takeIf { host.net.isLocal(it) }?.let { host.net.pathTo(it).network }
        boundProcess = outNet != null && host.net.bindProcess(outNet)
        val ladder = levels
        val r = FalconRelay(target, ladder.first().width, ladder.first().height) { setStatus(it) }
        relay = r; fanout.relay = r
        // A running preview pull may use a ladder the platform does not take: start it again.
        if (session != null && sessionLevels != ladder) { session?.stop(); session = null }
        if (!ensureSession()) { stop("Not started"); return }
        if (ladder != chosenLevels) de.xbg.chamelcon.Destination.platformOf(target)?.let { p ->
            setStatus("${p.label} takes up to %.0f Mbit/s: sending ${ladder.first().label}".format(p.maxBitrate / 1e6))
        }
        if (de.xbg.chamelcon.cloud.CloudRecording.wanted(host.activity)) startCloud()
        runCatching { StreamService.show(host.activity, "Falcon → ${de.xbg.chamelcon.Destination.display(target)}", falcon = true) }
        host.render()
    }

    private fun startCloud() = runCatching {
        val c = de.xbg.chamelcon.cloud.CloudRecording(host.activity, "falcon", expectAudio = true) { setStatus(it) }
        cloud = c; fanout.recorder = de.xbg.chamelcon.cloud.FalconCloudSink(c)
    }.onFailure { setStatus("Cloud recording could not start: ${it.message}") }.isSuccess

    /** Record only: the Falcon's picture is recorded in pieces for the cloud, nothing is sent live. */
    private fun startRecordOnly() {
        if (!de.xbg.chamelcon.cloud.CloudRecording.possible(host.activity)) {
            setStatus("Set up the cloud storage first")
            de.xbg.chamelcon.cloud.CloudActivity.open(host.activity)
            return
        }
        recordOnly = true
        if (!ensureSession() || !startCloud()) { stop("Not started"); return }
        setStatus("Recording only (no live stream)")
        runCatching { StreamService.show(host.activity, "Falcon → recording to the cloud", falcon = true) }
        host.render()
    }

    private fun stop(text: String) {
        recordOnly = false
        liveTarget = null
        fanout.recorder = null
        cloud?.stop(); cloud = null
        fanout.relay = null
        relay?.stop(); relay = null
        if (boundProcess) { host.net.unbindProcess(); boundProcess = false }
        StreamService.stop(host.activity, falcon = true)
        stopSessionIfIdle()
        status.text = text
        host.render()
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (!s.alive) { s.stop(); session = null; host.render(); return }  // render() starts a new one if still wanted
            val b = s.depay.bytesIn; val f = s.depay.videoFrames
            val pv = fanout.preview
            stats.text = "From Falcon: %.1f Mbit/s, %d fps".format((b - lastBytes) * 8 / 1e6, f - lastFrames) +
                (relay?.let { " · sent %d frames".format(it.sentFrames) } ?: "") +
                (cloud?.let { " · cloud ${it.summary}" } ?: "") +
                (pv?.takeIf { it.width > 0 }?.let { " · preview ${it.width}×${it.height}" } ?: "")
            lastBytes = b; lastFrames = f
            handler.postDelayed(this, 1000)
        }
    }
}
