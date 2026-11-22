package de.xbg.chameleonstream

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.annotation.SuppressLint
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream

class MainActivity : AppCompatActivity(), ConnectChecker, GimbalBle.Listener, SurfaceHolder.Callback {

    // Tracking parameters as sent by the XbotGo app (setCaptureParameters(maxSpan, 0, maxYaw, 0)).
    private val maxSpan = 1000   // "speed / acceleration"
    private val maxYaw = 122     // pan range in degrees

    private lateinit var preview: SurfaceView
    private lateinit var url: EditText
    private lateinit var protocol: RadioGroup
    private lateinit var srtBox: LinearLayout
    private lateinit var urlBox: LinearLayout
    private lateinit var srtHost: EditText
    private lateinit var srtCamera: Spinner
    private lateinit var srtLatency: EditText
    private lateinit var srtPassphrase: EditText
    private lateinit var srtPassword: EditText
    private lateinit var btnStream: Button
    private lateinit var btnGimbal: Button
    private lateinit var btnTrack: Button
    private lateinit var mode: Spinner
    private lateinit var streamStatus: TextView
    private lateinit var gimbalStatus: TextView
    private lateinit var trackInfo: TextView
    private lateinit var liveBadge: TextView
    private lateinit var autoZoomSwitch: SwitchCompat
    private lateinit var zoom: AutoZoom
    private var zoomText = ""
    private var aiText = ""

    private var stream: GenericStream? = null
    private lateinit var gimbal: GimbalBle
    private var gimbalState = GimbalBle.State.IDLE
    private var tracking = false
    private var status = ""   // last gimbal status line (version, battery …)

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val selectedMode get() = Modes.all[mode.selectedItemPosition]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        preview = findViewById(R.id.preview)
        url = findViewById(R.id.url)
        protocol = findViewById(R.id.protocol)
        srtBox = findViewById(R.id.srtBox)
        urlBox = findViewById(R.id.urlBox)
        srtHost = findViewById(R.id.srtHost)
        srtCamera = findViewById(R.id.srtCamera)
        srtLatency = findViewById(R.id.srtLatency)
        srtPassphrase = findViewById(R.id.srtPassphrase)
        srtPassword = findViewById(R.id.srtPassword)
        btnStream = findViewById(R.id.btnStream)
        btnGimbal = findViewById(R.id.btnGimbal)
        btnTrack = findViewById(R.id.btnTrack)
        mode = findViewById(R.id.mode)
        streamStatus = findViewById(R.id.streamStatus)
        gimbalStatus = findViewById(R.id.gimbalStatus)
        trackInfo = findViewById(R.id.trackInfo)
        liveBadge = findViewById(R.id.liveBadge)
        autoZoomSwitch = findViewById(R.id.autoZoom)

        gimbal = GimbalBle(this, this)
        zoom = AutoZoom({ stream?.videoSource as? Camera2Source }) { z ->
            zoomText = if (z > 1.005f) "zoom %.1fx".format(z) else ""
            refreshInfo()
        }
        zoom.enabled = prefs.getBoolean("autoZoom", true)
        autoZoomSwitch.isChecked = zoom.enabled
        autoZoomSwitch.setOnCheckedChangeListener { _, on ->
            zoom.enabled = on
            prefs.edit().putBoolean("autoZoom", on).apply()
        }
        setupPinchZoom()

        url.setText(prefs.getString("url", ""))
        setupSrtFields()
        mode.adapter = ArrayAdapter(this, R.layout.spinner_item, Modes.all.map { "${it.label}  (#${it.id})" }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        mode.setSelection(Modes.indexOf(prefs.getInt("mode", Modes.DEFAULT_ID)))
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onModeChanged()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        btnStream.setOnClickListener { toggleStream() }
        btnGimbal.setOnClickListener { toggleGimbal() }
        btnTrack.setOnClickListener { toggleTracking() }

        preview.holder.addCallback(this)
        requestPermissionsIfNeeded()
    }

    // ---------------------------------------------------------------- permissions

