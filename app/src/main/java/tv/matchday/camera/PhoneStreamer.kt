package tv.matchday.camera

import com.pedro.common.ConnectChecker
import com.pedro.library.generic.GenericStream

/**
 * Start, stop and endless reconnect of the phone camera's stream (and "record only"), with the
 * watchdog for connections that hang. The encoders and camera live in [MainActivity.stream].
 */
internal class PhoneStreamer(private val a: MainActivity) : ConnectChecker {

    companion object {
        const val RETRY_MS = 3000L
        const val PLATFORM_RETRY_MAX_MS = 10_000L
        /** No connection after this long: start over with a fresh connection (seen stuck at "connecting"). */
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val STOP_SETTLE_MS = 1500L
        const val ENDLESS_RETRIES = 1_000_000  // RootEncoder counts down; reset after each success
    }

    private val stream get() = a.stream
    private val recordings get() = a.recordings
    private fun toast(msg: String) = a.toast(msg)
    private fun setStreamUi(on: Boolean, text: String) = a.setStreamUi(on, text)
    private fun refreshLink() = a.dashboard.refreshLink()

    // The user's Start/Stop decides; connection problems never end the stream on their own.
    var wantStream = false
    /** "Record only": the recording runs without a live stream. */
    var recordOnly = false
    var currentTarget = ""
        private set
    private var attempts = 0
    private var retryPendingUntil = 0L  // elapsedRealtime; platform targets only (see reconnect)
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    var connected = false
        private set
    private var stoppedAt = 0L   // elapsedRealtime of the last stopStream()

    fun setupStream() {
        if (stream != null) return
        val s = GenericStream(a, this)
        s.getStreamClient().setReTries(ENDLESS_RETRIES)
        a.camera.logCameras()
        var ok = a.prepareVideo(s)
        if (!ok && a.quality.id != VideoQuality.DEFAULT_ID) {
            a.quality = VideoQuality.byId(VideoQuality.DEFAULT_ID)
            a.resolution.setSelection(VideoQuality.all.indexOf(a.quality))
            ok = a.prepareVideo(s)
        }
        ok = ok && try {
            s.prepareAudio(sampleRate = 44100, isStereo = true, bitrate = 128_000)
        } catch (e: IllegalArgumentException) {
            false
        }
        if (!ok) toast("Video/audio encoder setup failed")
        a.stream = s
        a.sound.applySound()
    }

