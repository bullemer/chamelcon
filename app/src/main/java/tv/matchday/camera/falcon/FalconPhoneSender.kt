package tv.matchday.camera.falcon

import android.view.View
import tv.matchday.camera.StreamService

/**
 * The phone's side of the Falcon's picture: one pull session ([FalconSession]) feeds the preview,
 * the relay (sending to broadcast-control / RTMP) and the phone's recording through [FalconFanout].
 * The pull runs only while the preview is on screen or the stream is being sent.
 * Part of [FalconLiveTab], whose views it uses.
 */
internal class FalconPhoneSender(private val t: FalconLiveTab, private val host: FalconHost) {
    private val prefs get() = host.prefs
    private val handler get() = t.handler
    private fun setStatus(text: String) = t.setStatus(text)

    val fanout = FalconFanout()
    private var session: FalconSession? = null
    private var relay: FalconRelay? = null
    /** "Record only": the phone records the picture, nothing is sent live. */
    var recordOnly = false
        private set
    /** Destination while sending: its platform may limit the bitrate (see [levels]). */
    private var liveTarget: String? = null
    private var sessionLevels: List<FalconProtocol.Level>? = null
    private var boundProcess = false
    private var lastBytes = 0L; private var lastFrames = 0L
    private var appliedQuality = -1
    /** What the phone records of the Falcon's picture: to its own storage, for the cloud, or both. */
    var recording: tv.matchday.camera.cloud.Recording? = null
        private set

    /** The stream is being sent to broadcast-control / RTMP, or only recorded by the phone. */
    val sending get() = relay != null || recordOnly
    /** The Falcon's stream is being pulled (for the preview and/or sending). */
    val pulling get() = session != null

    private val chosenLevels get() = FalconProtocol.qualities[t.quality.selectedItemPosition.coerceAtLeast(0)]

    /**
     * The ladder asked of the Falcon: the chosen one, without the steps above what the live
     * platform takes (Twitch, Facebook: 6 Mbit/s). If nothing of it fits, the best ladder that does.
     */
    private val levels: List<FalconProtocol.Level> get() {
        val cap = liveTarget?.let(tv.matchday.camera.Destination::platformOf)?.maxBitrate ?: 0
        if (cap <= 0) return chosenLevels
        return chosenLevels.filter { it.bitrate <= cap }.ifEmpty {
            FalconProtocol.qualities.firstOrNull { it.first().bitrate <= cap } ?: chosenLevels
        }
    }

    /** The screen went to the background: without live sending nothing needs to run. */
    fun stopPullUnlessSending() {
        if (!sending) { session?.stop(); session = null }
    }

    /** The screen is closed. */
    fun shutdown() {
        fanout.preview?.release(); fanout.preview = null
        session?.stop(); session = null
        handler.removeCallbacks(tick)
    }