    private fun neededPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_CONNECT
        } else {
            p += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return p.toTypedArray()
    }

    private fun hasAll() = neededPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsIfNeeded() {
        if (hasAll()) setupStream() else ActivityCompat.requestPermissions(this, neededPermissions(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasAll()) {
            setupStream()
            if (preview.holder.surface.isValid) startPreview()
        } else {
            toast("Camera, microphone and Bluetooth permissions are required")
        }
    }

    // ---------------------------------------------------------------- streaming

    private fun setupStream() {
        if (stream != null) return
        val s = GenericStream(this, this)
        s.getStreamClient().setReTries(10)
        val ok = try {
            s.prepareVideo(width = 1920, height = 1080, bitrate = 6_000_000, fps = 30, iFrameInterval = 1,
                rotation = CameraHelper.getCameraOrientation(this)) &&
                s.prepareAudio(sampleRate = 44100, isStereo = true, bitrate = 128_000)
        } catch (e: IllegalArgumentException) {
            false
        }
        if (!ok) toast("Video/audio encoder setup failed")
        stream = s
    }

    private fun startPreview() {
        val s = stream ?: return
        if (!s.isOnPreview) s.startPreview(preview)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = startPreview()
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Always detach the view; while streaming RootEncoder keeps camera + encoder running.
        // (Leaving isOnPreview set meant startPreview was skipped after returning to the app.)
        stream?.let { if (it.isOnPreview) it.stopPreview() }
    }

    private var wasStopped = false

    override fun onStop() {
        super.onStop()
        wasStopped = true
    }

    override fun onStart() {
        super.onStart()
        if (wasStopped) {
            wasStopped = false
            recoverCamera()
        }
    }

    /**
     * Android (and MIUI in particular) closes the camera of an app in the background. A fresh
     * Camera2Source reopens it, also in the middle of a stream; the encoder keeps running.
     */
    private fun recoverCamera() {
        val s = stream ?: return
        if (!hasAll()) return
        try {
            s.changeVideoSource(Camera2Source(this))
            zoom.reset()
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("ChameleonStream", "camera recovery failed", e)
        }
    }

    private fun toggleStream() {
        val s = stream ?: return requestPermissionsIfNeeded()
        if (s.isStreaming) {
            s.stopStream()
            setStreamUi(false, "Stream: stopped")
            return
        }
        val target = streamTarget() ?: return
        saveSrtFields()
        startPreview()
        s.startStream(target)
        setStreamUi(true, "Stream: connecting to ${target.substringBefore('?')}…")
    }

    private val useSrt get() = protocol.checkedRadioButtonId == R.id.protoSrt

    private fun setupSrtFields() {
        srtCamera.adapter = ArrayAdapter(this, R.layout.spinner_item,
            StreamTarget.cameras.map { if (it == "cam5" || it == "cam6") "$it (reporter)" else it }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        srtHost.setText(prefs.getString("srtHost", ""))
        srtCamera.setSelection(StreamTarget.cameras.indexOf(prefs.getString("srtCamera", "cam1")).coerceAtLeast(0))
        srtLatency.setText(prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS).toString())
        srtPassphrase.setText(prefs.getString("srtPassphrase", ""))
        srtPassword.setText(prefs.getString("srtPassword", ""))
        protocol.check(if (prefs.getString("protocol", "srt") == "srt") R.id.protoSrt else R.id.protoUrl)
        showProtocol()
        protocol.setOnCheckedChangeListener { _, _ -> showProtocol() }
        // Pasting a full srt:// link (e.g. "Copy link" in broadcast-control) fills all SRT fields.
        srtHost.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                val parsed = StreamTarget.parseSrt(e?.toString() ?: "") ?: return
                fillSrt(parsed)
            }
        })
    }

    private fun fillSrt(t: StreamTarget.Srt) {
        val host = if (t.port == StreamTarget.SRT_PORT) t.host else "${t.host}:${t.port}"
        srtHost.setText(host)
        StreamTarget.cameras.indexOf(t.camera).takeIf { it >= 0 }?.let { srtCamera.setSelection(it) }
        srtLatency.setText(t.latencyMs.toString())
        srtPassphrase.setText(t.passphrase)
        srtPassword.setText(t.cameraPassword)
        toast("SRT link imported: ${t.camera} @ $host")
    }

    private fun showProtocol() {
        srtBox.visibility = if (useSrt) View.VISIBLE else View.GONE
        urlBox.visibility = if (useSrt) View.GONE else View.VISIBLE
    }

    private fun srtSettings(): StreamTarget.Srt {
        val hostText = srtHost.text.toString().trim()
        // "host:port" allowed (not for bare IPv6 addresses, which contain several colons).
        val (host, port) = if (hostText.count { it == ':' } == 1) {
            hostText.substringBefore(':') to (hostText.substringAfter(':').toIntOrNull() ?: -1)
        } else hostText.removeSurrounding("[", "]") to StreamTarget.SRT_PORT
        return StreamTarget.Srt(
            host = host,
            port = port,
            camera = StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)],
            latencyMs = srtLatency.text.toString().toIntOrNull() ?: StreamTarget.DEFAULT_LATENCY_MS,
            passphrase = srtPassphrase.text.toString().trim(),
            cameraPassword = srtPassword.text.toString().trim(),
        )
    }

    /** URL for RootEncoder, or null (with a toast) when the input is invalid. */
    private fun streamTarget(): String? {
        if (useSrt) {
            val t = srtSettings()
            t.validate()?.let { toast(it); return null }
            return t.url()
        }
        val target = url.text.toString().trim()
        if (!Regex("^(rtmps?|rtsps?|srt|udp)://.+").matches(target)) {
            toast("Enter a stream URL starting with rtmp://, rtsp:// or srt://")
            return null
        }
        return StreamTarget.normalize(target)
    }

    private fun saveSrtFields() {
        prefs.edit()
            .putString("protocol", if (useSrt) "srt" else "url")
            .putString("url", url.text.toString().trim())
            .putString("srtHost", srtHost.text.toString().trim())
            .putString("srtCamera", StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)])
            .putInt("srtLatency", srtLatency.text.toString().toIntOrNull() ?: StreamTarget.DEFAULT_LATENCY_MS)
            .putString("srtPassphrase", srtPassphrase.text.toString().trim())
            .putString("srtPassword", srtPassword.text.toString().trim())
            .apply()
    }

    private fun setStreamUi(on: Boolean, text: String) {
        btnStream.text = if (on) "Stop stream" else "Start stream"
        streamStatus.text = text
        liveBadge.visibility = if (on && text.contains("live")) View.VISIBLE else View.GONE
    }

    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() = runOnUiThread { setStreamUi(true, "Stream: live") }
    override fun onConnectionFailed(reason: String) = runOnUiThread {
        val s = stream ?: return@runOnUiThread
        if (s.getStreamClient().reTry(5000, reason, null)) {
            setStreamUi(true, "Stream: retrying… ($reason)")
        } else {
            s.stopStream()
            setStreamUi(false, "Stream failed: $reason")
        }
    }
    override fun onDisconnect() = runOnUiThread { if (stream?.isStreaming != true) setStreamUi(false, "Stream: disconnected") }
    override fun onAuthError() = runOnUiThread { stream?.stopStream(); setStreamUi(false, "Stream: authentication error") }
    override fun onAuthSuccess() {}
    override fun onNewBitrate(bitrate: Long) = runOnUiThread {
        if (stream?.isStreaming == true) streamStatus.text = "Stream: live · %.1f Mbit/s".format(bitrate / 1_000_000.0)
    }

    // ---------------------------------------------------------------- gimbal

    private fun toggleGimbal() {
        if (!hasAll()) return requestPermissionsIfNeeded()
        if (gimbalState == GimbalBle.State.READY || gimbalState == GimbalBle.State.SCANNING ||
            gimbalState == GimbalBle.State.CONNECTING) {
            if (tracking) gimbal.send(Protocol.tracking(false))
            gimbal.disconnect()
            onState(GimbalBle.State.DISCONNECTED, "disconnected")
        } else {
            gimbal.connect()
        }
    }

    private fun toggleTracking() {
        if (!gimbal.isReady) return
        if (tracking) {
            gimbal.send(Protocol.tracking(false))
        } else {
            startTrackingSequence()
        }
    }

    private fun startTrackingSequence() {
        gimbal.send(Protocol.modelType(selectedMode.id))
        gimbal.send(Protocol.sdkConfig(maxSpan, maxYaw))
        gimbal.send(Protocol.tracking(true))
    }

    private fun onModeChanged() {
        prefs.edit().putInt("mode", selectedMode.id).apply()
        if (!gimbal.isReady) return
        if (tracking) {
            gimbal.send(Protocol.tracking(false))
            startTrackingSequence()
        } else {
            gimbal.send(Protocol.modelType(selectedMode.id))
        }
    }

    override fun onState(state: GimbalBle.State, detail: String) {
        gimbalState = state
        when (state) {
            GimbalBle.State.READY -> {
                // Same handshake the XbotGo app performs on connect.
                gimbal.send(Protocol.frame(Protocol.CMD_API_VERSION, byteArrayOf(1)))
                gimbal.send(Protocol.frame(Protocol.CMD_FIRMWARE_VERSION, byteArrayOf(1)))
                gimbal.send(Protocol.frame(Protocol.CMD_UDID, byteArrayOf(1)))
                gimbal.send(Protocol.frame(Protocol.CMD_PITCH_TO_MID, byteArrayOf(8)))
                gimbal.send(Protocol.modelType(selectedMode.id))
                gimbalStatus.text = "Gimbal: connected ($detail)"
                btnGimbal.text = "Disconnect gimbal"
                btnTrack.isEnabled = true
            }
            GimbalBle.State.SCANNING, GimbalBle.State.CONNECTING -> {
                gimbalStatus.text = "Gimbal: $detail"
                btnGimbal.text = "Cancel"
                btnTrack.isEnabled = false
            }
            else -> {
                tracking = false
                gimbalStatus.text = "Gimbal: $detail"
                btnGimbal.text = "Connect gimbal"
                btnTrack.isEnabled = false
                btnTrack.text = "Start tracking"
                aiText = ""
                zoom.reset()
                refreshInfo()
            }
        }
    }

    private fun refreshInfo() {
        trackInfo.text = listOf(aiText, zoomText).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Pinch on the preview to zoom by hand while auto zoom is off. */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupPinchZoom() {
        preview.setOnTouchListener { _, ev ->
            val cam = stream?.videoSource as? Camera2Source
            if (!zoom.enabled && cam != null && ev.pointerCount > 1) {
                cam.setZoom(ev)
                zoomText = if (cam.getZoom() > 1.005f) "zoom %.1fx".format(cam.getZoom()) else ""
                refreshInfo()
            }
            true
        }
    }

    private val textRe = Regex("""SZ(\d+) Yaw(-?[\d.]+) Pit(-?[\d.]+)""")

    override fun onPacket(p: Protocol.Packet) {
        when (p.cmd) {
            Protocol.RX_TRACK_STATE -> if (p.payload.size >= 2) {
                tracking = p.payload[1].toInt() == 1
                val modeId = p.payload[0].toInt() and 0xFF
                btnTrack.text = if (tracking) "Stop tracking" else "Start tracking"
                gimbalStatus.text = "Gimbal: ${if (tracking) "TRACKING" else "ready"} · mode #$modeId $status"
                if (!tracking) { aiText = ""; zoom.reset(); refreshInfo() }
            }
            Protocol.RX_DEBUG_TEXT -> {
                val t = String(p.payload, Charsets.US_ASCII)
                textRe.find(t)?.let { m ->
                    aiText = "AI: ${m.groupValues[1]} targets · yaw ${m.groupValues[2]}° · pitch ${m.groupValues[3]}°"
                } ?: run { if (t.contains("SDK")) aiText = t.lineSequence().firstOrNull() ?: "" }
                refreshInfo()
            }
            Protocol.RX_ZOOM -> if (p.payload.size >= 4) {
                val raw = (p.payload[0].toInt() and 0xFF) or ((p.payload[1].toInt() and 0xFF) shl 8) or
                    ((p.payload[2].toInt() and 0xFF) shl 16) or ((p.payload[3].toInt() and 0xFF) shl 24)
                android.util.Log.i("ChameleonZoom", "q target=${raw / 1000f} autoZoom=${zoom.enabled}")
                zoom.request(raw / 1000f)
            }
            Protocol.RX_API_VERSION -> if (p.payload.isNotEmpty()) status = "· API ${p.payload[0].toInt() and 0xFF}"
            Protocol.RX_G -> if (p.payload.isNotEmpty()) {
                // Sent every 10 s; 0x47 = 71 observed. Probably battery %, not yet confirmed.
                status = status.substringBefore(" · g=") + " · g=${p.payload[0].toInt() and 0xFF}"
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onDestroy() {
        zoom.release()
        if (tracking) gimbal.send(Protocol.tracking(false))
        gimbal.disconnect()
        stream?.let {
            if (it.isStreaming) it.stopStream()
            if (it.isOnPreview) it.stopPreview()
            it.release()
        }
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