    fun toggleStream() {
        val s = stream ?: return a.requestPermissionsIfNeeded()
        if (recordOnly) { stopRecordOnly(); return }
        if (wantStream || s.isStreaming) {
            stopStreaming("Stream: stopped")
            return
        }
        val target = try { a.sendTo.streamTarget() } catch (ex: IllegalArgumentException) {
            toast(ex.message ?: "Invalid stream address")
            return
        } ?: return
        if (target == Destination.RECORD_ONLY) { startRecordOnly(s); return }
        a.sendTo.saveSrtFields()
        a.startPreview()
        wantStream = true
        currentTarget = target
        attempts = 0
        retryPendingUntil = 0
        configureClient(s)
        connected = false
        // RootEncoder's SRT disconnect runs on after stopStream() and cancels a connection
        // started meanwhile (then it hangs at "connecting"): start only once the stop is through.
        val wait = (stoppedAt + STOP_SETTLE_MS - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
        retryHandler.postDelayed({ if (wantStream && !s.isStreaming) s.startStream(target) }, wait)
        armWatchdog()
        a.resolution.isEnabled = false
        setStreamUi(true, "Stream: connecting to ${Destination.display(target)}…")
        // Keeps camera, microphone and network alive in the background and with the screen off.
        StreamService.show(a, "Connecting to ${shortTarget()}…")
        recordings.startRecording(s, recordOnly = false)
        refreshLink()
    }

    private fun configureClient(s: GenericStream) {
        s.getStreamClient().setReTries(ENDLESS_RETRIES)
        // SRT runs over UDP: without this a laptop that silently disappeared is never noticed.
        if (currentTarget.startsWith("srt://", ignoreCase = true)) s.getStreamClient().setCheckServerAlive(true)
    }

    fun stopStreaming(text: String) {
        wantStream = false
        retryHandler.removeCallbacksAndMessages(null)
        stream?.let { if (it.isStreaming) { it.stopStream(); stoppedAt = android.os.SystemClock.elapsedRealtime() } }
        recordings.stopRecording()
        StreamService.stop(a)
        setStreamUi(false, text)
    }

    /** Endless reconnect: RootEncoder's own retry while it allows, else a fresh start. */
    private fun reconnect(reason: String) {
        val s = stream ?: return
        if (!wantStream) return
        // SRT to the laptop at the pitch: every 3 s, as before. Public servers (YouTube, Facebook,
        // Twitch, any RTMP): one failed attempt reports several times, and a wrong key would be
        // retried about once a second, which platforms answer with a block. So one retry at a
        // time, and the pause grows to 10 s (below the 15 s watchdog).
        val srt = currentTarget.startsWith("srt://", ignoreCase = true)
        val now = android.os.SystemClock.elapsedRealtime()
        if (!srt && now < retryPendingUntil) return
        attempts++
        connected = false
        armWatchdog()
        val wait = if (srt) RETRY_MS else (RETRY_MS * attempts).coerceAtMost(PLATFORM_RETRY_MAX_MS)
        if (!srt) retryPendingUntil = now + wait
        val hint = Destination.platformOf(currentTarget)?.takeIf { attempts >= 3 }?.let { " — check the ${it.label} stream key" } ?: ""
        val status = "Stream: reconnecting (attempt $attempts) — $reason$hint"
        if (s.getStreamClient().reTry(wait, reason, null)) {
            setStreamUi(true, status)
        } else {
            if (s.isStreaming) s.stopStream()
            setStreamUi(true, status)
            retryHandler.postDelayed({
                if (wantStream && !s.isStreaming) { configureClient(s); s.startStream(currentTarget) }
            }, wait)
        }
        StreamService.show(a, "Reconnecting to ${shortTarget()} (attempt $attempts)")
    }

    /** RootEncoder sometimes never opens the SRT socket and stays at "connecting" without any
     *  callback; then stop and start over. */
    private val watchdog = Runnable {
        val s = stream
        if (!wantStream || connected || s == null) return@Runnable
        attempts++
        android.util.Log.w("MatchdayCamera", "no connection after ${CONNECT_TIMEOUT_MS / 1000} s: fresh start")
        setStreamUi(true, "Stream: no answer — new attempt ($attempts)")
        if (s.isStreaming) s.stopStream()
        retryHandler.postDelayed({
            if (wantStream && !s.isStreaming) { configureClient(s); s.startStream(currentTarget) }
            armWatchdog()
        }, STOP_SETTLE_MS)
    }

    private fun armWatchdog() {
        retryHandler.removeCallbacks(watchdog)
        retryHandler.postDelayed(watchdog, CONNECT_TIMEOUT_MS)
    }

    /** Screen closes: nothing is started or retried any more. */
    fun shutdown() {
        wantStream = false
        retryHandler.removeCallbacksAndMessages(null)
    }

    /** Record only: the camera is recorded to the phone, for the cloud or both; nothing is sent live. */
    private fun startRecordOnly(s: GenericStream) {
        a.sendTo.saveSrtFields()
        a.startPreview()
        recordings.startRecording(s, recordOnly = true)
        val r = recordings.recording ?: return  // could not start; a toast said why
        recordOnly = true
        a.resolution.isEnabled = false
        setStreamUi(true, "Recording to ${r.targets.label()} (no live stream)")
        StreamService.show(a, "Recording to ${r.targets.label()}")
    }

    private fun stopRecordOnly() {
        recordOnly = false
        recordings.stopRecording()
        StreamService.stop(a)
        setStreamUi(false, "Stream: off")
    }

    fun shortTarget(): String = StreamTarget.parseSrt(currentTarget)?.let { "${it.camera} @ ${it.host}" }
        ?: Destination.display(currentTarget)

    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() = a.runOnUiThread {
        if (!wantStream) return@runOnUiThread
        connected = true
        retryHandler.removeCallbacks(watchdog)
        attempts = 0
        stream?.getStreamClient()?.setReTries(ENDLESS_RETRIES)
        setStreamUi(true, "Stream: live")
        StreamService.show(a, "Streaming ${shortTarget()}")
    }
    override fun onConnectionFailed(reason: String) = a.runOnUiThread { reconnect(reason) }
    override fun onDisconnect() = a.runOnUiThread {
        // Also called by our own restart; only a stop the user wanted ends the stream.
        if (!wantStream && stream?.isStreaming != true) setStreamUi(false, "Stream: disconnected")
    }
    override fun onAuthError() = a.runOnUiThread { stopStreaming("Stream: authentication error (check password/passphrase)") }
    override fun onAuthSuccess() {}
    override fun onNewBitrate(bitrate: Long) = a.runOnUiThread {
        if (stream?.isStreaming == true) a.streamStatus.text =
            "Stream: live · ${a.quality.height}p ${if (a.hevc) "H.265" else "H.264"} · %.1f Mbit/s".format(bitrate / 1_000_000.0)
    }
}
