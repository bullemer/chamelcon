package de.xbg.chamelcon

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
import androidx.core.widget.doAfterTextChanged
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream

class MainActivity : AppCompatActivity(), ConnectChecker, GimbalBle.Listener, SurfaceHolder.Callback {

    // How fast and how far the gimbal turns while tracking (see Tuning); set with two sliders.
    private var gimbalSpeed = Tuning.CHAMELEON_SPEED_DEFAULT
    private var gimbalRange = Tuning.CHAMELEON_RANGE_DEFAULT

    companion object {
        /** CamMode key chosen on the start screen. */
        const val EXTRA_MODE = "mode"
        const val AXIS_YAW = 0
        const val AXIS_PITCH = 1
        const val AIM_SPEED = 200   // remote: 100 slow / 400 fast
        const val RETRY_MS = 3000L
        const val PLATFORM_RETRY_MAX_MS = 10_000L
        /** No connection after this long: start over with a fresh connection (seen stuck at "connecting"). */
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val STOP_SETTLE_MS = 1500L
        const val ZOOM_STEP = 1.15f       // one tap on + / −
        const val ENDLESS_RETRIES = 1_000_000  // RootEncoder counts down; reset after each success
        /** Width of the settings panel; the picture gets the rest of the screen. */
        const val PANEL_DP = 320
    }

    private lateinit var preview: SurfaceView
    private lateinit var destination: DestinationPicker
    private lateinit var cloudRecord: android.widget.CheckBox
    private lateinit var phoneRecord: android.widget.CheckBox
    private lateinit var cloudSummary: TextView
    private val recordController = de.xbg.chamelcon.cloud.RecordingController()
    /** What is recorded beside the stream (or alone): to the phone, for the cloud, or both. */
    private var recording: de.xbg.chamelcon.cloud.Recording? = null
    private lateinit var srtBox: LinearLayout
    private lateinit var srtHost: EditText
    private lateinit var srtCamera: Spinner
    private lateinit var srtLatency: EditText
    private lateinit var srtPassphrase: EditText
    private lateinit var srtPassword: EditText
    private lateinit var btnStream: Button
    private lateinit var btnMute: Button
    private lateinit var microphone: Spinner
    /** Sound off: the stream and the recording carry silence. Never saved: a new start has sound. */
    private var muted = false
    private var mics: List<Mics.Mic> = emptyList()
    private var micCallback: android.media.AudioDeviceCallback? = null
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
    private var link: CameraLink? = null
    private var linkedTarget: StreamTarget.Srt? = null
    private var foreground = false

    // The user's Start/Stop decides; connection problems never end the stream on their own.
    private var wantStream = false
    /** "Record only": the recording runs without a live stream. */
    private var recordOnly = false
    private var currentTarget = ""
    private var attempts = 0
    private var retryPendingUntil = 0L  // elapsedRealtime; platform targets only (see reconnect)
    private var tally: String? = null
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var tallyFrame: View
    private lateinit var tallyBadge: TextView
    private lateinit var gimbal: GimbalBle
    private var gimbalError: String? = null
    private var gimbalState = GimbalBle.State.IDLE
    private var tracking = false
    private var status = ""   // last gimbal status line (version, battery …)

