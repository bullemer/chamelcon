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

    companion object {
        const val AXIS_YAW = 0
        const val AXIS_PITCH = 1
        const val AIM_SPEED = 200   // remote: 100 slow / 400 fast
    }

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

    private lateinit var aimButtons: List<Button>
    private lateinit var camMode: RadioGroup
    private lateinit var resolution: Spinner
    private lateinit var gimbalBox: LinearLayout
    private var quality = VideoQuality.byId(null)
    private val fixedMode get() = camMode.checkedRadioButtonId == R.id.modeFixed
    private lateinit var aimLabel: TextView
    private val tilt = TiltHold()
    private var pitchNow: Float? = null
    private val aimHandler = android.os.Handler(android.os.Looper.getMainLooper())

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
        camMode = findViewById(R.id.camMode)
        resolution = findViewById(R.id.resolution)
        gimbalBox = findViewById(R.id.gimbalBox)
        quality = VideoQuality.byId(prefs.getString("quality", null))

        gimbal = GimbalBle(this, this)
        zoom = AutoZoom({ stream?.videoSource as? Camera2Source }) { z ->
            zoomText = if (z > 1.005f) "zoom %.1fx".format(z) else ""
            refreshInfo()
        }
        autoZoomSwitch.isChecked = prefs.getBoolean("autoZoom", true)
        autoZoomSwitch.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("autoZoom", on).apply()
            applyCameraMode()
        }
        setupModeAndQuality()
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
        aimLabel = findViewById(R.id.aimLabel)
        tilt.target = prefs.getFloat("tilt", Float.NaN).takeUnless { it.isNaN() }
        aimLabel.setOnClickListener {
            if (tilt.target != null) {
                tilt.target = null
                prefs.edit().remove("tilt").apply()
                toast("Saved tilt cleared: the gimbal's default tilt is used")
                updateAimLabel()
            }
        }
        updateAimLabel()
        aimButtons = listOf(
            holdToMove(R.id.btnLeft, AXIS_YAW, -AIM_SPEED),
            holdToMove(R.id.btnRight, AXIS_YAW, AIM_SPEED),
            holdToMove(R.id.btnUp, AXIS_PITCH, -AIM_SPEED),   // negative pitch = up (remote code)
            holdToMove(R.id.btnDown, AXIS_PITCH, AIM_SPEED),
        )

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

    // ---------------------------------------------------------------- camera mode + resolution

    private fun setupModeAndQuality() {
        camMode.check(if (prefs.getString("camMode", "gimbal") == "fixed") R.id.modeFixed else R.id.modeGimbal)
        camMode.setOnCheckedChangeListener { _, _ ->
            prefs.edit().putString("camMode", if (fixedMode) "fixed" else "gimbal").apply()
            if (fixedMode && gimbalState != GimbalBle.State.IDLE && gimbalState != GimbalBle.State.DISCONNECTED) {
                if (tracking) gimbal.send(Protocol.tracking(false))
                gimbal.disconnect()
                onState(GimbalBle.State.DISCONNECTED, "off (fixed camera mode)")
            }
            applyCameraMode()
        }
        resolution.adapter = ArrayAdapter(this, R.layout.spinner_item, VideoQuality.all.map { it.label }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        resolution.setSelection(VideoQuality.all.indexOf(quality))
        resolution.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = changeQuality(VideoQuality.all[pos])
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        applyCameraMode(moveZoom = false)
    }

    /**
     * Gimbal mode: gimbal panel visible, auto zoom per switch, home zoom 1x.
     * Fixed mode: no gimbal, no auto zoom, camera at the saved framing (default: widest, i.e.
     * the ultra-wide lens on phones that expose it as zoom < 1x). Pinch to frame.
     */
    private fun applyCameraMode(moveZoom: Boolean = true) {
        gimbalBox.visibility = if (fixedMode) View.GONE else View.VISIBLE
        zoom.home = if (fixedMode) prefs.getFloat("fixedZoom", 0f) else 1f
        zoom.enabled = !fixedMode && autoZoomSwitch.isChecked
        if (moveZoom || fixedMode) zoom.reset()
    }

    private fun changeQuality(q: VideoQuality) {
        if (q == quality) return
        val s = stream
        if (s != null && s.isStreaming) {
            toast("Stop the stream to change the resolution")
            resolution.setSelection(VideoQuality.all.indexOf(quality))
            return
        }
        val old = quality
        quality = q
        if (s != null) {
            val wasPreview = s.isOnPreview
            if (wasPreview) s.stopPreview()
            if (!prepareVideo(s)) {
                toast("${q.height}p is not supported by this camera")
                quality = old
                resolution.setSelection(VideoQuality.all.indexOf(old))
                prepareVideo(s)
            }
            if (wasPreview && preview.holder.surface.isValid) startPreview()
            zoom.reset()
        }
        prefs.edit().putString("quality", quality.id).apply()
    }

    private fun prepareVideo(s: GenericStream): Boolean = try {
        s.prepareVideo(width = quality.width, height = quality.height, bitrate = quality.bitrate,
            fps = VideoQuality.FPS, iFrameInterval = 1, rotation = CameraHelper.getCameraOrientation(this))
    } catch (e: IllegalArgumentException) {
        android.util.Log.w("ChameleonStream", "prepareVideo ${quality.id} failed", e)
        false
    }

    /** Logs the phone's cameras once (lens, zoom range, sizes) — helps with wide-angle support. */
    private fun logCameras() {
        try {
            val cm = getSystemService(CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                val k = android.hardware.camera2.CameraCharacteristics::class.java
                val facing = c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                val focal = c.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()
                val zr = if (Build.VERSION.SDK_INT >= 30) c.get(android.hardware.camera2.CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.toString() else "n/a"
                val sizes = c.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.take(6)?.joinToString()
                android.util.Log.i("ChameleonCams", "camera $id facing=$facing focal=[$focal] zoomRange=$zr sizes=$sizes ${k.simpleName}")
            }
        } catch (e: Exception) {
            android.util.Log.w("ChameleonCams", "camera list failed", e)
        }
    }

    // ---------------------------------------------------------------- streaming

    private fun setupStream() {
        if (stream != null) return
        val s = GenericStream(this, this)
        s.getStreamClient().setReTries(10)
        logCameras()
        var ok = prepareVideo(s)
        if (!ok && quality.id != VideoQuality.DEFAULT_ID) {
            quality = VideoQuality.byId(VideoQuality.DEFAULT_ID)
            resolution.setSelection(VideoQuality.all.indexOf(quality))
            ok = prepareVideo(s)
        }
        ok = ok && try {
            s.prepareAudio(sampleRate = 44100, isStereo = true, bitrate = 128_000)
        } catch (e: IllegalArgumentException) {
            false
        }
        if (!ok) toast("Video/audio encoder setup failed")
        stream = s
    }

    private fun startPreview() {
        val s = stream ?: return
        if (!s.isOnPreview) {
            s.startPreview(preview)
            if (fixedMode) preview.postDelayed({ zoom.reset() }, 500)
        }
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
        resolution.isEnabled = false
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
        resolution.isEnabled = !on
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
        if (stream?.isStreaming == true) streamStatus.text = "Stream: live · ${quality.height}p · %.1f Mbit/s".format(bitrate / 1_000_000.0)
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
                setAimEnabled(true)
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
                setAimEnabled(false)
                aiText = ""
                zoom.reset()
                refreshInfo()
            }
        }
    }

    /**
     * Manual aim like the XbotGo remote: motor command repeated every 100 ms while held
     * (the gimbal stops by itself ~250 ms after the last one), explicit stop on release.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun holdToMove(id: Int, axis: Int, speed: Int): Button {
        val b = findViewById<Button>(id)
        val tick = object : Runnable {
            override fun run() {
                gimbal.send(Protocol.motor(axis, speed))
                aimHandler.postDelayed(this, 100)
            }
        }
        b.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) return@setOnTouchListener false
                    v.isPressed = true
                    tilt.cancel()
                    aimHandler.removeCallbacksAndMessages(null)
                    tick.run()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    aimHandler.removeCallbacksAndMessages(null)
                    gimbal.send(Protocol.motor(axis, 0))
                    // Tilt chosen during tracking is remembered and restored after each start
                    // (the 11v11 profile always drives to its own ~12° down first).
                    if (axis == AXIS_PITCH && tracking) aimHandler.postDelayed({ saveTilt() }, 700)
                }
            }
            true
        }
        return b
    }

    private fun saveTilt() {
        val p = pitchNow ?: return
        tilt.target = p
        prefs.edit().putFloat("tilt", p).apply()
        updateAimLabel()
    }

    private fun updateAimLabel() {
        aimLabel.text = tilt.target?.let { "Aim (hold) · saved tilt ${TiltHold.describe(it)} — tap to clear" }
            ?: "Aim (hold) · tilt set while tracking is remembered"
    }

    private fun setAimEnabled(on: Boolean) {
        if (!on) aimHandler.removeCallbacksAndMessages(null)
        aimButtons.forEach { it.isEnabled = on }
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
                zoomText = "zoom %.2fx".format(cam.getZoom())
                if (fixedMode) {
                    zoom.home = cam.getZoom()
                    prefs.edit().putFloat("fixedZoom", cam.getZoom()).apply()
                }
                refreshInfo()
            }
            true
        }
    }


    override fun onPacket(p: Protocol.Packet) {
        when (p.cmd) {
            Protocol.RX_TRACK_STATE -> if (p.payload.size >= 2) {
                val wasTracking = tracking
                tracking = p.payload[1].toInt() == 1
                if (tracking && !wasTracking) tilt.arm()
                if (!tracking) { tilt.cancel(); pitchNow = null }
                val modeId = p.payload[0].toInt() and 0xFF
                btnTrack.text = if (tracking) "Stop tracking" else "Start tracking"
                gimbalStatus.text = "Gimbal: ${if (tracking) "TRACKING" else "ready"} · mode #$modeId $status"
                if (!tracking) { aiText = ""; zoom.reset(); refreshInfo() }
            }
            Protocol.RX_DEBUG_TEXT -> {
                val t = String(p.payload, Charsets.US_ASCII)
                android.util.Log.d("ChameleonGimbal", t.replace('\n', '|'))
                val pitch = TiltHold.parsePitch(t)
                if (pitch != null) {
                    pitchNow = pitch
                    val n = TiltHold.parseTargets(t) ?: 0
                    aiText = "AI: $n targets · tilt ${TiltHold.describe(pitch)}" + if (tilt.active) " → ${TiltHold.describe(tilt.target!!)}" else ""
                    tilt.onPitch(pitch)?.let { gimbal.send(Protocol.motor(AXIS_PITCH, it)) }
                } else if (t.contains("SDK")) {
                    aiText = t.lineSequence().firstOrNull() ?: ""
                }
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
