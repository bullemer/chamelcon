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
import de.xbg.chamelcon.Mics
import de.xbg.chamelcon.StreamService
import de.xbg.chamelcon.Tuning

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
    private lateinit var rangeLabel: TextView
    private lateinit var rangeBar: android.widget.SeekBar
    private lateinit var rangeBtn: Button
    private lateinit var formatBtn: Button
    private lateinit var trackCheck: android.widget.CheckBox
    private lateinit var zoomCheck: android.widget.CheckBox
    private lateinit var timeCheck: android.widget.CheckBox
    private lateinit var wbCheck: android.widget.CheckBox
    private lateinit var flickerSpinner: Spinner
    private lateinit var qualitySpinner: Spinner
    private lateinit var codecSpinner: Spinner
    private lateinit var zoomLabel: TextView
    private lateinit var zoomButtons: List<Button>
    private lateinit var settingsNote: TextView
    /** The Falcon's settings for sport mode [rangeMode]; null until read. */
    private var params: FalconStatus.RecordParams? = null
    private val rangeNow get() = params?.rotationRange
    private var rangeMode = -1
    private var rangeLoading = false
    private var flickerIds = listOf(0, 1, 2)
    private var qualities = emptyList<FalconStatus.RecordParams.Resolution>()
    private var wbLocked: Boolean? = null
    private var codec: Int? = null
    private val codecs = listOf(FalconStatus.CODEC_H265, FalconStatus.CODEC_H264)
    private var modeIds: List<Int> = emptyList()
    private var shownModes: List<Int>? = null
    private lateinit var recBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var stopRecBtn: Button
    private lateinit var recLine: TextView
    private lateinit var sendSummary: TextView
    private lateinit var quality: Spinner
    private lateinit var startBtn: Button
    private lateinit var soundSpinner: Spinner
    private lateinit var muteBtn: Button
    private var sounds: List<Mics.Mic> = emptyList()
    private val sound = FalconSound(host.activity) { setStatus(it) }
    private var micCallback: android.media.AudioDeviceCallback? = null
    /** Text of the notification while sending; shown again when the microphone in use changes. */
    private var serviceText: String? = null
    private lateinit var cloudCheck: android.widget.CheckBox
    private lateinit var phoneCheck: android.widget.CheckBox
    private lateinit var cloudLine: TextView
    /** What the phone records of the Falcon's picture: to its own storage, for the cloud, or both. */
    private var recording: de.xbg.chamelcon.cloud.Recording? = null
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
    /** "Record only": the phone records the picture, nothing is sent live. */
    private var recordOnly = false
    /** Destination while sending: its platform may limit the bitrate (see [levels]). */
    private var liveTarget: String? = null
    private var sessionLevels: List<FalconProtocol.Level>? = null
    private var boundProcess = false
    private var lastBytes = 0L; private var lastFrames = 0L
    private var appliedQuality = -1
    override val view: View
    override val scrollsItself get() = true

    /** The stream is being sent to broadcast-control / RTMP, or only recorded by the phone. */
    val sending get() = relay != null || recordOnly
    /** The Falcon's stream is being pulled (for the preview and/or sending). */
    val pulling get() = session != null

    init {
        // The preview stays where it is; only the controls beside it scroll.
        view = android.widget.LinearLayout(host.activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(previewColumn(), android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1.25f).apply { marginEnd = ui.dp(16) })
            addView(android.widget.ScrollView(host.activity).apply { addView(controls().apply { setPadding(0, 0, 0, ui.dp(24)) }) },
                android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        fanout.sound = sound
        refreshSounds()
        // A microphone plugged into the phone or pulled out, also in the middle of a stream.
        micCallback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) = refreshSounds()
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) = refreshSounds()
        }.also { (host.activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).registerAudioDeviceCallback(it, null) }
        quality.setSelection(prefs.getInt("falconQuality", 0).coerceIn(0, FalconProtocol.qualities.size - 1))
    }

    private fun previewColumn() = FrameLayout(host.activity).apply {
        val box = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        previewView = SurfaceView(context)
        box.addView(previewView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        previewMsg = TextView(context).apply { setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; textSize = 14f }
        box.addView(previewMsg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(object : FrameLayout(context) {
            // the largest 16:9 picture that fits into the column, in width and in height
            override fun onMeasure(w: Int, h: Int) {
                var width = MeasureSpec.getSize(w)
                var height = width * 9 / 16
                val room = MeasureSpec.getSize(h)
                if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED && height > room) { height = room; width = height * 16 / 9 }
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            }
        }.apply { addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        previewView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { if (shown) { previewSurfaceReady = true; attachPreview() } }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { previewSurfaceReady = false; detachPreview() }
        })
    }

    private fun controls() = ui.column().apply {
        previewBtn = ui.button("") { togglePreview() }
        addView(previewBtn)
        addView(ui.label("Sport mode", bold = true).apply { setPadding(0, 0, 0, ui.dp(2)) })
        modeSpinner = ui.spinner(listOf("(connect first)"))
        addView(ui.row(modeSpinner, ui.button("Apply") { applyMode() }))

        addView(ui.label("Camera settings", bold = true))
        settingsNote = ui.note("")
        addView(settingsNote)
        fun box(t: String, change: (Boolean) -> Unit) = android.widget.CheckBox(context).apply {
            text = t; setTextColor(Color.WHITE)
            // Taps only: showSettings() sets the boxes too.
            setOnClickListener { change(isChecked) }
        }
        trackCheck = box("Follow the play") { on -> changeParams(if (on) "The Falcon follows the play" else "The Falcon stands still (fixed picture)") { it.withAutoTracking(on) } }
        zoomCheck = box("Auto zoom") { on -> changeParams(if (on) "Auto zoom on" else "Auto zoom off") { it.withAutoZoom(on) } }
        addView(ui.row(trackCheck, zoomCheck))
        timeCheck = box("Time of day in the picture") { on -> changeParams(if (on) "The Falcon writes the time into the picture" else "No time in the picture") { it.withTimeStamp(on) } }
        addView(timeCheck)
        addView(ui.note("The XbotGo logo in the corner cannot be switched off: the Falcon has no setting for it."))
        rangeLabel = ui.label("Rotation range", size = 13f)
        rangeBar = android.widget.SeekBar(context).apply {
            max = Tuning.steps(Tuning.FALCON_RANGE, Tuning.RANGE_STEP); isEnabled = false
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: android.widget.SeekBar, position: Int, fromUser: Boolean) { if (fromUser) renderRange() }
                override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
            })
        }
        rangeBtn = ui.button("Set") { applyRange() }
        addView(rangeLabel)
        addView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(rangeBar, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rangeBtn)
        })
        zoomLabel = ui.label("Zoom", size = 13f)
        addView(zoomLabel)
        zoomButtons = listOf(
            ui.button("1x") { zoom { it.zoomTo(1) } }, ui.button("2x") { zoom { it.zoomTo(2) } }, ui.button("3x") { zoom { it.zoomTo(3) } },
            ui.button("−") { zoom { it.zoomStep(-1) } }, ui.button("+") { zoom { it.zoomStep(1) } })
        addView(ui.row(*zoomButtons.toTypedArray()))
        flickerSpinner = ui.spinner(flickerIds.map(FalconStatus::flickerLabel))
        onPick(flickerSpinner) { pos ->
            val id = flickerIds.getOrNull(pos) ?: return@onPick
            val now = params ?: return@onPick   // nothing is sent before the Falcon's settings are known
            if (id != now.flicker) changeParams("Anti-flicker: ${FalconStatus.flickerLabel(id)}") { it.withFlicker(id) }
        }
        wbCheck = box("Lock white balance") { on -> lockWhiteBalance(on) }
        addView(ui.note("Anti-flicker (lights in a hall, screens)"))
        addView(ui.row(flickerSpinner, wbCheck))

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
        formatBtn = ui.button("Format SD card …") { FalconSdFormat.ask(host) { recLine.text = it; setStatus(it) } }
        addView(formatBtn)
        qualitySpinner = ui.spinner(listOf("(connect first)"))
        onPick(qualitySpinner) { pos ->
            val r = qualities.getOrNull(pos) ?: return@onPick
            val now = params ?: return@onPick
            if (r.id != now.resolution.id) changeParams("SD recording: ${r.name}") { it.withResolution(r) }
        }
        codecSpinner = ui.spinner(codecs.map(FalconStatus::codecLabel))
        onPick(codecSpinner) { pos ->
            val m = codecs.getOrNull(pos) ?: return@onPick
            if (codec != null && m != codec) setCodec(m)
        }
        addView(ui.note("Quality and format of the SD recording (the live picture is not affected)"))
        addView(ui.row(qualitySpinner, codecSpinner))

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
        addView(ui.note("Sound of the stream and of the recording on the phone and in the cloud (the SD card always records the Falcon's own):"))
        soundSpinner = ui.spinner(listOf(FALCON_MIC_LABEL))
        soundSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val key = sounds.getOrNull(pos)?.key ?: return
                // Only a choice by hand is saved (the list falls back by itself while the saved
                // microphone is unplugged, and that must not erase the choice).
                if (key == chosenSound()) return
                prefs.edit().putString("falconMic", key).apply()
                applySound()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        muteBtn = ui.button("Mute sound") {
            sound.muted = !sound.muted
            renderSound()
            setStatus(if (sound.muted) "Sound off: viewers and the phone's recording get silence" else "Sound on")
        }
        addView(ui.row(soundSpinner, muteBtn))
        cloudCheck = android.widget.CheckBox(context).apply {
            text = "Also record to the cloud"; setTextColor(Color.WHITE)
            // Taps only: a checked-change listener would also fire when renderCloud() sets the box.
            setOnClickListener {
                val c = de.xbg.chamelcon.cloud.CloudConfig.setEnabled(host.activity, isChecked)
                if (isChecked && !c.ready) de.xbg.chamelcon.cloud.CloudActivity.open(host.activity)
                renderCloud()
            }
        }
        phoneCheck = android.widget.CheckBox(context).apply {
            text = "Also record to the phone"; setTextColor(Color.WHITE)
            isChecked = de.xbg.chamelcon.cloud.PhoneRecording.wanted(host.activity)
            setOnClickListener {
                de.xbg.chamelcon.cloud.PhoneRecording.setWanted(host.activity, isChecked)
                if (recording != null) setStatus("Applies to the next recording")
                renderCloud()
            }
        }
        addView(phoneCheck)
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
        cloudLine.text = listOfNotNull(
            de.xbg.chamelcon.cloud.PhoneRecording.summary(host.activity).takeIf { phoneCheck.isChecked },
            de.xbg.chamelcon.cloud.CloudActivity.summary(host.activity), uploads).joinToString("\n")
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
    // ---------------------------------------------------------------- sound
    private fun chosenSound(): String {
        val saved = prefs.getString("falconMic", FalconSound.FALCON)
        return sounds.firstOrNull { it.key == saved }?.key ?: if (saved == FalconSound.FALCON) FalconSound.FALCON else Mics.DEFAULT
    }

    private fun refreshSounds() {
        sounds = listOf(Mics.Mic(FalconSound.FALCON, FALCON_MIC_LABEL)) + Mics.available(host.activity).map {
            if (it.key == Mics.DEFAULT) Mics.Mic(it.key, "This phone's microphone (Android chooses)") else it
        }
        soundSpinner.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, sounds.map { it.label })
        soundSpinner.setSelection(sounds.indexOfFirst { it.key == chosenSound() }.coerceAtLeast(0))
        applySound()
    }

    /** Puts the chosen microphone to work; a microphone of the phone needs the permission and, while sending, the service type. */
    private fun applySound() {
        val key = chosenSound()
        val phone = key != FalconSound.FALCON
        val act = host.activity
        if (phone && androidx.core.content.ContextCompat.checkSelfPermission(act, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(act, arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
        if (sound.micKey != key) { sound.micKey = key; sound.release() }  // release: a microphone that failed is tried again
        if (sending) showService()
        renderSound()
    }

    /** The microphone permission was answered: try the phone's microphone again. */
    fun onMicPermission() { sound.release(); if (sending) showService() }

    private fun renderSound() {
        muteBtn.text = if (sound.muted) "Sound is OFF" else "Mute sound"
        muteBtn.backgroundTintList = if (sound.muted) android.content.res.ColorStateList.valueOf(0xFFC62828.toInt()) else null
    }

    /** Keeps the app alive while sending; with a microphone of the phone the service must be of that type too. */
    private fun showService(text: String? = null) {
        text?.let { serviceText = it }
        val t = serviceText ?: return
        runCatching { StreamService.show(host.activity, t, falcon = true, mic = sound.micKey != FalconSound.FALCON) }
    }

    fun shutdown() {
        micCallback?.let { (host.activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(it) }
        micCallback = null
        if (sending) stop("Stopped")
        sound.release()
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
        // The rotation range belongs to the sport mode: read it when the mode is known or changes.
        if (connected && modes != null && modes.current != rangeMode && !rangeLoading) loadRange(modes.current)
        if (!connected) { params = null; wbLocked = null; codec = null; rangeMode = -1 }
        renderRange()
        renderSettings()
        val rec = s?.record
        val recState = rec?.state
        val active = rec?.active == true
        recBtn.isEnabled = connected && (recState == null || recState == FalconStatus.RecState.IDLE)
        pauseBtn.isEnabled = connected && active
        pauseBtn.text = if (recState == FalconStatus.RecState.PAUSED) "Resume" else "Pause"
        stopRecBtn.isEnabled = connected && (active || recState == FalconStatus.RecState.COUNTDOWN)
        recLine.text = when {
            !connected -> "Connect to control recording."
            s?.sdPresent == false -> "No SD card in the Falcon: recording is not possible."
            rec == null -> s?.sd?.text()?.replaceFirstChar { it.uppercase() } ?: ""
            // The card's free space next to the state; a refusal already says what is wrong.
            rec.errorCode != 0 || (rec.active && s?.sd?.full != true) -> rec.text()
            else -> listOfNotNull(rec.text(), s?.sd?.text()).joinToString(" · ")
        }
        // Offered where it is needed: a card the Falcon cannot use. (Setup has it for any card.)
        formatBtn.visibility = if (connected && s?.sd?.present == true && s.sd?.ready == false) View.VISIBLE else View.GONE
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
        if (c.state.record?.active == true) { setStatus("Stop recording before changing the mode"); return }
        setStatus("Setting ${FalconStatus.modeLabel(m)} …")
        host.bg({ status.text = "Error: $it" }) { setStatus(if (c.setMode(m)) "Mode set: ${FalconStatus.modeLabel(m)}" else "The Falcon did not accept the mode") }
    }

    // ---------------------------------------------------------------- rotation range
    private fun sliderRange() = Tuning.fromStep(rangeBar.progress, Tuning.FALCON_RANGE, Tuning.RANGE_STEP)

    private fun renderRange() {
        val now = rangeNow
        // After switching on the Falcon has no sport mode yet and reports empty settings.
        val noMode = params?.mode == 0
        val limited = now != null && now != Tuning.FALCON_NO_LIMIT && !noMode
        // not while the Falcon records on its card: it takes no settings then
        rangeBar.isEnabled = host.connected && limited && host.control?.state?.record?.active != true
        rangeBtn.isEnabled = rangeBar.isEnabled && sliderRange() != now
        rangeLabel.text = "Rotation range (how far the Falcon turns): " + when {
            !host.connected -> "connect first"
            now == null -> if (rangeLoading) "reading …" else "not read"
            noMode -> "choose a sport mode first"
            !limited -> "no limit in this sport mode"
            sliderRange() != now -> "${Tuning.rangeText(sliderRange())} — now ${Tuning.rangeText(now)}, tap Set"
            else -> Tuning.rangeText(now)
        }
    }

    private fun onPick(sp: Spinner, picked: (Int) -> Unit) {
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = picked(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    /** Enables what can be changed now; the values themselves are set by [showSettings]. */
    private fun renderSettings() {
        val s = host.control?.state
        val recording = s?.record?.active == true
        val noMode = params?.mode == 0
        val ready = host.connected && params != null && !noMode
        // The Falcon takes these only while it is not recording on its card.
        listOf<View>(trackCheck, zoomCheck, timeCheck, flickerSpinner, qualitySpinner).forEach { it.isEnabled = ready && !recording }
        codecSpinner.isEnabled = host.connected && codec != null && !recording
        wbCheck.isEnabled = host.connected && wbLocked != null
        zoomButtons.forEach { it.isEnabled = host.connected }
        zoomLabel.text = "Zoom" + (s?.zoom?.let { ": " + FalconStatus.zoomText(it) } ?: "")
        settingsNote.text = when {
            !host.connected -> "Connect to change them."
            params == null -> if (rangeLoading) "Reading the Falcon's settings …" else "The Falcon did not send its settings."
            noMode -> "The Falcon has no sport mode yet: choose one above and tap Apply."
            recording -> "The Falcon is recording: stop the recording to change them."
            else -> "The Falcon keeps them for each sport mode (${FalconStatus.modeLabel(rangeMode)})."
        }
    }

    /** Puts what the Falcon reports on screen. Selecting an entry that is already current triggers no change. */
    private fun showSettings() {
        val p = params
        if (p != null) {
            trackCheck.isChecked = p.autoTracking
            zoomCheck.isChecked = p.autoZoom
            timeCheck.isChecked = p.timeStamp
            if (p.rotationRange != Tuning.FALCON_NO_LIMIT) rangeBar.progress = Tuning.toStep(p.rotationRange, Tuning.FALCON_RANGE, Tuning.RANGE_STEP)
            val ids = (flickerIds + p.flicker).distinct().sorted()
            if (ids != flickerIds || flickerSpinner.adapter.count != ids.size) {
                flickerIds = ids
                flickerSpinner.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, ids.map(FalconStatus::flickerLabel))
            }
            flickerSpinner.setSelection(flickerIds.indexOf(p.flicker).coerceAtLeast(0))
            val list = p.resolutions.ifEmpty { listOf(p.resolution) }
            if (list != qualities) {
                qualities = list
                qualitySpinner.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, list.map { it.name })
            }
            qualitySpinner.setSelection(qualities.indexOfFirst { it.id == p.resolution.id }.coerceAtLeast(0))
        }
        wbLocked?.let { wbCheck.isChecked = it }
        codec?.let { codecSpinner.setSelection(codecs.indexOf(it).coerceAtLeast(0)) }
        renderRange()
        renderSettings()
    }

    private fun loadRange(mode: Int) {
        val c = host.control ?: return
        rangeLoading = true
        host.bg({ rangeLoading = false; rangeMode = mode; showSettings() }) {
            val p = c.recordParams()
            val flicker = c.flickerChoices()
            val wb = c.whiteBalanceLocked()
            val cm = c.recordingCodec()
            c.askZoom()
            host.post {
                rangeLoading = false; rangeMode = mode
                params = p; wbLocked = wb; codec = cm
                if (!flicker.isNullOrEmpty()) flickerIds = flicker
                showSettings()
            }
        }
    }

    /** One setting of the sport mode: sent, then shown as the Falcon reports it. [done] is the status text when it took it. */
    private fun changeParams(done: String, change: (FalconStatus.RecordParams) -> FalconStatus.RecordParams) {
        val c = host.control ?: return
        val before = params
        host.bg({ setStatus("Not changed: $it"); showSettings() }) {
            val p = c.changeRecordParams(change)
            host.post {
                if (p != null) params = p
                showSettings()
                val wanted = before?.let(change)
                setStatus(if (p != null && wanted != null && p.sameSettings(wanted)) done else "The Falcon kept its own setting")
            }
        }
    }

    private fun applyRange() {
        val want = sliderRange()
        rangeBtn.isEnabled = false
        changeParams("Rotation range set: ${Tuning.rangeText(want)}") {
            if (it.rotationRange == Tuning.FALCON_NO_LIMIT) throw IllegalStateException("this sport mode has no rotation limit")
            it.withRotationRange(want)
        }
    }

    private fun lockWhiteBalance(on: Boolean) {
        val c = host.control ?: return
        host.bg({ setStatus("White balance not changed: $it"); showSettings() }) {
            val now = c.lockWhiteBalance(on)
            host.post { if (now != null) wbLocked = now; showSettings(); setStatus(if (wbLocked == true) "White balance locked" else "White balance automatic") }
        }
    }

    private fun setCodec(mode: Int) {
        val c = host.control ?: return
        host.bg({ setStatus("Recording format not changed: $it"); showSettings() }) {
            val now = c.setRecordingCodec(mode)
            host.post { if (now != null) codec = now; showSettings(); setStatus("SD recording format: " + FalconStatus.codecLabel(codec ?: mode)) }
        }
    }

    private fun zoom(command: (FalconControl) -> Unit) {
        val c = host.control ?: return
        host.bg({ setStatus("Zoom not sent: $it") }) { command(c) }
    }

    private fun record(cmd: FalconStatus.RecordCmd) {
        val c = host.control ?: return
        if (cmd == FalconStatus.RecordCmd.START && c.state.sdPresent == false) { recLine.text = "No SD card in the Falcon"; return }
        host.bg({ recLine.text = "The record command did not reach the Falcon: $it" }) { c.record(cmd) }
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
        startRecording(recordOnly = false)
        showService("Falcon → ${de.xbg.chamelcon.Destination.display(target)}")
        host.render()
    }

    /** Records the Falcon's picture as it arrives (no re-encoding) where the switches say; false when it could not start. */
    private fun startRecording(recordOnly: Boolean): Boolean {
        val targets = de.xbg.chamelcon.cloud.Recording.targets(host.activity, recordOnly)
        if (!targets.any) return true
        return runCatching {
            val r = de.xbg.chamelcon.cloud.Recording(host.activity, "falcon", expectAudio = true, targets) { setStatus(it) }
            recording = r; fanout.recorder = de.xbg.chamelcon.cloud.FalconRecordingSink(r)
        }.onFailure { setStatus("The recording could not start: ${it.message}") }.isSuccess
    }

    /** Record only: the phone records the Falcon's picture (own storage, cloud or both), nothing is sent live. */
    private fun startRecordOnly() {
        recordOnly = true
        if (!ensureSession() || !startRecording(recordOnly = true)) { stop("Not started"); return }
        val where = recording?.targets?.label() ?: "the phone"
        setStatus("Recording to $where (no live stream)")
        showService("Falcon → recording to $where")
        host.render()
    }

    private fun stop(text: String) {
        recordOnly = false
        liveTarget = null
        fanout.recorder = null
        val saved = recording?.takeIf { it.targets.phone }?.let { "Recording saved on the phone: " + de.xbg.chamelcon.cloud.PhoneRecording.place(host.activity) }
        recording?.stop(); recording = null
        fanout.relay = null
        relay?.stop(); relay = null
        if (boundProcess) { host.net.unbindProcess(); boundProcess = false }
        serviceText = null
        StreamService.stop(host.activity, falcon = true)
        sound.release()
        stopSessionIfIdle()
        status.text = listOfNotNull(text, saved).joinToString(" · ")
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
                (recording?.let { " · recording: ${it.summary}" } ?: "") +
                (if (sending && sound.muted) " · SOUND OFF" else if (sending && sound.micKey != FalconSound.FALCON) " · sound: phone" else "") +
                (pv?.takeIf { it.width > 0 }?.let { " · preview ${it.width}×${it.height}" } ?: "")
            lastBytes = b; lastFrames = f
            handler.postDelayed(this, 1000)
        }
    }

    companion object {
        const val REQ_MIC = 42
        private const val FALCON_MIC_LABEL = "Falcon's microphone"
    }
}