    // ---------------------------------------------------------------- pull session, preview
    /** New ladder for the Falcon: restarts the pull (and the output) so the change takes effect now. */
    fun applyQuality() {
        val q = t.quality.selectedItemPosition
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

    fun ensureSession(): Boolean {
        session?.let { if (it.alive) return true; it.stop(); session = null }
        val h = host.address; val id = host.falconId
        if (h.isEmpty() || !FalconProtocol.isFalconId(id)) { setStatus("Connect to the Falcon first"); return false }
        val p = host.net.pathTo(h)
        val ip = p.localIp
        if (p.via == FalconNet.Via.NONE || ip == null) { setStatus("No network to the Falcon"); return false }
        val ladder = levels
        sessionLevels = ladder
        session = FalconSession(h, id, ladder, ip, FalconProtocol.DEFAULT_SRT_PORT, p.socketFactory, p.network, host.net, fanout) { text ->
            // The pull's progress belongs to the preview; the status line only while this phone sends
            // (it would hide messages such as why the Falcon's own stream did not start).
            if (sending) setStatus(text)
            // Once frames arrive the message goes, also while sending (it stayed over the picture).
            host.post { if (text.startsWith("Receiving")) t.previewMsg.text = "" else if (!sending) t.previewMsg.text = text }
        }.also { it.start() }
        lastBytes = 0; lastFrames = 0
        handler.removeCallbacks(tick); handler.post(tick)
        return true
    }

    /** The pull runs only while it is sent or shown. */
    private fun stopSessionIfIdle() {
        if (sending || (t.previewOn && t.previewSurfaceReady)) return
        handler.removeCallbacks(tick)
        session?.stop(); session = null
        t.stats.text = ""
        if (t.status.text.startsWith("Receiving") || t.status.text.startsWith("Waiting")) t.status.text = ""
    }

    fun attachPreview() {
        if (!t.previewOn || !t.previewSurfaceReady || fanout.preview != null) return
        fanout.preview = FalconPreview(t.previewView.holder.surface)
        host.render()
    }

    fun detachPreview() {
        fanout.preview?.release(); fanout.preview = null
        stopSessionIfIdle()
    }

    fun togglePreview() {
        prefs.edit().putBoolean("falconPreview", !t.previewOn).apply()
        if (t.previewOn) attachPreview()
        else {
            detachPreview(); t.previewMsg.text = "Preview off"
            t.previewView.visibility = View.INVISIBLE; t.previewView.visibility = View.VISIBLE  // clears the last frame
        }
        host.render()
    }

    // ---------------------------------------------------------------- live sending
    fun start() {
        val target = host.outputTarget()
        if (target == null) { setStatus(host.outputProblem()); host.showTab("Live"); return }
        host.saveSettings()
        if (target == tv.matchday.camera.Destination.RECORD_ONLY) { startRecordOnly(); return }
        liveTarget = target
        // A destination on one of the phone's Wi-Fi networks (laptop at the pitch) must be reached
        // over that network: Android would send it via mobile data when that Wi-Fi has no internet
        // (Falcon hotspot), and never routes to the app-only hotspot joined by the app.
        val outHost = runCatching { java.net.URI(target.substringBefore('?')).host?.trim('[', ']') }.getOrNull()
        val outNet = outHost?.takeIf { host.net.isLocal(it) }?.let { host.net.pathTo(it).network }
        boundProcess = outNet != null && host.net.bindProcess(outNet)
        val ladder = levels
        // From here a failure must go through stop(): it releases the process-wide network binding.
        try {
            val r = FalconRelay(target, ladder.first().width, ladder.first().height) { setStatus(it) }
            relay = r; fanout.relay = r
            // A running preview pull may use a ladder the platform does not take: start it again.
            if (session != null && sessionLevels != ladder) { session?.stop(); session = null }
            if (!ensureSession()) { stop("Not started"); return }
        } catch (e: Exception) {
            stop("Not started: ${e.message ?: e.javaClass.simpleName}"); return
        }
        if (ladder != chosenLevels) tv.matchday.camera.Destination.platformOf(target)?.let { p ->
            setStatus("${p.label} takes up to %.0f Mbit/s: sending ${ladder.first().label}".format(p.maxBitrate / 1e6))
        }
        startRecording(recordOnly = false)
        t.showService("Falcon → ${tv.matchday.camera.Destination.display(target)}")
        host.render()
    }

    /** Records the Falcon's picture as it arrives (no re-encoding) where the switches say; false when it could not start. */
    private fun startRecording(recordOnly: Boolean): Boolean {
        val targets = tv.matchday.camera.cloud.Recording.targets(host.activity, recordOnly)
        if (!targets.any) return true
        return runCatching {
            val r = tv.matchday.camera.cloud.Recording(host.activity, "falcon", expectAudio = true, targets) { setStatus(it) }
            recording = r; fanout.recorder = tv.matchday.camera.cloud.FalconRecordingSink(r)
        }.onFailure { setStatus("The recording could not start: ${it.message}") }.isSuccess
    }

    /** Record only: the phone records the Falcon's picture (own storage, cloud or both), nothing is sent live. */
    private fun startRecordOnly() {
        recordOnly = true
        if (!ensureSession() || !startRecording(recordOnly = true)) { stop("Not started"); return }
        val where = recording?.targets?.label() ?: "the phone"
        setStatus("Recording to $where (no live stream)")
        t.showService("Falcon → recording to $where")
        host.render()
    }

    fun stop(text: String) {
        recordOnly = false
        liveTarget = null
        fanout.recorder = null
        val saved = recording?.takeIf { it.targets.phone }?.let { "Saved: " + tv.matchday.camera.cloud.PhoneRecording.place(host.activity) }
        recording?.stop(); recording = null
        fanout.relay = null
        relay?.stop(); relay = null
        if (boundProcess) { host.net.unbindProcess(); boundProcess = false }
        t.serviceText = null
        StreamService.stop(host.activity, falcon = true)
        t.sound.release()
        stopSessionIfIdle()
        t.status.text = saved ?: text
        host.render()
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (!s.alive) { s.stop(); session = null; host.render(); return }  // render() starts a new one if still wanted
            val b = s.depay.bytesIn; val f = s.depay.videoFrames
            val pv = fanout.preview
            val sound = t.sound
            t.stats.text = "%.1f Mbit/s · %d fps".format((b - lastBytes) * 8 / 1e6, f - lastFrames) +
                (relay?.let { " · sent %d frames".format(it.sentFrames) } ?: "") +
                (recording?.let { " · rec ${it.summary}" } ?: "") +
                (if (sending && sound.micKey != FalconSound.FALCON && !sound.muted) " · sound: phone" else "")
            pv?.takeIf { it.width > 0 }?.let { t.stats.contentDescription = "preview ${it.width}×${it.height}" }
            lastBytes = b; lastFrames = f
            handler.postDelayed(this, 1000)
        }
    }
}
