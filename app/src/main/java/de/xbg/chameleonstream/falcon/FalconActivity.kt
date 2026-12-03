package de.xbg.chameleonstream.falcon

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.xbg.chameleonstream.StreamService
import de.xbg.chameleonstream.StreamTarget
import java.io.File
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Falcon screen. Status bar (always visible): connected or not, and over which path (Falcon
 * hotspot, shared Wi-Fi, this phone's hotspot), firmware, battery, sport mode, SD card,
 * recording, live stream. Tabs:
 *   Live        sport mode, SD-card recording, live sending to broadcast-control / RTMP
 *   Recordings  files on the Falcon's SD card over Wi-Fi: play, download, delete
 *   Pitch       pitch boundary (read-only for now; setup follows)
 *   Setup       Falcon address/id, quality, destination, put the Falcon on a Wi-Fi
 */
class FalconActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private val net by lazy { FalconNet(this) }
    private val ui = Handler(Looper.getMainLooper())

    // status bar
    private lateinit var dot: View
    private lateinit var connLine: TextView
    private lateinit var infoLine: TextView
    private lateinit var stateLine: TextView
    private lateinit var connectBtn: Button
    // tabs
    private val tabButtons = LinkedHashMap<String, Button>()
    private val panels = LinkedHashMap<String, View>()
    // live
    private lateinit var modeSpinner: Spinner
    private var modeIds: List<Int> = emptyList()
    private lateinit var recBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var stopRecBtn: Button
    private lateinit var recLine: TextView
    private lateinit var sendSummary: TextView
    private lateinit var startBtn: Button
    private lateinit var status: TextView
    private lateinit var stats: TextView
    // preview
    private lateinit var previewView: SurfaceView
    private lateinit var previewMsg: TextView
    private lateinit var previewBtn: Button
    private var previewSurfaceReady = false
    private val previewOn get() = prefs.getBoolean("falconPreview", true)
    private val fanout = FalconFanout()
    // recordings
    private lateinit var filesBox: LinearLayout
    private lateinit var filesInfo: TextView
    // pitch
    private lateinit var pitchInfo: TextView
    private lateinit var pitchView: FalconPitchView
    private lateinit var pitchStep: TextView
    private lateinit var photoButtons: List<Button>
    private lateinit var scanBtn: Button
    private lateinit var undoBtn: Button
    private lateinit var skipBtn: Button
    private lateinit var savePitchBtn: Button
    private lateinit var cancelPitchBtn: Button
    private var pitchPhotos: List<FalconPitch.Photo> = emptyList()
    private var pitchBitmaps: List<android.graphics.Bitmap?> = emptyList()
    private var shownPhoto = 1
    private val pitchPoints = LinkedHashMap<FalconPitch.Point, FalconPitch.Angle>()
    private var savedPitch: Map<FalconPitch.Point, FalconPitch.Angle> = emptyMap()
    private var pitchEditing = false
    // setup
    private lateinit var host: EditText
    private lateinit var falconId: EditText
    private lateinit var quality: Spinner
    private lateinit var outMode: Spinner
    private lateinit var camera: Spinner
    private lateinit var outUrl: EditText
    private lateinit var srtInfo: TextView
    private lateinit var bcHost: EditText
    private lateinit var bcPassword: EditText
    private lateinit var wifiBox: LinearLayout
    private lateinit var wifiResult: TextView

    private var control: FalconControl? = null
    private var path: FalconNet.Path? = null
    private var session: FalconSession? = null
    private var relay: FalconRelay? = null
    private var boundProcess = false
    private var lastBytes = 0L; private var lastFrames = 0L
    private var shownModes: List<Int>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Falcon"
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        load()
        showTab(prefs.getString("falconTab", "Live") ?: "Live")
        // Back = "Change": refuses while sending instead of silently ending the stream.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backToHome()
        })
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
        }
    }

    override fun onStart() { super.onStart(); restartControl() }
    override fun onStop() {
        save()  // entries typed under Setup must survive leaving the app
        // An unfinished pitch setup would leave the Falcon in setup mode.
        if (pitchEditing) endPitch()
        // Without live sending nothing needs to run in the background.
        if (relay == null) { session?.stop(); session = null; control?.stop(); control = null }
        super.onStop()
    }

    // ================================================================ UI building blocks
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(t: String, bold: Boolean = false, size: Float = 14f) = TextView(this).apply {
        text = t; textSize = size; setTextColor(Color.WHITE); setPadding(0, dp(10), 0, dp(2))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun note(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(Color.parseColor("#9E9E9E")) }
    private fun edit(hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint; inputType = type; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); isSingleLine = true
    }
    private fun password(hint: String) = edit(hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
        // setSingleLine() in edit() replaces the password transformation, so set it again
        transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
    }
    private fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@FalconActivity, android.R.layout.simple_spinner_dropdown_item, items)
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun buildUi(): View {
        val root = column().apply { setBackgroundColor(Color.parseColor("#111111")); setPadding(dp(16), dp(8), dp(16), 0) }

        // header
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(label("XbotGo Falcon", bold = true, size = 20f).apply { setPadding(0, 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(button("Change") { backToHome() })
        })

        // status bar
        val bar = column().apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor("#1C1C1C")) }
        }
        dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY) } }
        connLine = TextView(this).apply { textSize = 16f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
        connectBtn = button("Connect") { connect() }
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(10) })
            addView(connLine, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(connectBtn)
        })
        infoLine = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#BDBDBD")) }
        stateLine = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#80CBC4")) }
        bar.addView(infoLine); bar.addView(stateLine)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        // tabs
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(2)) }
        listOf("Live", "Recordings", "Pitch", "Setup").forEach { name ->
            val b = button(name) { showTab(name) }
            tabButtons[name] = b
            tabs.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabs)

        val content = column().apply { setPadding(0, 0, 0, dp(24)) }  // the tab panels, one visible at a time
        panels["Live"] = livePanel(); panels["Recordings"] = filesPanel(); panels["Pitch"] = pitchPanel(); panels["Setup"] = setupPanel()
        panels.values.forEach { content.addView(it) }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16) + b.left, dp(8) + b.top, dp(16) + b.right, b.bottom); insets
        }
        return root
    }

    private var currentTab = ""
    private fun showTab(name: String) {
        currentTab = name
        panels.forEach { (n, v) -> v.visibility = if (n == name) View.VISIBLE else View.GONE }
        // The preview belongs to the Live tab: stop it when leaving, restart when coming back.
        if (name != "Live") { previewSurfaceReady = false; detachPreview() }
        else {
            refreshSummary()  // destination may have been edited under Setup
            if (previewView.holder.surface?.isValid == true) { previewSurfaceReady = true; attachPreview() }
        }
        tabButtons.forEach { (n, b) -> b.alpha = if (n == name) 1f else 0.55f; b.setTypeface(null, if (n == name) Typeface.BOLD else Typeface.NORMAL) }
        prefs.edit().putString("falconTab", name).apply()
        refreshTabData()
    }

    /** Loads what the visible tab shows from the Falcon (also called when the connection comes up). */
    private fun refreshTabData() {
        when (currentTab) {
            "Recordings" -> if (filesBox.childCount == 0) refreshFiles()
            "Pitch" -> refreshPitch()
            "Setup" -> loadWifi()
        }
    }

    // ---------------------------------------------------------------- Live
    private fun livePanel(): View {
        val left = column().apply {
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
            previewBtn = button("") { togglePreview() }
            addView(previewBtn)
            previewView.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) { if (currentTab == "Live") { previewSurfaceReady = true; attachPreview() } }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) { previewSurfaceReady = false; detachPreview() }
            })
        }
        val right = liveControls()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply { marginEnd = dp(16) })
            addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun liveControls() = column().apply {
        addView(label("Sport mode", bold = true).apply { setPadding(0, 0, 0, dp(2)) })
        modeSpinner = spinner(listOf("(connect first)"))
        addView(row(modeSpinner, button("Apply") { applyMode() }))

        addView(label("Recording on the Falcon's SD card", bold = true))
        recBtn = button("● Record") { record(FalconStatus.RecordCmd.START) }
        pauseBtn = button("Pause") { val r = control?.state?.record?.state; record(if (r == FalconStatus.RecState.PAUSED) FalconStatus.RecordCmd.RESUME else FalconStatus.RecordCmd.PAUSE) }
        stopRecBtn = button("■ Stop") { record(FalconStatus.RecordCmd.STOP) }
        addView(row(recBtn, pauseBtn, stopRecBtn))
        recLine = note("")
        addView(recLine)

        addView(label("Send live", bold = true))
        sendSummary = note("")
        addView(sendSummary)
        addView(note("Resolution and bitrate of the outgoing stream (the Falcon encodes it, the phone forwards it unchanged; lower it if the Wi-Fi or upload is weak):"))
        quality = spinner(FalconProtocol.qualities.map { it.first().label })
        quality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = applyQuality()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        addView(quality)
        startBtn = button("Start sending") { toggle() }
        addView(startBtn)
        status = TextView(context).apply { setTextColor(Color.parseColor("#80CBC4")); textSize = 14f; setPadding(0, dp(4), 0, 0) }
        stats = TextView(context).apply { setTextColor(Color.LTGRAY); textSize = 13f }
        addView(status); addView(stats)
    }

    // ---------------------------------------------------------------- Recordings
    private fun filesPanel() = column().apply {
        addView(row(button("Refresh") { refreshFiles() }))
        filesInfo = note("")
        addView(filesInfo)
        filesBox = column()
        addView(filesBox)
    }

    // ---------------------------------------------------------------- Pitch
    private fun pitchPanel(): View {
        val left = column().apply {
            pitchView = FalconPitchView(context)
            pitchView.onTap = { a -> onPitchTap(a) }
            addView(pitchView)
            photoButtons = listOf("◀ Left", "Centre", "Right ▶").mapIndexed { i, t -> button(t) { showPhoto(i) } }
            addView(row(*photoButtons.toTypedArray()))
        }
        val right = column().apply {
            addView(label("Pitch boundary", bold = true).apply { setPadding(0, 0, 0, dp(2)) })
            pitchInfo = note("")
            addView(pitchInfo)
            addView(note("The Falcon tracks inside this boundary. Set it once per pitch: scan, then tap the points on the photos " +
                "(switch between left, centre and right photo)."))
            scanBtn = button("Scan the pitch") { scanPitch() }
            addView(scanBtn)
            addView(note("The Falcon turns left and right to take three photos (about 10 s)."))
            pitchStep = TextView(context).apply { setTextColor(Color.parseColor("#FFB300")); textSize = 15f; setPadding(0, dp(8), 0, dp(4)) }
            addView(pitchStep)
            undoBtn = button("Undo") { undoPitchPoint() }
            skipBtn = button("Not visible") { skipPitchPoint() }
            addView(row(undoBtn, skipBtn))
            savePitchBtn = button("Save on the Falcon") { savePitch() }
            cancelPitchBtn = button("Cancel") { endPitch() }
            addView(row(savePitchBtn, cancelPitchBtn))
        }
        renderPitch()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply { marginEnd = dp(16) })
            addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ---------------------------------------------------------------- Setup
    private fun setupPanel() = column().apply {
        addView(label("Falcon", bold = true))
        host = edit("Falcon address (its hotspot: ${FalconProtocol.DEFAULT_HOST})", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        falconId = edit("Falcon id, e.g. Xbt-F-1a2b3c (= its hotspot name)")
        addView(host); addView(falconId)
        addView(note("\"Connect\" at the top finds the Falcon by itself. Enter address and id only if that fails."))


        addView(label("Send to", bold = true))
        outMode = spinner(listOf("broadcast-control (SRT)", "RTMP / other URL (e.g. YouTube)"))
        addView(outMode)
        bcHost = edit("broadcast-control address (laptop IP, or paste the srt:// link)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        camera = spinner(StreamTarget.cameras)
        bcPassword = password("Camera password (if set in broadcast-control)")
        srtInfo = note("Camera slot in broadcast-control. Address and password are shared with the other camera screens.")
        outUrl = edit("rtmp://… or srt://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        addView(bcHost); addView(camera); addView(bcPassword); addView(srtInfo); addView(outUrl)
        outMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { showOutput(); save(); refreshSummary() }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        addView(label("Falcon on Wi-Fi", bold = true, size = 16f).apply { setPadding(0, dp(20), 0, dp(2)) })
        addView(note("Router at the pitch, home Wi-Fi, or this phone's hotspot (turn the hotspot on first). " +
            "The Falcon remembers the networks and keeps its own hotspot as a fallback."))
        wifiBox = column()
        addView(wifiBox)
        addView(row(button("Add Wi-Fi network …") { pickWifi() }, button("Refresh") { loadWifi() }))
        wifiResult = note("")
        addView(wifiResult)
    }

    private fun load() {
        host.setText(prefs.getString("falconHost", FalconProtocol.DEFAULT_HOST))
        falconId.setText(prefs.getString("falconId", ""))
        quality.setSelection(prefs.getInt("falconQuality", 0).coerceIn(0, FalconProtocol.qualities.size - 1))
        outMode.setSelection(if (prefs.getString("falconOut", "srt") == "srt") 0 else 1)
        camera.setSelection(StreamTarget.cameras.indexOf(prefs.getString("falconCamera", DEFAULT_SLOT)).coerceAtLeast(0))
        outUrl.setText(prefs.getString("falconUrl", ""))
        bcHost.setText(prefs.getString("srtHost", ""))
        bcPassword.setText(prefs.getString("srtPassword", ""))
        showOutput(); refreshSummary(); render()
    }

    private fun save() = prefs.edit()
        .putString("falconHost", host.text.toString().trim())
        .putString("falconId", falconId.text.toString().trim())
        .putInt("falconQuality", quality.selectedItemPosition)
        .putString("falconOut", if (outMode.selectedItemPosition == 0) "srt" else "url")
        .putString("falconCamera", StreamTarget.cameras[camera.selectedItemPosition.coerceAtLeast(0)])
        .putString("falconUrl", outUrl.text.toString().trim())
        // shared with the other screens: one broadcast-control address for all cameras
        .putString("srtHost", bcHost.text.toString().trim())
        .putString("srtPassword", bcPassword.text.toString().trim())
        .apply()

    private fun showOutput() {
        val srt = outMode.selectedItemPosition == 0
        listOf(bcHost, camera, bcPassword, srtInfo).forEach { it.visibility = if (srt) View.VISIBLE else View.GONE }
        outUrl.visibility = if (srt) View.GONE else View.VISIBLE
    }

    private fun refreshSummary() {
        sendSummary.text = if (outMode.selectedItemPosition == 0) {
            val h = bcHost.text.toString().trim()
            if (h.isEmpty()) "To broadcast-control: set the address under Setup" else
                "To broadcast-control $h as ${StreamTarget.cameras[camera.selectedItemPosition.coerceAtLeast(0)]} (destination: Setup)"
        } else {
            val u = outUrl.text.toString().trim()
            if (u.isEmpty()) "To an RTMP address: enter it under Setup" else "To ${u.substringBefore('?').take(60)} (destination: Setup)"
        }
    }

    private fun outputTarget(): String? = if (outMode.selectedItemPosition == 0) mainSrt()?.url() else
        outUrl.text.toString().trim().takeIf { Regex("^(rtmps?|srt)://.+", RegexOption.IGNORE_CASE).matches(it) }?.let(StreamTarget::normalize)

    private fun mainSrt(): StreamTarget.Srt? = runCatching {
        StreamTarget.parseSrt(bcHost.text.toString().trim())?.let { l ->  // a pasted srt:// link
            bcHost.setText(if (l.port == StreamTarget.SRT_PORT) l.host else "${l.host}:${l.port}")
            if (l.cameraPassword.isNotEmpty()) bcPassword.setText(l.cameraPassword)
            prefs.edit().putInt("srtLatency", l.latencyMs).putString("srtPassphrase", l.passphrase).apply()
        }
        val (h, p) = StreamTarget.address(bcHost.text.toString().trim())
        StreamTarget.Srt(h, p, StreamTarget.cameras[camera.selectedItemPosition.coerceAtLeast(0)],
            prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS),
            prefs.getString("srtPassphrase", "") ?: "", bcPassword.text.toString().trim())
    }.getOrNull()?.takeIf { it.validate() == null }

    private fun backToHome() {
        if (relay != null) { setStatus("Stop sending first"); return }
        save()
        if (isTaskRoot) startActivity(Intent(this, de.xbg.chameleonstream.HomeActivity::class.java))
        finish()
    }

    /** Runs on the UI thread unless the screen is gone (a dialog shown then would crash). */
    private fun post(f: () -> Unit) { ui.post { if (!isFinishing && !isDestroyed) f() } }
    private fun setStatus(t: String) = post { status.text = t }
    /** Background work; a failure is reported through [onError] on the UI thread (default: Live status). */
    private fun bg(onError: (String) -> Unit = { status.text = "Error: $it" }, work: () -> Unit) =
        thread(name = "falcon-ui") { runCatching(work).onFailure { e -> post { onError(e.message ?: e.javaClass.simpleName) } } }
    private fun falconLink(): FalconLink { val h = host.text.toString().trim(); return FalconLink(h, net.pathTo(h).socketFactory) }

    // ================================================================ connection + status bar
    private fun restartControl() {
        control?.stop(); control = null
        val h = host.text.toString().trim()
        if (h.isEmpty()) { render(); return }
        val p = net.pathTo(h)
        path = p
        control = FalconControl(h, p.socketFactory) { post { render() } }.also { it.start() }
        render()
    }

    private var wasConnected = false

    private fun render() {
        val s = control?.state
        val p = path
        val id = falconId.text.toString().trim()
        val connected = s?.connected == true
        (dot.background as GradientDrawable).setColor(Color.parseColor(if (connected) "#43A047" else "#E53935"))
        if (connected != wasConnected) { wasConnected = connected; if (connected) refreshTabData() }
        connLine.text = when {
            connected -> "Connected ${p?.text ?: ""}"
            control == null -> "Not connected"
            else -> "Not connected — tap Connect"
        }
        connectBtn.text = if (connected) "Reconnect" else "Connect"
        infoLine.text = listOfNotNull(
            id.ifEmpty { null }, host.text.toString().trim().ifEmpty { null },
            s?.firmware?.let { "firmware $it" },
            s?.battery?.let { "battery ${it.percent}%" + if (it.charging) " (charging)" else "" },
        ).joinToString(" · ").ifEmpty { "No Falcon set up yet" }
        val rec = s?.record
        stateLine.text = if (!connected) (s?.error?.let { "Last error: $it" } ?: "") else listOfNotNull(
            s?.modes?.let { "Mode: ${FalconStatus.modeLabel(it.current)}" },
            when (s?.sdPresent) { true -> "SD card OK"; false -> "no SD card"; null -> null },
            rec?.let { it.state.label + (FalconStatus.recordError(it.errorCode)?.let { e -> " ($e)" } ?: "") },
            when { relay != null -> "sending live"; session != null -> "preview on"; s?.streaming == true -> "streaming to another app"; else -> null },
        ).joinToString(" · ")

        // live tab
        val modes = s?.modes
        if (modes != null && modes.supported != shownModes) {
            shownModes = modes.supported
            modeIds = modes.supported
            modeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modeIds.map(FalconStatus::modeLabel))
        }
        if (modes != null && modeSpinner.tag != modes.current) {
            modeSpinner.tag = modes.current
            modeIds.indexOf(modes.current).takeIf { it >= 0 }?.let { modeSpinner.setSelection(it) }
        }
        val recState = rec?.state
        recBtn.isEnabled = connected && (recState == null || recState == FalconStatus.RecState.IDLE)
        pauseBtn.isEnabled = connected && (recState == FalconStatus.RecState.RECORDING || recState == FalconStatus.RecState.PAUSED)
        pauseBtn.text = if (recState == FalconStatus.RecState.PAUSED) "Resume" else "Pause"
        stopRecBtn.isEnabled = connected && (recState == FalconStatus.RecState.RECORDING || recState == FalconStatus.RecState.PAUSED)
        recLine.text = when {
            !connected -> "Connect to control recording."
            s?.sdPresent == false -> "No SD card in the Falcon: recording is not possible."
            rec == null -> ""
            else -> rec.state.label + (FalconStatus.recordError(rec.errorCode)?.let { " — $it" } ?: "")
        }
        startBtn.isEnabled = connected || relay != null
        previewBtn.text = if (previewOn) "Hide preview" else "Show preview"
        if (!previewOn) previewMsg.text = "Preview off" else if (session == null) previewMsg.text = if (connected) "Starting preview …" else "Connect to see the picture"
        // Pull only when someone looks at it (preview on screen) or it is being sent.
        if (connected && session == null && ((previewOn && previewSurfaceReady) || relay != null)) ensureSession()
        renderPitch()
    }

    /** Finds the Falcon: saved address, the Falcon hotspot, then a scan of Wi-Fi and phone hotspot. */
    private fun connect() {
        save()
        val ssidId = FalconProtocol.idFromSsid(net.ssid())
        if (ssidId != null) {  // phone sits on a Falcon hotspot: address and id are known
            falconId.setText(ssidId); host.setText(FalconProtocol.DEFAULT_HOST); save(); restartControl(); return
        }
        val id = falconId.text.toString().trim()
        if (!FalconProtocol.isFalconId(id)) {
            connLine.text = "Unknown Falcon: join its hotspot (Xbt-F-…) once, or enter the id under Setup"
            showTab("Setup"); return
        }
        connLine.text = "Searching for $id …"
        bg {
            val found = findFalcon(id)
            post {
                if (found != null) { host.setText(found); save(); restartControl() }
                else connLine.text = "Falcon $id not found. Is it on, and on the same Wi-Fi or this phone's hotspot?"
            }
        }
    }

    private fun answers(ip: String, id: String, f: javax.net.SocketFactory?) =
        runCatching { FalconLink(ip, f).use { connackFrom(it, id) } }.getOrDefault(false)

    private fun connackFrom(l: FalconLink, id: String): Boolean {
        val cid = UUID.randomUUID().toString().replace("-", "")
        val got = CountDownLatch(1)
        l.subscribe(FalconProtocol.monitorTopic(cid, id, "_connack")) { _, _ -> got.countDown() }
        l.publish(FalconProtocol.captureTopic(id, cid, "_connect"), FalconProtocol.CONNECT_PAYLOAD)
        val ok = got.await(3, TimeUnit.SECONDS)
        runCatching { l.publish(FalconProtocol.captureTopic(id, cid, "_disconnect"), ByteArray(0)) }
        return ok
    }

    /** Blocking. Known addresses first, then every /24 the phone is on (Wi-Fi and own hotspot). */
    private fun findFalcon(id: String): String? {
        val subnets = net.subnets().filter { it.prefixLength >= 16 }
        val known = listOfNotNull(prefs.getString("falconHost", null), prefs.getString("falconLanHost", null)).distinct()
        // Known addresses: a firmware answer is enough (the id was checked when they were found);
        // a second _connect could disturb a running preview session.
        for (k in known) {
            if (!net.isLocal(k)) continue  // e.g. the hotspot address while on the router: would only time out
            val p = net.pathTo(k)
            if (p.via != FalconNet.Via.NONE && runCatching { FalconLink(k, p.socketFactory).use { it.firmwareVersion() } }.getOrNull() != null) return k
        }
        for (sn in subnets) {
            val prefix = sn.localIp.hostAddress!!.substringBeforeLast('.')
            post { connLine.text = "Searching for $id in $prefix.x (${sn.path.via.label}) …" }
            val pool = Executors.newFixedThreadPool(32)
            val open = java.util.Collections.synchronizedList(ArrayList<String>())
            for (i in 1..254) pool.execute {
                val ip = "$prefix.$i"
                if (ip == sn.localIp.hostAddress) return@execute
                runCatching {
                    // Network.socketFactory has no unconnected createSocket(); bind a plain socket instead.
                    // A Falcon in Wi-Fi power save can take > 150 ms to answer, hence the long timeout.
                    java.net.Socket().use { s -> sn.path.network?.bindSocket(s); s.connect(InetSocketAddress(ip, FalconProtocol.MQTT_PORT), 1500) }
                    open.add(ip)
                }
            }
            pool.shutdown(); pool.awaitTermination(30, TimeUnit.SECONDS)
            open.firstOrNull { answers(it, id, sn.path.socketFactory) }?.let {
                prefs.edit().putString("falconLanHost", it).apply(); return it
            }
        }
        return null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) restartControl()
    }

    // ================================================================ live actions
    private fun applyMode() {
        val c = control ?: return
        val m = modeIds.getOrNull(modeSpinner.selectedItemPosition) ?: return
        if (c.state.record?.state.let { it == FalconStatus.RecState.RECORDING || it == FalconStatus.RecState.PAUSED }) { setStatus("Stop recording before changing the mode"); return }
        setStatus("Setting ${FalconStatus.modeLabel(m)} …")
        bg { setStatus(if (c.setMode(m)) "Mode set: ${FalconStatus.modeLabel(m)}" else "The Falcon did not accept the mode") }
    }

    private fun record(cmd: FalconStatus.RecordCmd) {
        val c = control ?: return
        if (cmd == FalconStatus.RecordCmd.START && c.state.sdPresent == false) { recLine.text = "No SD card in the Falcon"; return }
        bg { c.record(cmd) }
    }

    // ================================================================ recordings
    private fun files(): FalconFiles? {
        val h = host.text.toString().trim().ifEmpty { return null }
        return FalconFiles(h, network = net.pathTo(h).network)
    }

    private fun refreshFiles() {
        val f = files() ?: run { filesInfo.text = "Connect to the Falcon first"; return }
        filesInfo.text = "Loading …"
        bg({ filesInfo.text = "Could not read the SD card: $it" }) {
            val list = f.media()
            post {
                filesBox.removeAllViews()
                filesInfo.text = when {
                    list == null -> if (control?.state?.sdPresent == false) "No SD card in the Falcon." else "Could not read the SD card (no card, or not connected)."
                    list.isEmpty() -> "No recordings on the SD card yet."
                    else -> "${list.size} files · tap for play / download / delete"
                }
                list?.forEach { e -> filesBox.addView(fileRow(f, e)) }
            }
        }
    }

    private fun fileRow(f: FalconFiles, e: FalconFiles.Entry) = TextView(this).apply {
        val date = if (e.time > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(e.time)) else e.mtime
        text = "${e.path}\n${"%.1f".format(e.size / 1e6)} MB · $date"
        textSize = 14f; setTextColor(Color.WHITE); setPadding(0, dp(8), 0, dp(8))
        setOnClickListener {
            AlertDialog.Builder(this@FalconActivity).setTitle(e.name)
                .setItems(arrayOf("Play", "Download to this phone", "Delete from the Falcon")) { _, which ->
                    when (which) {
                        0 -> play(f, e)
                        1 -> download(f, e)
                        2 -> AlertDialog.Builder(this@FalconActivity).setMessage("Delete ${e.name} from the Falcon's SD card?")
                            .setPositiveButton("Delete") { _, _ -> bg({ filesInfo.text = "Delete failed: $it" }) { val ok = f.delete(e.path); post { if (ok) refreshFiles() else filesInfo.text = "Delete failed" } } }
                            .setNegativeButton("Cancel", null).show()
                    }
                }.show()
        }
    }

    private fun play(f: FalconFiles, e: FalconFiles.Entry) {
        val isVideo = e.name.lowercase().endsWith(".mp4")
        startActivity(Intent(this, FalconPlayerActivity::class.java)
            .putExtra(FalconPlayerActivity.EXTRA_URL, f.url(if (isVideo) "play" else "download", e.path))
            .putExtra(FalconPlayerActivity.EXTRA_HOST, host.text.toString().trim()))
    }

    /** Own download (DownloadManager would use mobile data while the phone is on the Falcon hotspot). */
    private fun download(f: FalconFiles, e: FalconFiles.Entry) {
        filesInfo.text = "Downloading ${e.name} …"
        bg({ filesInfo.text = "Download of ${e.name} failed: $it" }) {
            val c = f.open(f.url("download", e.path), readTimeoutMs = 20000)
            try {
                if (c.responseCode != 200) error("the Falcon answered ${c.responseCode}")
                val where: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, e.name)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Falcon")
                        put(MediaStore.Downloads.IS_PENDING, 1)  // hidden until complete
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("cannot create the file")
                    try {
                        contentResolver.openOutputStream(uri)!!.use { out -> c.inputStream.use { it.copyTo(out, 1 shl 16) } }
                        contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    } catch (ex: Exception) {
                        contentResolver.delete(uri, null, null)  // no half files in Downloads
                        throw ex
                    }
                    where = "Downloads/Falcon/${e.name}"
                } else {
                    val file = File(File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "Falcon").apply { mkdirs() }, e.name)
                    try { file.outputStream().use { out -> c.inputStream.use { it.copyTo(out, 1 shl 16) } } }
                    catch (ex: Exception) { file.delete(); throw ex }
                    where = file.path
                }
                post { filesInfo.text = "Saved to $where" }
            } finally { c.disconnect() }
        }
    }

    // ================================================================ pitch
    /** [note] (e.g. why a scan failed) stays in front of the boundary state. */
    private fun refreshPitch(note: String? = null) {
        val c = control
        if (c == null || !c.state.connected) { pitchInfo.text = listOfNotNull(note, "Connect to the Falcon first.").joinToString(" "); return }
        if (pitchEditing) return
        pitchInfo.text = note ?: "Reading …"
        bg({ pitchInfo.text = listOfNotNull(note, "Could not read the pitch boundary: $it").joinToString(" ") }) {
            val r = falconLink().use { it.request("ElecFenceGetPointsReq", "ElecFenceGetPointsRsp", "{}".toByteArray()) }?.let { String(it) }
            val pts = r?.let(FalconPitch::parsePoints)
            post {
                savedPitch = pts ?: emptyMap()
                pitchInfo.text = listOfNotNull(note, when { pts == null -> "No answer from the Falcon"; pts.isEmpty() -> "No pitch boundary set on the Falcon."; else -> "Pitch boundary set (${pts.size} points)." }).joinToString(" ")
                if (!pitchEditing) { pitchView.points = savedPitch }
                renderPitch()
            }
        }
    }

    private fun nextPitchPoint(): FalconPitch.Point? = FalconPitch.Point.entries.firstOrNull { it !in pitchPoints && !(it == FalconPitch.Point.NEAR_MIDDLE && skippedNearMiddle) }
    private var skippedNearMiddle = false

    private fun renderPitch() {
        if (!::pitchStep.isInitialized) return
        val next = if (pitchEditing) nextPitchPoint() else null
        pitchView.current = next
        pitchStep.text = when {
            !pitchEditing -> ""
            pitchPhotos.isEmpty() -> "Scanning …"
            next != null -> "Step ${FalconPitch.Point.entries.indexOf(next) + 1}/6: tap the ${next.label.lowercase()}"
            else -> "All points set. Check the lines, then save."
        }
        scanBtn.isEnabled = !pitchEditing && control?.state?.connected == true
        undoBtn.isEnabled = pitchEditing && (pitchPoints.isNotEmpty() || skippedNearMiddle)
        skipBtn.isEnabled = pitchEditing && next == FalconPitch.Point.NEAR_MIDDLE
        savePitchBtn.isEnabled = pitchEditing && next == null
        cancelPitchBtn.isEnabled = pitchEditing
        photoButtons.forEachIndexed { i, b -> b.isEnabled = i < pitchBitmaps.size && pitchBitmaps[i] != null; b.alpha = if (i == shownPhoto) 1f else 0.6f }
    }

    private fun showPhoto(i: Int) {
        if (i !in pitchPhotos.indices) return
        shownPhoto = i
        pitchView.photo = pitchPhotos[i]; pitchView.bitmap = pitchBitmaps.getOrNull(i)
        renderPitch()
    }

    private fun scanPitch() {
        if (control?.state?.record?.state == FalconStatus.RecState.RECORDING) { pitchInfo.text = "Stop recording first"; return }
        pitchEditing = true; pitchPoints.clear(); skippedNearMiddle = false
        pitchPhotos = emptyList(); pitchBitmaps = emptyList()
        pitchView.points = emptyMap(); pitchView.bitmap = null
        renderPitch()
        val web = files() ?: return
        // On any failure leave the setup mode again, or the screen would stay on "Scanning …".
        bg({ endPitch("Scan failed: $it.") }) {
            val photos = falconLink().use { l ->
                l.request("ElecFenceSettingStartReq", "ElecFenceSettingStartRsp", "{}".toByteArray(), 8000)
                    ?: error("the Falcon did not start the pitch setup")
                l.request("ElecFenceScanReq", "ElecFenceScanRsp", FalconPitch.SCAN_REQUEST.toByteArray(), 45000)?.let { FalconPitch.parsePhotos(String(it)) }
            }
            if (photos.isNullOrEmpty()) error("the Falcon sent no photos")
            val bitmaps = photos.map { ph ->
                runCatching {
                    val c = web.openPath("elecfence/${ph.file}")
                    try { c.inputStream.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }) } }
                    finally { c.disconnect() }
                }.getOrNull()
            }
            if (bitmaps.all { it == null }) error("the photos could not be downloaded")
            post {
                pitchPhotos = photos; pitchBitmaps = bitmaps
                pitchInfo.text = "Photos ready. Existing boundary (if any) is replaced when you save."
                showPhoto(photos.size / 2)
                renderPitch()
            }
        }
    }

    private fun onPitchTap(a: FalconPitch.Angle) {
        if (!pitchEditing) return
        val next = nextPitchPoint() ?: return
        pitchPoints[next] = a
        pitchView.points = HashMap(pitchPoints)
        renderPitch()
    }

    private fun undoPitchPoint() {
        if (skippedNearMiddle && FalconPitch.Point.entries.all { it in pitchPoints || it == FalconPitch.Point.NEAR_MIDDLE }) skippedNearMiddle = false
        else pitchPoints.keys.lastOrNull()?.let { pitchPoints.remove(it) }
        pitchView.points = HashMap(pitchPoints)
        renderPitch()
    }

    private fun skipPitchPoint() {
        skippedNearMiddle = true
        renderPitch()
    }

    private fun savePitch() {
        val pts = HashMap(pitchPoints)
        if (FalconPitch.Point.NEAR_MIDDLE !in pts) {
            pts[FalconPitch.Point.NEAR_MIDDLE] = FalconPitch.nearMiddle(pts.getValue(FalconPitch.Point.NEAR_LEFT),
                pts.getValue(FalconPitch.Point.NEAR_RIGHT), pts.getValue(FalconPitch.Point.FAR_MIDDLE))
        }
        FalconPitch.check(pts)?.let { pitchInfo.text = it; return }
        pitchInfo.text = "Saving …"
        bg({ pitchInfo.text = "Saving failed: $it" }) {
            val r = falconLink().use { l ->
                val set = l.request("ElecFenceSetPointsReq", "ElecFenceSetPointsRsp", FalconPitch.setPointsJson(pts).toByteArray(), 8000)?.let { String(it) }
                if (set == null || !set.contains("\"ErrCode\":0")) return@use "The Falcon did not accept the points (${set ?: "no answer"})"
                l.request("ElecFenceSettingEndReq", "ElecFenceSettingEndRsp", "{\"EndType\":0}".toByteArray(), 8000)
                null
            }
            post {
                if (r != null) { pitchInfo.text = r; return@post }
                pitchEditing = false; pitchInfo.text = "Pitch boundary saved on the Falcon."
                refreshPitch(); renderPitch()
            }
        }
    }

    /** Cancels the pitch setup: nothing is saved and the Falcon leaves its setup mode. */
    private fun endPitch(note: String? = null) {
        pitchEditing = false
        pitchPoints.clear(); skippedNearMiddle = false
        pitchView.points = savedPitch
        renderPitch()
        bg({ if (note != null) pitchInfo.text = note }) {
            falconLink().use { it.request("ElecFenceSettingEndReq", "ElecFenceSettingEndRsp", "{\"EndType\":1}".toByteArray(), 8000) }
            post { refreshPitch(note) }
        }
    }

    // ================================================================ Wi-Fi
    /** Shows the network in use and the saved ones, each with "Forget". */
    private fun loadWifi() {
        if (control?.state?.connected != true) { wifiBox.removeAllViews(); wifiResult.text = "Connect to the Falcon to see its Wi-Fi networks."; return }
        wifiResult.text = ""
        bg({ wifiResult.text = "Could not read the Falcon's Wi-Fi networks: $it" }) {
            val saved = falconLink().use { it.savedWifiList() }
            post {
                wifiBox.removeAllViews()
                if (saved == null) { wifiResult.text = "No answer from the Falcon"; return@post }
                wifiBox.addView(TextView(this).apply {
                    textSize = 14f; setPadding(0, dp(6), 0, dp(6))
                    setTextColor(Color.parseColor(if (saved.current != null) "#80CBC4" else "#BDBDBD"))
                    text = saved.current?.let { "● Connected to \"${it.ssid}\"" } ?: "○ Not connected to any saved network (only its own hotspot)"
                })
                if (saved.list.isEmpty()) wifiBox.addView(note("No networks saved on the Falcon yet."))
                saved.list.forEach { n ->
                    val name = TextView(this).apply { text = n.ssid + if (n.id == saved.current?.id) "  (in use)" else ""; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER_VERTICAL }
                    wifiBox.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(button("Forget") { forgetWifi(n) })
                    })
                }
            }
        }
    }

    private fun forgetWifi(n: FalconWifi.SavedNet) {
        AlertDialog.Builder(this).setTitle("Forget \"${n.ssid}\"?")
            .setMessage("The Falcon will no longer join this network. If the phone reaches the Falcon over this network, the connection drops; use the Falcon hotspot then.")
            .setPositiveButton("Forget") { _, _ ->
                bg({ wifiResult.text = "Forget failed: $it" }) {
                    val r = falconLink().use { it.forgetWifi(listOf(n.id)) }
                    post { wifiResult.text = if (r?.contains("true") == true || r?.contains("\"ErrCode\":0") == true) "\"${n.ssid}\" forgotten." else "Falcon answered: ${r ?: "no answer"}"; loadWifi() }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** Step 1: the networks the Falcon itself can see. */
    private fun pickWifi() {
        if (control?.state?.connected != true) { wifiResult.text = "Connect to the Falcon first."; return }
        val waiting = AlertDialog.Builder(this).setTitle("Searching").setMessage("The Falcon is looking for Wi-Fi networks …").setNegativeButton("Cancel", null).show()
        bg({ waiting.dismiss(); wifiResult.text = "The scan failed: $it" }) {
            val nets = falconLink().use { it.scanWifi() }
            post {
                if (!waiting.isShowing) return@post
                waiting.dismiss()
                if (nets == null) { wifiResult.text = "The Falcon did not answer the scan."; return@post }
                val labels = nets.map { n -> "${"▮".repeat(n.bars)}${"▯".repeat(4 - n.bars)}   ${n.ssid}${if (n.secured) "  🔒" else ""}" } + "Other network (hidden name) …"
                AlertDialog.Builder(this).setTitle("Wi-Fi networks the Falcon sees")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i == nets.size) passwordDialog(null, true)
                        else nets[i].let { n -> if (n.secured) passwordDialog(n.ssid, true) else joinWifi(n.ssid, "") }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    /** Step 2: password (and the name for a hidden network). [ssid] null = ask for it too. */
    private fun passwordDialog(ssid: String?, secured: Boolean) {
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), 0) }
        val nameField = edit("Network name (SSID)")
        if (ssid == null) box.addView(nameField)
        val pw = password("Password")
        val show = android.widget.CheckBox(this).apply {
            text = "Show password"; setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, on ->
                pw.transformationMethod = if (on) null else android.text.method.PasswordTransformationMethod.getInstance()
                pw.setSelection(pw.text.length)
            }
        }
        if (secured) { box.addView(pw); box.addView(show) }
        box.addView(note("Sent only to the Falcon; this app does not store it."))
        val d = AlertDialog.Builder(this).setTitle(ssid?.let { "Connect the Falcon to \"$it\"" } ?: "Other network")
            .setView(box).setPositiveButton("Connect", null).setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            (if (ssid == null) nameField else pw).requestFocus()
            d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = ssid ?: nameField.text.toString().trim()
                val p = pw.text.toString()
                when {
                    name.isEmpty() -> nameField.error = "Enter the network name"
                    secured && p.length < 8 -> pw.error = "Wi-Fi passwords have at least 8 characters"
                    secured && p.length > 63 -> pw.error = "At most 63 characters"
                    else -> { d.dismiss(); joinWifi(name, p) }
                }
            }
        }
        d.show()
    }

    /** Step 3: send it; the Falcon answers after trying to log in (about 10 s). */
    private fun joinWifi(ssid: String, password: String) {
        val waiting = AlertDialog.Builder(this).setTitle("Connecting").setMessage("The Falcon is logging in to \"$ssid\" … (up to 15 s)").setCancelable(false).show()
        bg({ waiting.dismiss(); wifiResult.text = "Could not reach the Falcon: $it" }) {
            val r = falconLink().use { it.setWifi(ssid, password) }
            val (ok, text) = FalconWifi.connectResult(r, ssid)
            post {
                waiting.dismiss()
                AlertDialog.Builder(this).setTitle(if (ok) "Done" else "Not connected")
                    .setMessage(text + if (ok) "\n\nTo stream without the Falcon hotspot, connect this phone to \"$ssid\" as well (or keep its hotspot on) and tap Connect at the top." else "")
                    .setPositiveButton("OK", null)
                    .apply { if (!ok && r?.contains("UC01") == true) setNeutralButton("Try again") { _, _ -> passwordDialog(ssid, true) } }
                    .show()
                loadWifi()
            }
        }
    }

    // ================================================================ live sending
    private fun toggle() { if (relay == null) start() else stop("Stopped") }

    private var appliedQuality = -1
    /** New ladder for the Falcon: restarts the pull (and the output) so the change takes effect now. */
    private fun applyQuality() {
        val q = quality.selectedItemPosition
        if (q == appliedQuality) return
        val first = appliedQuality == -1
        appliedQuality = q
        save()
        if (first || session == null) return
        val sending = relay != null
        if (sending) stop("Changing quality …")
        session?.stop(); session = null
        if (sending) start() else ensureSession()
        setStatus("Quality: ${FalconProtocol.qualities[q].first().label}")
    }

    /** One pull session feeds preview and live sending; started when either needs it. */
    private fun ensureSession(): Boolean {
        session?.let { if (it.alive) return true; it.stop(); session = null }
        val h = host.text.toString().trim(); val id = falconId.text.toString().trim()
        if (h.isEmpty() || !FalconProtocol.isFalconId(id)) { setStatus("Connect to the Falcon first"); return false }
        val p = net.pathTo(h)
        val ip = p.localIp
        if (p.via == FalconNet.Via.NONE || ip == null) { setStatus("No network to the Falcon"); return false }
        val levels = FalconProtocol.qualities[quality.selectedItemPosition.coerceAtLeast(0)]
        session = FalconSession(h, id, levels, ip, FalconProtocol.DEFAULT_SRT_PORT, p.socketFactory, fanout) { t ->
            setStatus(t); post { if (relay == null) previewMsg.text = if (t.startsWith("Receiving")) "" else t }
        }.also { it.start() }
        lastBytes = 0; lastFrames = 0
        ui.removeCallbacks(tick); ui.post(tick)
        return true
    }

    /** The pull runs only while it is sent or shown. */
    private fun stopSessionIfIdle() {
        if (relay != null || (previewOn && previewSurfaceReady)) return
        ui.removeCallbacks(tick)
        session?.stop(); session = null
        stats.text = ""
        if (status.text.startsWith("Receiving") || status.text.startsWith("Waiting")) status.text = ""
    }

    override fun onResume() { super.onResume(); render() }

    private fun attachPreview() {
        if (!previewOn || !previewSurfaceReady || fanout.preview != null) return
        fanout.preview = FalconPreview(previewView.holder.surface)
        render()
    }

    private fun detachPreview() {
        fanout.preview?.release(); fanout.preview = null
        stopSessionIfIdle()
    }

    private fun togglePreview() {
        prefs.edit().putBoolean("falconPreview", !previewOn).apply()
        if (previewOn) attachPreview() else { detachPreview(); previewMsg.text = "Preview off"; previewView.visibility = View.INVISIBLE; previewView.visibility = View.VISIBLE }
        render()
    }

    private fun start() {
        val target = outputTarget()
        if (target == null) { setStatus(if (outMode.selectedItemPosition == 0) "Set the broadcast-control address under Setup" else "Enter an rtmp:// or srt:// URL under Setup"); showTab("Setup"); return }
        val h = host.text.toString().trim()
        val p = net.pathTo(h)
        save(); refreshSummary()
        // Local output targets must go over Wi-Fi too; Android would send them via mobile data
        // when the Wi-Fi (Falcon hotspot) has no internet.
        val outHost = runCatching { java.net.URI(target.substringBefore('?')).host?.trim('[', ']') }.getOrNull()
        val outIsLocal = outHost != null && runCatching { java.net.InetAddress.getByName(outHost).isSiteLocalAddress }.getOrDefault(false)
        boundProcess = outIsLocal && p.network != null && cm.bindProcessToNetwork(p.network)
        val levels = FalconProtocol.qualities[quality.selectedItemPosition.coerceAtLeast(0)]
        val r = FalconRelay(target, levels.first().width, levels.first().height) { setStatus(it) }
        relay = r; fanout.relay = r
        if (!ensureSession()) { stop("Not started"); return }
        runCatching { StreamService.show(this, "Falcon → ${target.substringBefore('?')}", falcon = true) }
        startBtn.text = "Stop sending"
        render()
    }

    private fun stop(text: String) {
        fanout.relay = null
        relay?.stop(); relay = null
        if (boundProcess) { cm.bindProcessToNetwork(null); boundProcess = false }
        StreamService.stop(this, falcon = true)
        startBtn.text = "Start sending"
        stopSessionIfIdle()
        status.text = text
        render()
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (!s.alive) { s.stop(); session = null; render(); return }  // render() starts a new one if still wanted
            val b = s.depay.bytesIn; val f = s.depay.videoFrames
            val pv = fanout.preview
            stats.text = "From Falcon: %.1f Mbit/s, %d fps".format((b - lastBytes) * 8 / 1e6, f - lastFrames) +
                (relay?.let { " · sent %d frames".format(it.sentFrames) } ?: "") +
                (pv?.takeIf { it.width > 0 }?.let { " · preview ${it.width}×${it.height}" } ?: "")
            lastBytes = b; lastFrames = f
            ui.postDelayed(this, 1000)
        }
    }

    override fun onDestroy() {
        if (relay != null) stop("Stopped")
        fanout.preview?.release(); fanout.preview = null
        session?.stop(); session = null
        control?.stop(); control = null
        super.onDestroy()
    }

    companion object {
        private const val REQ_LOCATION = 41
        /** gimbal = cam1, fixed = cam2, reporter = cam5 by default; the Falcon gets its own. */
        private const val DEFAULT_SLOT = "cam3"
    }
}