    private lateinit var aimButtons: List<Button>
    private lateinit var camMode: RadioGroup
    private lateinit var resolution: Spinner
    private lateinit var gimbalBox: LinearLayout
    private lateinit var codec: RadioGroup
    private lateinit var reporterBox: LinearLayout
    private lateinit var btnSwitchCam: Button
    private lateinit var stabilize: SwitchCompat
    private lateinit var followDashboard: SwitchCompat
    private lateinit var zoomRow: View
    private lateinit var zoomLabel: TextView
    /** Bitrate from the dashboard (kbit/s, H.264 scale); null = the resolution's default. */
    private var remoteKbps: Int? = null
    /** Dashboard settings waiting until this camera is off air (a restart would show as a hiccup). */
    private var pendingConfig: RemoteConfig? = null
    /** A dashboard config this phone could not apply (e.g. resolution not supported): not retried. */
    private var failedConfig: RemoteConfig? = null
    private var connected = false
    private var stoppedAt = 0L   // elapsedRealtime of the last stopStream()
    private lateinit var ownIp: TextView
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var quality = VideoQuality.byId(null)
    private var hevc = false
    // Picture settings of the phone's camera (see Picture): frame rate, brightness, locks.
    private var fps = Picture.DEFAULT_FPS
    private var fpsChoices = listOf(Picture.DEFAULT_FPS)
    private var exposureIndex = 0
    private var exposureMin = 0
    private var exposureStepEv = 0f
    private lateinit var fpsSpinner: Spinner
    private lateinit var exposureLabel: TextView
    private lateinit var exposureBar: android.widget.SeekBar
    private lateinit var exposureLock: android.widget.CheckBox
    private lateinit var wbLock: android.widget.CheckBox
    private var role = CamMode.GIMBAL
    private val fixedMode get() = role == CamMode.FIXED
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
        findViewById<Button>(R.id.btnChange).setOnClickListener { backToHome() }
        // Back leads to the start screen and would end a running stream: refuse like "‹" does.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backToHome()
        })

        preview = findViewById(R.id.preview)
        srtBox = findViewById(R.id.srtBox)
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
        tallyFrame = findViewById(R.id.tallyFrame)
        tallyBadge = findViewById(R.id.tallyBadge)
        autoZoomSwitch = findViewById(R.id.autoZoom)
        camMode = findViewById(R.id.camMode)
        resolution = findViewById(R.id.resolution)
        gimbalBox = findViewById(R.id.gimbalBox)
        codec = findViewById(R.id.codec)
        reporterBox = findViewById(R.id.reporterBox)
        followDashboard = findViewById(R.id.followDashboard)
        ownIp = findViewById(R.id.ownIp)
        zoomRow = findViewById(R.id.zoomRow)
        zoomLabel = findViewById(R.id.zoomLabel)
        setupZoomButtons()
        setupTabs()
        setupInsets()
        watchOwnIp()
        followDashboard.isChecked = prefs.getBoolean("followDashboard", true)
        followDashboard.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("followDashboard", on).apply()
            if (!on) pendingConfig = null
            refreshLink(force = true)
        }
        btnSwitchCam = findViewById(R.id.btnSwitchCam)
        stabilize = findViewById(R.id.stabilize)
        // The start screen passes the chosen mode; without it (e.g. restored task) keep the saved one.
        intent?.getStringExtra(EXTRA_MODE)?.let { prefs.edit().putString("camMode", it).apply() }
        role = CamMode.byKey(prefs.getString("camMode", null))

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
        setupTuning()
        setupModeAndQuality()
        setupSound()
        setupPinchZoom()

        setupDestination()
        setupSrtFields()
        findViewById<Button>(R.id.saveSrt).setOnClickListener {
            try {
                val settings = srtSettings()
                val error = settings.validate()
                if (error == null) {
                    saveSrtFields()
                    refreshLink()
                    toast("SRT settings saved for ${settings.camera}")
                } else toast(error)
            } catch (e: IllegalArgumentException) { toast(e.message ?: "Invalid SRT address") }
        }
        listOf(srtHost, srtPassword, srtPassphrase, srtLatency).forEach { field ->
            field.doAfterTextChanged { refreshLink() }
        }
        srtCamera.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { refreshLink(); refreshStartLabel() }
            override fun onNothingSelected(p: AdapterView<*>?) = refreshLink()
        }
        mode.adapter = ArrayAdapter(this, R.layout.spinner_item, Modes.all.map { "${it.label}  (#${it.id})" }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        mode.setSelection(Modes.indexOf(prefs.getInt("mode", Modes.DEFAULT_ID)))
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onModeChanged()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        btnStream.setOnClickListener { toggleStream() }
        refreshStartLabel()
        applySound()  // mute button text and colour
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
        // Notifications are optional (the streaming notification is hidden without it).
        val optional = if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        if (hasAll()) {
            setupStream()
            if (optional.isNotEmpty()) ActivityCompat.requestPermissions(this, optional, 2)
        } else ActivityCompat.requestPermissions(this, neededPermissions() + optional, 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasAll()) {
            setupStream()
            if (preview.holder.surface.isValid) startPreview()
            refreshLink()
        } else {
            toast("Camera, microphone and Bluetooth permissions are required")
        }
    }

    // ---------------------------------------------------------------- camera mode + resolution

    private fun modeOf(id: Int) = when (id) {
        R.id.modeFixed -> CamMode.FIXED
        R.id.modeReporter -> CamMode.REPORTER
        else -> CamMode.GIMBAL
    }

    private fun radioOf(m: CamMode) = when (m) {
        CamMode.FIXED -> R.id.modeFixed
        CamMode.REPORTER -> R.id.modeReporter
        CamMode.GIMBAL -> R.id.modeGimbal
    }

    private fun setupModeAndQuality() {
        camMode.check(radioOf(role))
        quality = VideoQuality.byId(prefs.getString("quality_${role.key}", prefs.getString("quality", null)), role.defaultQuality)
        hevc = prefs.getBoolean("hevc", false)
        setupPicture()
        codec.check(if (hevc) R.id.codecH265 else R.id.codecH264)
        camMode.setOnCheckedChangeListener { _, id -> changeMode(modeOf(id)) }
        codec.setOnCheckedChangeListener { _, id -> changeCodec(id == R.id.codecH265) }
        refreshResolutionLabels()
        resolution.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val q = VideoQuality.all[pos]
                if (q != quality) { remoteKbps = null; reconfigureVideo(q, hevc) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        btnSwitchCam.setOnClickListener {
            (stream?.videoSource as? Camera2Source)?.let { cam ->
                cam.switchCamera()
                zoom.reset()
                // The other camera has its own brightness range; the locks start open on it.
                preview.postDelayed({ exposureLock.isChecked = false; wbLock.isChecked = false; refreshExposureRange(); applyStabilization() }, 600)
            }
        }
        stabilize.isChecked = prefs.getBoolean("stabilize", true)
        stabilize.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("stabilize", on).apply()
            applyStabilization()
        }
        applyCameraMode(moveZoom = false)
    }

    private fun refreshResolutionLabels() {
        resolution.adapter = ArrayAdapter(this, R.layout.spinner_item, VideoQuality.all.map { it.label(hevc, fps) }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        resolution.setSelection(VideoQuality.all.indexOf(quality))
    }

    private fun changeMode(m: CamMode) {
        if (m == role) return
        // wantStream / isRecording: between connection attempts the stream is "not streaming"
        // while a recording keeps the encoders running.
        if (stream?.isStreaming == true || stream?.isRecording == true || wantStream) {
            toast("Stop the stream to change the camera mode")
            camMode.check(radioOf(role))
            return
        }
        saveSrtFields()  // keeps the camera slot of the old mode
        role = m
        prefs.edit().putString("camMode", m.key).apply()
        if (m != CamMode.GIMBAL) prefs.edit().putString(HomeActivity.KEY_PHONE_MODE, m.key).apply()
        if (m != CamMode.GIMBAL && gimbalState != GimbalBle.State.IDLE && gimbalState != GimbalBle.State.DISCONNECTED) {
            gimbal.disconnect()
            onState(GimbalBle.State.DISCONNECTED, "off (${m.key} mode)")
        }
        // Each mode has its own camera slot (e.g. reporter = cam5) and resolution.
        val slot = prefs.getString("srtCamera_${m.key}", m.defaultSlot)
        srtCamera.setSelection(StreamTarget.cameras.indexOf(slot).coerceAtLeast(0))
        val q = VideoQuality.byId(prefs.getString("quality_${m.key}", null), m.defaultQuality)
        // Reporter may have switched to the selfie camera: other modes always use the back camera.
        val cam = stream?.videoSource as? Camera2Source
        if (m != CamMode.REPORTER && cam != null && cam.getCameraFacing() == CameraHelper.Facing.FRONT) cam.switchCamera()
        // Frame rate and brightness are kept per mode too.
        val f = prefs.getInt("fps_${m.key}", Picture.DEFAULT_FPS)
        exposureIndex = prefs.getInt("exposure_${m.key}", 0)
        refreshExposureRange()
        if (q != quality || f != fps) reconfigureVideo(q, hevc, f) else applyCameraMode()
        refreshLink()
    }

    /**
     * Gimbal: gimbal panel, auto zoom per switch, home zoom 1x, no stabilisation (the gimbal does it).
     * Fixed: no gimbal, no auto zoom, saved framing (default widest = ultra-wide 0.6x), no stabilisation.
     * Reporter: handheld, home zoom 1x, pinch freely, front/back switch, stabilisation (default on).
     */
    private fun applyCameraMode(moveZoom: Boolean = true) {
        // Gimbal = "Chameleon gimbal" screen without the mode choice; fixed/reporter = "Phone camera"
        // with only those two. The dashboard may still switch modes remotely; the header follows.
        findViewById<TextView>(R.id.modeTitle).text = if (role == CamMode.GIMBAL) "Chameleon gimbal" else "Phone camera"
        val phone = if (role == CamMode.GIMBAL) View.GONE else View.VISIBLE
        camMode.visibility = phone
        findViewById<View>(R.id.camModeLabel).visibility = phone
        findViewById<View>(R.id.modeGimbal).visibility = View.GONE
        gimbalBox.visibility = if (role == CamMode.GIMBAL) View.VISIBLE else View.GONE
        findViewById<View>(R.id.gimbalButtons).visibility = gimbalBox.visibility
        findViewById<View>(R.id.tabGimbalBtn).visibility = gimbalBox.visibility
        if (role != CamMode.GIMBAL && currentTab == R.id.tabGimbal) showTab(R.id.tabLive)
        reporterBox.visibility = if (role == CamMode.REPORTER) View.VISIBLE else View.GONE
        zoom.home = if (role == CamMode.FIXED) prefs.getFloat("fixedZoom", 0f) else 1f
        zoom.enabled = role == CamMode.GIMBAL && autoZoomSwitch.isChecked
        if (moveZoom || role == CamMode.FIXED) zoom.reset()
        applyStabilization()
        showZoomRow()
    }

    private fun applyStabilization() {
        val cam = stream?.videoSource as? Camera2Source ?: return
        if (!cam.isRunning()) return
        try {
            if (role == CamMode.REPORTER && stabilize.isChecked) {
                if (!cam.enableOpticalVideoStabilization()) cam.enableVideoStabilization()
            } else {
                cam.disableOpticalVideoStabilization()
                cam.disableVideoStabilization()
            }
        } catch (e: Exception) {
            android.util.Log.w("Chamelcon", "stabilisation", e)
        }
        applyPicture()
    }

    // ---------------------------------------------------------------- picture: frame rate, brightness, locks

    /** The camera in use (the back camera before one is open). */
    private fun cameraInfo(): android.hardware.camera2.CameraCharacteristics? = runCatching {
        val cm = getSystemService(CAMERA_SERVICE) as android.hardware.camera2.CameraManager
        val open = (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.let { runCatching { it.getCurrentCameraId() }.getOrNull() }
        val id = open ?: cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull()
        id?.let(cm::getCameraCharacteristics)
    }.getOrNull()

    /** Frame rates the camera holds steadily at resolution [q]. */
    private fun fpsChoicesFor(q: VideoQuality): List<Int> {
        val c = cameraInfo() ?: return listOf(Picture.DEFAULT_FPS)
        val ranges = c.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower to it.upper }.orEmpty()
        val frameNs = runCatching {
            c.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputMinFrameDuration(android.graphics.SurfaceTexture::class.java, android.util.Size(q.width, q.height))
        }.getOrNull() ?: 0L
        val maxAtSize = if (frameNs > 0) Math.round(1e9 / frameNs).toInt() else Picture.DEFAULT_FPS
        return Picture.fpsChoices(ranges, maxAtSize)
    }

    private fun setupPicture() {
        val fpsBox = findViewById<LinearLayout>(R.id.fpsBox)
        val pictureBox = findViewById<LinearLayout>(R.id.pictureBox)
        fun caption(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(android.graphics.Color.parseColor("#BBBBBB")) }
        fun box(t: String) = android.widget.CheckBox(this).apply { text = t; setTextColor(android.graphics.Color.WHITE); textSize = 13f }
        fpsSpinner = Spinner(this).apply { backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }
        exposureLabel = TextView(this).apply { textSize = 13f; setTextColor(android.graphics.Color.WHITE) }
        exposureBar = android.widget.SeekBar(this)
        exposureLock = box("Lock exposure")
        wbLock = box("Lock white balance")
        fpsBox.addView(caption("Frames per second"))
        fpsBox.addView(fpsSpinner)
        pictureBox.addView(exposureLabel)
        pictureBox.addView(exposureBar)
        pictureBox.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(exposureLock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(wbLock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })

        fps = prefs.getInt("fps_${role.key}", Picture.DEFAULT_FPS)
        refreshFpsChoices()
        fpsSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val f = fpsChoices.getOrNull(pos) ?: return
                if (f != fps && !reconfigureVideo(quality, hevc, f)) fpsSpinner.setSelection(fpsChoices.indexOf(fps).coerceAtLeast(0))
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        exposureIndex = prefs.getInt("exposure_${role.key}", 0)
        refreshExposureRange()
        exposureBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: android.widget.SeekBar, position: Int, fromUser: Boolean) {
                if (!fromUser) return
                exposureIndex = position + exposureMin
                prefs.edit().putInt("exposure_${role.key}", exposureIndex).apply()
                showExposure()
                applyPicture()
            }
            override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
        })
        // The locks are never saved: after a restart the camera sets itself to the light again.
        exposureLock.setOnClickListener { applyPicture() }
        wbLock.setOnClickListener { applyPicture() }
    }

    /** The frame rates for the current resolution and camera; the chosen one falls back to 30 when it is gone. */
    private fun refreshFpsChoices() {
        fpsChoices = fpsChoicesFor(quality)
        fps = Picture.fps(fps, fpsChoices)
        fpsSpinner.adapter = ArrayAdapter(this, R.layout.spinner_item, fpsChoices.map { if (it == Picture.DEFAULT_FPS) "$it" else "$it  (smoother, needs more data)" }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        fpsSpinner.setSelection(fpsChoices.indexOf(fps).coerceAtLeast(0))
    }

    private fun refreshExposureRange() {
        val c = cameraInfo()
        val range = c?.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        exposureStepEv = c?.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val min = range?.lower ?: 0; val max = range?.upper ?: 0
        exposureMin = min
        exposureIndex = Picture.exposure(exposureIndex, min, max)
        exposureBar.max = (max - min).coerceAtLeast(0)
        exposureBar.progress = exposureIndex - min
        exposureBar.isEnabled = max > min
        showExposure()
    }

    private fun showExposure() {
        exposureLabel.text = if (exposureBar.isEnabled) "Brightness: ${Picture.evText(exposureIndex, exposureStepEv)}" else "Brightness: this camera has no setting"
    }

    /** Sends brightness and the two locks to the running camera (again after every camera start). */
    private fun applyPicture() {
        if (!::exposureLock.isInitialized) return
        val cam = stream?.videoSource as? Camera2Source ?: return
        if (!cam.isRunning()) return
        try {
            if (exposureBar.isEnabled) cam.setExposure(exposureIndex)
            if (exposureLock.isChecked) {
                if (!cam.enableExposureLock()) { exposureLock.isChecked = false; toast("This camera cannot lock the exposure") }
            } else cam.disableExposureLock()
            if (wbLock.isChecked) {
                if (!cam.enableWhiteBalanceLock()) { wbLock.isChecked = false; toast("This camera cannot lock the white balance") }
            } else cam.disableWhiteBalanceLock()
        } catch (e: Exception) {
            android.util.Log.w("Chamelcon", "picture settings", e)
        }
    }

    private fun changeCodec(h265: Boolean) {
        if (h265 == hevc) return
        if (!reconfigureVideo(quality, h265)) codec.check(if (hevc) R.id.codecH265 else R.id.codecH264)
    }

    /** New resolution, codec and/or frame rate; only while not streaming. Returns false if refused/failed. */
    private fun reconfigureVideo(q: VideoQuality, h265: Boolean, wantFps: Int = fps): Boolean {
        val s = stream
        if (s != null && (s.isStreaming || s.isRecording || wantStream)) {
            toast("Stop the stream to change resolution, codec or frame rate")
            resolution.setSelection(VideoQuality.all.indexOf(quality))
            return false
        }
        val oldQ = quality
        val oldHevc = hevc
        val oldFps = fps
        quality = q
        hevc = h265
        // A frame rate the camera does not hold at the new resolution goes back to 30.
        fps = Picture.fps(wantFps, fpsChoicesFor(q))
        var ok = true
        if (s != null) {
            val wasPreview = s.isOnPreview
            if (wasPreview) s.stopPreview()
            if (!prepareVideo(s)) {
                ok = false
                toast("${q.height}p ${if (h265) "H.265" else "H.264"} is not supported by this phone")
                quality = oldQ
                hevc = oldHevc
                fps = oldFps
                prepareVideo(s)
            }
            if (wasPreview && preview.holder.surface.isValid) startPreview()
        }
        prefs.edit().putString("quality_${role.key}", quality.id).putBoolean("hevc", hevc).putInt("fps_${role.key}", fps).apply()
        refreshFpsChoices()
        if (hevc != oldHevc || fps != oldFps || !ok) refreshResolutionLabels() else resolution.setSelection(VideoQuality.all.indexOf(quality))
        applyCameraMode()
        return ok
    }

    /** Dashboard bitrate (scaled for H.265 like the built-in table) or the resolution's default. */
    private fun videoBitrate(q: VideoQuality = quality, kbps: Int? = remoteKbps): Int =
        kbps?.let { k -> if (hevc) (k * 1000L * q.h265 / q.h264).toInt() else k * 1000 } ?: q.bitrate(hevc, fps)

    private fun prepareVideo(s: GenericStream): Boolean = try {
        s.setVideoCodec(if (hevc) com.pedro.common.VideoCodec.H265 else com.pedro.common.VideoCodec.H264)
        s.prepareVideo(width = quality.width, height = quality.height, bitrate = videoBitrate(),
            fps = fps, iFrameInterval = 1, rotation = CameraHelper.getCameraOrientation(this))
    } catch (e: IllegalArgumentException) {
        android.util.Log.w("Chamelcon", "prepareVideo ${quality.id} failed", e)
        false
    } catch (e: IllegalStateException) {  // encoders still running (stream or recording)
        android.util.Log.w("Chamelcon", "prepareVideo ${quality.id} refused", e)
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
        s.getStreamClient().setReTries(ENDLESS_RETRIES)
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
        applySound()
    }

    // ---------------------------------------------------------------- sound

    private fun setupSound() {
        btnMute = findViewById(R.id.btnMute)
        microphone = findViewById(R.id.microphone)
        btnMute.setOnClickListener {
            muted = !muted
            applySound()
            toast(if (muted) "Sound off: viewers and the recording get silence" else "Sound on")
        }
        microphone.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val key = mics.getOrNull(pos)?.key ?: return
                // Only a choice by hand is saved: the list also falls back to "Automatic" by
                // itself while the saved microphone is unplugged, and that must not erase it.
                if (key == Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)) return
                prefs.edit().putString("mic", key).apply()
                applySound()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        refreshMics()
        // A microphone plugged in or pulled out in the middle of a stream.
        micCallback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) { refreshMics(); applySound() }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) { refreshMics(); applySound() }
        }.also { (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).registerAudioDeviceCallback(it, null) }
    }

    private fun refreshMics() {
        mics = Mics.available(this)
        microphone.adapter = ArrayAdapter(this, R.layout.spinner_item, mics.map { it.label }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        val chosen = Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)
        microphone.setSelection(mics.indexOfFirst { it.key == chosen }.coerceAtLeast(0))
    }

    /** Puts the mute state and the chosen microphone onto the running audio input, and shows them. */
    private fun applySound() {
        (stream?.audioSource as? MicrophoneSource)?.let { mic ->
            if (muted) mic.mute() else mic.unMute()
            val chosen = Mics.choose(prefs.getString("mic", Mics.DEFAULT), mics)
            // null = Android's own choice again
            runCatching { mic.setPreferredDevice(Mics.device(this, chosen)) }
        }
        btnMute.text = if (muted) "Sound OFF" else "Mute"
        tint(btnMute, if (muted) 0xFFC62828.toInt() else null)
        liveBadge.text = if (muted) "● SENDING · NO SOUND" else "● SENDING"
    }

    private fun startPreview() {
        val s = stream ?: return
        if (!s.isOnPreview) {
            s.startPreview(preview)
            preview.postDelayed({ if (fixedMode) zoom.reset(); applyStabilization() }, 600)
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
        foreground = false
        refreshLink()
        cloudHandler.removeCallbacks(cloudTick)
        // a typed stream key and the choice Control Center/platform must survive leaving the screen
        if (::destination.isInitialized) destination.save()
        wasStopped = true
    }

    /** With the foreground service the camera normally stays open: only a closed one is replaced. */
    private fun cameraNeedsRecovery(): Boolean {
        if (!wantStream && !recordOnly) return true
        val cam = stream?.videoSource as? Camera2Source ?: return false
        return !cam.isRunning()
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        refreshLink()
        cloudHandler.removeCallbacks(cloudTick); cloudHandler.post(cloudTick)
        if (wasStopped) {
            wasStopped = false
            if (cameraNeedsRecovery()) recoverCamera()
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
            preview.postDelayed({ applyStabilization() }, 600)   // stabilisation, brightness and locks again
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("Chamelcon", "camera recovery failed", e)
        }
    }

    private fun toggleStream() {
        val s = stream ?: return requestPermissionsIfNeeded()
        if (recordOnly) { stopRecordOnly(); return }
        if (wantStream || s.isStreaming) {
            stopStreaming("Stream: stopped")
            return
        }
        val target = try { streamTarget() } catch (ex: IllegalArgumentException) {
            toast(ex.message ?: "Invalid stream address")
            return
        } ?: return
        if (target == Destination.RECORD_ONLY) { startRecordOnly(s); return }
        saveSrtFields()
        startPreview()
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
        resolution.isEnabled = false
        setStreamUi(true, "Stream: connecting to ${Destination.display(target)}…")
        // Keeps camera, microphone and network alive in the background and with the screen off.
        StreamService.show(this, "Connecting to ${shortTarget()}…")
        startRecording(s, recordOnly = false)
        refreshLink()
    }

    private fun configureClient(s: GenericStream) {
        s.getStreamClient().setReTries(ENDLESS_RETRIES)
        // SRT runs over UDP: without this a laptop that silently disappeared is never noticed.
        if (currentTarget.startsWith("srt://", ignoreCase = true)) s.getStreamClient().setCheckServerAlive(true)
    }

    private fun stopStreaming(text: String) {
        wantStream = false
        retryHandler.removeCallbacksAndMessages(null)
        stream?.let { if (it.isStreaming) { it.stopStream(); stoppedAt = android.os.SystemClock.elapsedRealtime() } }
        stopRecording()
        StreamService.stop(this)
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
        StreamService.show(this, "Reconnecting to ${shortTarget()} (attempt $attempts)")
    }

    /** RootEncoder sometimes never opens the SRT socket and stays at "connecting" without any
     *  callback; then stop and start over. */
    private val watchdog = Runnable {
        val s = stream
        if (!wantStream || connected || s == null) return@Runnable
        attempts++
        android.util.Log.w("Chamelcon", "no connection after ${CONNECT_TIMEOUT_MS / 1000} s: fresh start")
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

    // ---------------------------------------------------------------- destination + recording

    /** YouTube / Facebook / Twitch / URL picker in place of the plain URL field. */
    private fun setupDestination() {
        // One list: Matchday Control Center (the SRT fields of the layout) or a platform / URL / record only.
        val sendToBox = findViewById<LinearLayout>(R.id.sendToBox)
        sendToBox.removeView(srtBox)
        destination = DestinationPicker(this, prefs, "main", srtBox, "protocol")
        destination.onChange = { refreshLink(); refreshStartLabel() }
        sendToBox.addView(destination.view)
        val recordBox = findViewById<LinearLayout>(R.id.recordBox)
        val ui = de.xbg.chamelcon.falcon.FalconUi(this)
        cloudRecord = android.widget.CheckBox(this).apply {
            text = "Also record to the cloud"; setTextColor(android.graphics.Color.WHITE); textSize = 13f
            // Taps only: a checked-change listener would also fire when refreshCloudSummary() sets the box.
            setOnClickListener {
                val c = de.xbg.chamelcon.cloud.CloudConfig.setEnabled(this@MainActivity, isChecked)
                if (isChecked && !c.ready) de.xbg.chamelcon.cloud.CloudActivity.open(this@MainActivity)
                refreshCloudSummary()
            }
        }
        phoneRecord = android.widget.CheckBox(this).apply {
            text = "Also record to the phone"; setTextColor(android.graphics.Color.WHITE); textSize = 13f
            isChecked = de.xbg.chamelcon.cloud.PhoneRecording.wanted(this@MainActivity)
            setOnClickListener {
                de.xbg.chamelcon.cloud.PhoneRecording.setWanted(this@MainActivity, isChecked)
                if (recording != null) toast("Applies to the next recording")
                refreshCloudSummary()
            }
        }
        cloudSummary = ui.note("")
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cloudRecord, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.button("Cloud …") { de.xbg.chamelcon.cloud.CloudActivity.open(this@MainActivity) })
        }
        recordBox.addView(phoneRecord)
        recordBox.addView(row)
        recordBox.addView(cloudSummary)
        refreshCloudSummary()
    }

    private fun refreshCloudSummary() {
        if (!::cloudRecord.isInitialized) return
        val c = de.xbg.chamelcon.cloud.CloudConfig.load(this)
        if (cloudRecord.isChecked != c.enabled) cloudRecord.isChecked = c.enabled
        val uploads = de.xbg.chamelcon.cloud.CloudUploads.statusLine(this)
        cloudSummary.text = (recording?.let { "Recording: ${it.summary}" } ?: listOfNotNull(
            de.xbg.chamelcon.cloud.PhoneRecording.summary(this).takeIf { phoneRecord.isChecked },
            de.xbg.chamelcon.cloud.CloudActivity.summary(this)).joinToString("\n")) +
            (uploads?.let { "\n$it" } ?: "")
        cloudSummary.setTextColor(android.graphics.Color.parseColor(if (uploads?.startsWith("⚠") == true) "#FFB74D" else "#9E9E9E"))
    }

    /** Keeps the recording and upload line current while the screen is visible. */
    private val cloudTick = object : Runnable {
        override fun run() { refreshCloudSummary(); cloudHandler.postDelayed(this, 3000) }
    }
    private val cloudHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Record only: the camera is recorded to the phone, for the cloud or both; nothing is sent live. */
    private fun startRecordOnly(s: GenericStream) {
        saveSrtFields()
        startPreview()
        startRecording(s, recordOnly = true)
        val r = recording ?: return  // could not start; a toast said why
        recordOnly = true
        resolution.isEnabled = false
        setStreamUi(true, "Recording to ${r.targets.label()} (no live stream)")
        StreamService.show(this, "Recording to ${r.targets.label()}")
    }

    private fun stopRecordOnly() {
        recordOnly = false
        stopRecording()
        StreamService.stop(this)
        setStreamUi(false, "Stream: off")
    }

    /** Records the stream's encoded frames (no second encoder) where the switches say. */
    private fun startRecording(s: GenericStream, recordOnly: Boolean) {
        if (recording != null) return
        val targets = de.xbg.chamelcon.cloud.Recording.targets(this, recordOnly)
        if (!targets.any) return
        try {
            val r = de.xbg.chamelcon.cloud.Recording(this, role.key, expectAudio = true, targets) { msg -> runOnUiThread { toast(msg); refreshCloudSummary() } }
            if (!s.isRecording) s.setRecordController(recordController)
            recordController.recording = r
            s.startRecord(r.name, null, object : com.pedro.library.base.recording.RecordController.Listener {
                override fun onStatusChange(status: com.pedro.library.base.recording.RecordController.Status) {}
            })
            recording = r
        } catch (e: Exception) {
            android.util.Log.w("Chamelcon", "recording", e)
            recordController.recording?.stop(); recordController.recording = null
            toast("The recording could not start: ${e.message}")
        }
        refreshCloudSummary()
    }

    private fun stopRecording() {
        val r = recording ?: return
        recording = null
        stream?.let { if (it.isRecording) it.stopRecord() }
        r.stop()  // no-op when stopRecord() already did it
        if (r.targets.phone) toast("Recording saved on the phone: ${de.xbg.chamelcon.cloud.PhoneRecording.place(this)}")
        refreshCloudSummary()
    }

    private fun shortTarget(): String = StreamTarget.parseSrt(currentTarget)?.let { "${it.camera} @ ${it.host}" }
        ?: Destination.display(currentTarget)

    /** Tally from broadcast-control: frame + badge, short vibration when going on air. */
    private fun showTally(t: String?) {
        val before = tally
        tally = t
        val (color, label) = when (t) {
            "live" -> 0xFFE53935.toInt() to "● ON AIR"
            "secondary" -> 0xFFE53935.toInt() to "● ON AIR · inset"
            "returning" -> 0xFFFB8C00.toInt() to "NEXT · after replay"
            "selected" -> 0xFF43A047.toInt() to "PROGRAM · not live"
            else -> 0 to ""
        }
        if (label.isEmpty()) {
            tallyFrame.visibility = View.GONE
            tallyBadge.visibility = View.GONE
        } else {
            tallyFrame.background = android.graphics.drawable.GradientDrawable().apply {
                setStroke((10 * resources.displayMetrics.density).toInt(), color)
            }
            tallyFrame.visibility = View.VISIBLE
            tallyBadge.text = label
            tallyBadge.setBackgroundColor(color)
            tallyBadge.visibility = View.VISIBLE
        }
        val onAir = t == "live" || t == "secondary"
        if (onAir && before != "live" && before != "secondary") vibrate()
        if (wantStream) StreamService.show(this, (if (label.isNotEmpty()) "$label · " else "") + "streaming ${shortTarget()}")
    }

    private fun vibrate() {
        try {
            val v = if (Build.VERSION.SDK_INT >= 31)
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") (getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator)
            // As a communication request (like an incoming internet call). Tested on MIUI:
            // TOUCH and NOTIFICATION vibrations were off in the phone's settings
            // (IGNORED_FOR_SETTINGS), ALARM was cancelled for normal apps (CANCELLED_BY_APP_OPS).
            val effect = android.os.VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 250), -1)
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_COMMUNICATION_REQUEST))
            } else if (Build.VERSION.SDK_INT >= 26) {
                @Suppress("DEPRECATION")
                v.vibrate(effect, android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST).build())
            } else @Suppress("DEPRECATION") v.vibrate(250)
        } catch (e: Exception) {
            android.util.Log.w("Chamelcon", "vibrate", e)
        }
    }

    /** Matchday Control Center is chosen under Send to. */
    private val useSrt get() = if (::destination.isInitialized) destination.isMatchday else prefs.getString("protocol", "srt") == "srt"

    private fun setupSrtFields() {
        srtCamera.adapter = ArrayAdapter(this, R.layout.spinner_item,
            StreamTarget.cameras.map { if (it == "cam5" || it == "cam6") "$it (reporter)" else it }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        srtHost.setText(prefs.getString("srtHost", ""))
        srtCamera.setSelection(StreamTarget.cameras.indexOf(
            prefs.getString("srtCamera_${role.key}", prefs.getString("srtCamera", role.defaultSlot))).coerceAtLeast(0))
        srtLatency.setText(prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS).toString())
        srtPassphrase.setText(prefs.getString("srtPassphrase", ""))
        srtPassword.setText(prefs.getString("srtPassword", ""))
        // Pasting a full srt:// link (e.g. "Copy link" in broadcast-control) fills all SRT fields.
        srtHost.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                srtHost.error = null
                val parsed = try { StreamTarget.parseSrt(e?.toString() ?: "") } catch (ex: IllegalArgumentException) {
                    srtHost.error = ex.message
                    return
                } ?: return
                fillSrt(parsed)
            }
        })
    }

    private fun fillSrt(t: StreamTarget.Srt) {
        val address = if (t.host.contains(':')) "[${t.host}]" else t.host
        val host = if (t.port == StreamTarget.SRT_PORT) address else "$address:${t.port}"
        srtHost.setText(host)
        StreamTarget.cameras.indexOf(t.camera).takeIf { it >= 0 }?.let { srtCamera.setSelection(it) }
        srtLatency.setText(t.latencyMs.toString())
        srtPassphrase.setText(t.passphrase)
        srtPassword.setText(t.cameraPassword)
        toast("SRT link imported: ${t.camera} @ $host")
    }

    private fun srtSettings(): StreamTarget.Srt {
        val hostText = srtHost.text.toString().trim()
        val (host, port) = StreamTarget.address(hostText)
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
        val target = destination.target() ?: run { toast(destination.problem()); return null }
        if (target == Destination.RECORD_ONLY) return target  // MP4 takes H.264 and H.265
        // Facebook and Twitch take up to 1080p; at 1080p the app's bitrate is within their limit.
        Destination.platformOf(target)?.takeIf { it.maxHeight in 1 until quality.height }?.let { p ->
            toast("${p.label} takes up to ${p.maxHeight}p: choose ${p.maxHeight}p or less under Resolution")
            return null
        }
        Destination.platformOf(target)?.takeIf { it.maxBitrate in 1 until videoBitrate() }?.let { p ->
            toast("${p.label} takes up to %.0f Mbit/s: choose 30 frames per second or a lower resolution".format(p.maxBitrate / 1e6))
            return null
        }
        if (hevc && !target.startsWith("srt://", ignoreCase = true)) {
            toast("${destination.selected.label} needs H.264: switch the codec from H.265 to H.264")
            return null
        }
        return target
    }

    private fun saveSrtFields() {
        destination.save()
        prefs.edit()
            .putString("srtHost", srtHost.text.toString().trim())
            .putString("srtCamera_${role.key}", StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)])
            .putInt("srtLatency", srtLatency.text.toString().toIntOrNull() ?: StreamTarget.DEFAULT_LATENCY_MS)
            .putString("srtPassphrase", srtPassphrase.text.toString().trim())
            .putString("srtPassword", srtPassword.text.toString().trim())
            .apply()
    }

    private fun validSrtFields() = if (useSrt) runCatching { srtSettings() }.getOrNull()
        ?.takeIf { it.validate() == null } else null

    private fun savedModeTarget() = validSrtFields()?.takeIf {
        srtHost.text.toString().trim() == prefs.getString("srtHost", "")
            && it.camera == prefs.getString("srtCamera_${role.key}", prefs.getString("srtCamera", role.defaultSlot))
            && it.cameraPassword == prefs.getString("srtPassword", "") && it.passphrase == prefs.getString("srtPassphrase", "")
            && it.latencyMs == prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS)
    }

    private fun controlEnabled() = role == CamMode.GIMBAL && followDashboard.isChecked && useSrt &&
        hasAll() && (wantStream || foreground)

    private fun linkTarget(): StreamTarget.Srt? = when {
        wantStream -> StreamTarget.parseSrt(currentTarget)
        controlEnabled() -> savedModeTarget()
        else -> null
    }

    private fun refreshLink(force: Boolean = false) {
        val t = linkTarget()
        if (!force && t == linkedTarget) return
        linkedTarget = t
        link?.stop()
        link = null
        pendingConfig = null
        if (tally != null) showTally(null)
        if (t == null) return
        link = CameraLink(this, t.host, t.camera, t.cameraPassword,
            snapshot = {
                val cam = (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }
                val range = try { cam?.getZoomRange() } catch (e: Exception) { null }
                // While gliding report where the zoom is going, not where it happens to be.
                val z = cam?.let { (zoom.goal ?: it.getZoom()).let { g -> if (range != null) g.coerceIn(range.lower, range.upper) else g } }
                CameraLink.Snapshot(z, range?.lower, range?.upper, role.key, remoteZoomAllowed(), changedSettings(),
                    if (controlEnabled()) controlState() else null)
            },
            onAction = { action ->
                if (controlEnabled() && linkTarget() == t) runDashboardAction(action)
                else "Dashboard control is unavailable on this phone"
            },
            onSettingsDelivered = { sent -> prefs.edit().putString("syncedSettings", sent).apply() },
            onZoom = { z -> applyRemoteZoom(z) },
            onDashboard = { currentTally, config ->
                if (currentTally != tally) showTally(currentTally)
                if (followDashboard.isChecked) {
                    if (config != null) pendingConfig = config
                    applyPendingConfig()
                }
            }).also { it.start() }
    }

    /**
     * Settings from the dashboard's Cams tab (mount -> mode, quality -> resolution + bitrate,
     * SRT latency). A bitrate change is applied on the fly; mode, resolution or latency need a
     * short stream restart, which waits while this camera is on air. The camera slot stays.
     */
    private fun applyPendingConfig() {
        val c = pendingConfig ?: return
        if (!followDashboard.isChecked) { pendingConfig = null; return }
        val q = VideoQuality.all.firstOrNull { it.width == c.width && it.height == c.height }
        if (q == null) {
            pendingConfig = null
            toast("Dashboard asks for ${c.width}×${c.height}: not offered by this app")
            return
        }
        if (c.fps != fps) android.util.Log.i("Chamelcon", "dashboard fps ${c.fps} ignored (the frame rate is set in the app: $fps)")
        val latencyChange = useSrt && (srtLatency.text.toString().toIntOrNull() ?: -1) != c.latencyMs
        val restart = c.mode != role || q != quality || latencyChange
        val s = stream
        if (!restart) {
            pendingConfig = null
            val bps = videoBitrate(q, c.kbps)
            val changed = bps != videoBitrate()
            remoteKbps = c.kbps
            if (changed && s != null) {
                if (s.isStreaming || s.isRecording) s.setVideoBitrateOnFly(bps) else reconfigureVideo(quality, hevc)
                toast("Dashboard: %.1f Mbit/s".format(bps / 1_000_000.0))
            }
            markSynced()
            return
        }
        if (c == failedConfig) { pendingConfig = null; markSynced(); return }
        if (!dashboardRestartAllowed(tally)) {
            streamStatus.text = "Stream: dashboard settings pending until this camera is confirmed off air"
            return
        }
        pendingConfig = null
        val wasStreaming = wantStream
        if (wasStreaming) stopStreaming("Stream: applying dashboard settings…")
        remoteKbps = c.kbps
        if (c.mode != role) {
            // Keep the camera slot: the dashboard set up this slot, not the mode's usual one.
            prefs.edit().putString("srtCamera_${c.mode.key}",
                StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)]).apply()
            camMode.check(radioOf(c.mode))     // -> changeMode (stream is stopped now)
        }
        if (!reconfigureVideo(q, hevc)) failedConfig = c
        if (latencyChange) srtLatency.setText(c.latencyMs.toString())
        saveSrtFields()
        markSynced()
        refreshLink()
        val gimbalHint = if (role == CamMode.GIMBAL && gimbalState != GimbalBle.State.READY) " — connect the gimbal" else ""
        toast("Dashboard settings: ${role.key} · ${quality.height}p · %.1f Mbit/s · ${c.latencyMs} ms$gimbalHint"
            .format(videoBitrate() / 1_000_000.0))
        if (wasStreaming) toggleStream()
    }

    /** Mode, resolution, bitrate (H.264 scale, like the dashboard) and latency as set in the app. */
    private fun currentSettings(): String = org.json.JSONObject()
        .put("mode", role.key).put("width", quality.width).put("height", quality.height)
        .put("kbps", remoteKbps ?: (quality.h264 / 1000))
        .put("latency_ms", srtLatency.text.toString().toIntOrNull() ?: StreamTarget.DEFAULT_LATENCY_MS)
        .toString()

    /**
     * Settings changed in the app since they last matched the dashboard, for the server to take
     * over (last change wins). Never on the very first contact: then the dashboard decides.
     */
    private fun changedSettings(): String? {
        if (!followDashboard.isChecked) return null
        val synced = prefs.getString("syncedSettings", null) ?: return null
        return currentSettings().takeIf { it != synced }
    }

    private fun markSynced() = prefs.edit().putString("syncedSettings", currentSettings()).apply()

    /** Gimbal mode with auto zoom: the gimbal decides, the operator cannot zoom. */
    private fun remoteZoomAllowed() = role != CamMode.GIMBAL || !autoZoomSwitch.isChecked

    private fun applyRemoteZoom(z: Float) {
        if (!remoteZoomAllowed()) return
        zoom.home = z
        if (role == CamMode.FIXED) prefs.edit().putFloat("fixedZoom", z).apply()
        zoom.reset()   // glides to the new zoom (0.02 per 20 ms)
        zoomText = "zoom %.2fx (remote)".format(z)
        refreshInfo()
    }

    private fun setStreamUi(on: Boolean, text: String) {
        streaming = on
        refreshStartLabel()
        if (!on) refreshLink()
        refreshCloudSummary()
        resolution.isEnabled = !on
        streamStatus.text = text
        liveBadge.visibility = if (on && text.startsWith("Stream: live")) View.VISIBLE else View.GONE
    }

    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() = runOnUiThread {
        if (!wantStream) return@runOnUiThread
        connected = true
        retryHandler.removeCallbacks(watchdog)
        attempts = 0
        stream?.getStreamClient()?.setReTries(ENDLESS_RETRIES)
        setStreamUi(true, "Stream: live")
        StreamService.show(this, "Streaming ${shortTarget()}")
    }
    override fun onConnectionFailed(reason: String) = runOnUiThread { reconnect(reason) }
    override fun onDisconnect() = runOnUiThread {
        // Also called by our own restart; only a stop the user wanted ends the stream.
        if (!wantStream && stream?.isStreaming != true) setStreamUi(false, "Stream: disconnected")
    }
    override fun onAuthError() = runOnUiThread { stopStreaming("Stream: authentication error (check password/passphrase)") }
    override fun onAuthSuccess() {}
    override fun onNewBitrate(bitrate: Long) = runOnUiThread {
        if (stream?.isStreaming == true) streamStatus.text =
            "Stream: live · ${quality.height}p ${if (hevc) "H.265" else "H.264"} · %.1f Mbit/s".format(bitrate / 1_000_000.0)
    }

    // ---------------------------------------------------------------- gimbal

    private fun controlState() = CameraLink.ControlState(
        stream = if (!wantStream) "stopped" else if (connected) "live" else "connecting",
        gimbal = when (gimbalState) {
            GimbalBle.State.READY -> "ready"
            GimbalBle.State.CONNECTING, GimbalBle.State.SCANNING -> "connecting"
            else -> "disconnected"
        },
        tracking = tracking, gimbalError = gimbalError
    )

    private fun runDashboardAction(action: String): String? {
        val state = controlState()
        when (action) {
            "start_stream" -> if (!wantStream) {
                if (!foreground || !preview.holder.surface.isValid) return "Open the phone preview to start streaming"
                toggleStream()
                if (!wantStream) return "Check the phone’s stream settings"
            }
            "stop_stream" -> if (wantStream) stopStreaming("Stream: stopped from dashboard")
            "connect_gimbal" -> if (state.gimbal == "disconnected") {
                gimbal.connect()
                if (controlState().gimbal == "disconnected") return gimbalStatus.text.toString()
            }
            "disconnect_gimbal" -> if (state.gimbal != "disconnected") toggleGimbal()
            "start_tracking", "stop_tracking" -> {
                if (!gimbal.isReady) return "Connect the gimbal first"
                if (tracking != (action == "start_tracking")) toggleTracking()
            }
            else -> return "Unknown dashboard command"
        }
        return null
    }

    private fun toggleGimbal() {
        if (!hasAll()) return requestPermissionsIfNeeded()
        if (gimbalState == GimbalBle.State.READY || gimbalState == GimbalBle.State.SCANNING ||
            gimbalState == GimbalBle.State.CONNECTING) {
            gimbal.disconnect()
            onState(GimbalBle.State.DISCONNECTED, "disconnected")
        } else {
            gimbal.connect()
        }
    }

    /** Sliders for the gimbal's rotation range and turning speed, under the auto zoom switch. */
    private fun setupTuning() {
        gimbalRange = Tuning.range(prefs.getInt("gimbalRange", Tuning.CHAMELEON_RANGE_DEFAULT))
        gimbalSpeed = Tuning.speed(prefs.getInt("gimbalSpeed", Tuning.CHAMELEON_SPEED_DEFAULT))
        val ui = de.xbg.chamelcon.falcon.FalconUi(this)
        var at = gimbalBox.indexOfChild(autoZoomSwitch) + 1
        fun slider(limits: IntRange, step: Int, value: Int, text: (Int) -> String, changed: (Int) -> Unit) {
            val label = TextView(this).apply { textSize = 13f; setTextColor(android.graphics.Color.WHITE); this.text = text(value) }
            val bar = android.widget.SeekBar(this).apply {
                max = Tuning.steps(limits, step)
                progress = Tuning.toStep(value, limits, step)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: android.widget.SeekBar, position: Int, fromUser: Boolean) {
                        if (fromUser) label.text = text(Tuning.fromStep(position, limits, step))
                    }
                    override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(b: android.widget.SeekBar) = changed(Tuning.fromStep(b.progress, limits, step))
                })
            }
            gimbalBox.addView(label, at++)
            gimbalBox.addView(bar, at++)
        }
        slider(Tuning.CHAMELEON_RANGE, Tuning.RANGE_STEP, gimbalRange, { "Rotation range: ${Tuning.rangeText(it)}" }) {
            gimbalRange = it; prefs.edit().putInt("gimbalRange", it).apply(); sendTuning()
        }
        slider(Tuning.CHAMELEON_SPEED, Tuning.SPEED_STEP, gimbalSpeed, { "Turning speed: ${Tuning.speedText(it)}" }) {
            gimbalSpeed = it; prefs.edit().putInt("gimbalSpeed", it).apply(); sendTuning()
        }
        gimbalBox.addView(ui.note("How far the gimbal turns to the sides and how quickly it follows. A smaller range keeps the camera on the pitch; a lower speed gives a calmer picture."), at)
    }

    /** New values go to the gimbal at once when it is connected, otherwise with the next tracking start. */
    private fun sendTuning() {
        if (gimbal.isReady) gimbal.send(Protocol.sdkConfig(gimbalSpeed, gimbalRange))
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
        gimbal.send(Protocol.sdkConfig(gimbalSpeed, gimbalRange))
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
        gimbalError = detail.takeIf { state == GimbalBle.State.DISCONNECTED && it != "disconnected" }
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
        if (::zoomLabel.isInitialized && ::zoom.isInitialized) {
            val z = currentZoom()
            val range = zoomRange()
            zoomLabel.text = if (z == null) "Zoom" else "Zoom %.2fx".format(z) +
                (if (range != null && z <= range.lower + 0.01f) " (widest)" else "")
        }
    }

    /** W / − / + in the top bar: manual zoom whenever the gimbal does not zoom (fixed, reporter,
     *  gimbal with auto zoom off). In fixed mode the zoom is the camera's saved framing. */
    private fun setupZoomButtons() {
        findViewById<Button>(R.id.zoomWide).setOnClickListener { zoomRange()?.let { setManualZoom(it.lower) } }
        findViewById<Button>(R.id.zoomOut).setOnClickListener { stepZoom(1 / ZOOM_STEP) }
        findViewById<Button>(R.id.zoomIn).setOnClickListener { stepZoom(ZOOM_STEP) }
    }

    private fun zoomRange() = try { (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.getZoomRange() } catch (e: Exception) { null }

    private fun currentZoom(): Float? = (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.let { zoom.goal ?: it.getZoom() }

    private fun stepZoom(factor: Float) {
        val range = zoomRange() ?: return
        val cur = currentZoom() ?: return
        setManualZoom((cur * factor).coerceIn(range.lower, range.upper))
    }

    private fun setManualZoom(z: Float) {
        if (!remoteZoomAllowed()) return
        zoom.home = z
        if (role == CamMode.FIXED) prefs.edit().putFloat("fixedZoom", z).apply()
        zoom.reset()   // glides there (0.02 per 20 ms)
        zoomText = "zoom %.2fx".format(z)
        refreshInfo()
    }

    private fun showZoomRow() {
        zoomRow.visibility = if (remoteZoomAllowed()) View.VISIBLE else View.GONE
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
        foreground = false
        wantStream = false
        retryHandler.removeCallbacksAndMessages(null)
        StreamService.stop(this)
        link?.stop()
        netCallback?.let { (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(it) }
        micCallback?.let { (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(it) }
        zoom.release()
        gimbal.disconnect()
        stream?.let {
            if (it.isStreaming) it.stopStream()
            recordOnly = false
            stopRecording()
            if (it.isOnPreview) it.stopPreview()
            it.release()
        }
        super.onDestroy()
    }

    /**
     * Edge to edge (target SDK 35): the panel stays clear of the navigation buttons and cutout,
     * and the picture area ends where the panel begins, so no part of the picture is covered.
     */
    private fun setupInsets() {
        val panel = findViewById<View>(R.id.panel)
        val area = findViewById<View>(R.id.previewArea)
        val dp = resources.displayMetrics.density
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(panel) { v, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val pad = (8 * dp).toInt()
            v.setPadding(pad, b.top, pad + b.right, b.bottom)
            // The panel grows by the navigation bar, so its content keeps its width.
            val width = (PANEL_DP * dp).toInt() + b.right
            v.layoutParams = v.layoutParams.also { it.width = width }
            (area.layoutParams as android.widget.FrameLayout.LayoutParams).let {
                it.marginEnd = width; it.leftMargin = b.left; area.layoutParams = it
            }
            insets
        }
    }

    // ---------------------------------------------------------------- tabs
    private var currentTab = R.id.tabLive
    private val tabs = mapOf(R.id.tabLiveBtn to R.id.tabLive, R.id.tabCameraBtn to R.id.tabCamera, R.id.tabGimbalBtn to R.id.tabGimbal)

    private fun setupTabs() {
        tabs.forEach { (btn, panel) -> findViewById<Button>(btn).setOnClickListener { showTab(panel) } }
        val saved = when (prefs.getString("mainTab", "live")) { "camera" -> R.id.tabCamera; "gimbal" -> R.id.tabGimbal; else -> R.id.tabLive }
        showTab(saved)
    }

    private fun showTab(panel: Int) {
        currentTab = panel
        tabs.forEach { (btn, p) ->
            findViewById<View>(p).visibility = if (p == panel) View.VISIBLE else View.GONE
            findViewById<Button>(btn).apply {
                alpha = if (p == panel) 1f else 0.6f
                setTypeface(null, if (p == panel) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                backgroundTintList = android.content.res.ColorStateList.valueOf(if (p == panel) 0xFF00695C.toInt() else 0xFF2A2A2A.toInt())
            }
        }
        findViewById<android.widget.ScrollView>(R.id.tabScroll).scrollTo(0, 0)
        prefs.edit().putString("mainTab", when (panel) { R.id.tabCamera -> "camera"; R.id.tabGimbal -> "gimbal"; else -> "live" }).apply()
    }

    // ---------------------------------------------------------------- start button
    /** Stream or recording running (see setStreamUi). */
    private var streaming = false

    /** "▶ Go live: YouTube", "● Start recording", "■ Stop stream": the button says where it goes. */
    private fun refreshStartLabel() {
        if (!::destination.isInitialized) return
        btnStream.text = when {
            recordOnly -> "■ Stop recording"
            streaming -> "■ Stop stream"
            useSrt -> "▶ Go live: Control Center " + StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)]
            destination.selected == Destination.Platform.RECORD -> "● Start recording"
            destination.selected == Destination.Platform.URL -> "▶ Go live: URL"
            else -> "▶ Go live: ${destination.selected.label}"
        }
        tint(btnStream, if (streaming || recordOnly) 0xFFC62828.toInt() else 0xFF2E7D32.toInt())
    }

    /** Colours a button; null = its own colour again. */
    private fun tint(b: Button, color: Int?) {
        if (b.getTag(R.id.tint_original) == null)
            b.setTag(R.id.tint_original, b.backgroundTintList ?: android.content.res.ColorStateList.valueOf(0xFF424242.toInt()))
        b.backgroundTintList = color?.let { android.content.res.ColorStateList.valueOf(it) } ?: b.getTag(R.id.tint_original) as android.content.res.ColorStateList
    }

    /** This phone's own address(es), so it can be found in the router or on the dashboard. */
    private fun watchOwnIp() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        fun show() {
            val net = cm.activeNetwork
            val lp = net?.let { cm.getLinkProperties(it) }
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            val kind = when {
                caps == null -> ""
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> " (Wi-Fi)"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> " (cable)"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> " (mobile data)"
                else -> ""
            }
            val ips = lp?.linkAddresses?.map { it.address }?.filterIsInstance<java.net.Inet4Address>()?.map { it.hostAddress }
            ownIp.text = if (ips.isNullOrEmpty()) "This phone: no network" else "This phone: ${ips.joinToString()}$kind"
        }
        show()
        netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) { runOnUiThread { show() } }
            override fun onLost(network: android.net.Network) { runOnUiThread { show() } }
            override fun onAvailable(network: android.net.Network) { runOnUiThread { show() } }
        }.also { cm.registerDefaultNetworkCallback(it) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    /** Back to the start screen (the stream must be stopped: it lives in this activity). */
    private fun backToHome() {
        if (recordOnly) { toast("Stop the recording first"); return }
        if (wantStream || stream?.isStreaming == true) { toast("Stop the stream first"); return }
        if (isTaskRoot) startActivity(android.content.Intent(this, HomeActivity::class.java))
        finish()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val m = intent.getStringExtra(EXTRA_MODE)?.let { CamMode.byKey(it) } ?: return
        if (m != role) camMode.check(radioOf(m))  // -> changeMode (refuses while streaming)
    }
}
