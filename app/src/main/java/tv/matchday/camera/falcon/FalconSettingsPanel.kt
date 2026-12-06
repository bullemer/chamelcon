package tv.matchday.camera.falcon

import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import tv.matchday.camera.Tuning

/**
 * How the Falcon films, for two tabs of the Falcon screen (built by [FalconLiveTab]):
 *   [cameraView]  Camera tab: sport mode, follow the play, auto zoom, rotation range, aim, zoom, picture
 *   [sdView]      top of the SD card tab: record / pause / stop, SD quality and format
 * [setStatus] writes the status line under the picture; [statusNow] does so at once (UI thread).
 */
internal class FalconSettingsPanel(
    private val host: FalconHost,
    private val setStatus: (String) -> Unit,
    private val statusNow: (String) -> Unit,
) {
    private val ui get() = host.ui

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
    private lateinit var aimButtons: List<Button>

    val cameraView: View = cameraControls()
    val sdView: View = sdControls()

    /** Camera tab: how the Falcon films. */
    private fun cameraControls() = ui.column().apply {
        addView(ui.section("Sport mode", first = true))
        modeSpinner = ui.spinner(listOf("(connect first)"))
        addView(ui.row(modeSpinner, ui.button("Apply") { applyMode() }))
        settingsNote = ui.note("")
        addView(settingsNote)
        fun box(t: String, change: (Boolean) -> Unit) = ui.check(t).apply {
            // Taps only: showSettings() sets the boxes too.
            setOnClickListener { change(isChecked) }
        }

        addView(ui.section("Following"))
        trackCheck = box("Follow the play") { on -> changeParams(if (on) "The Falcon follows the play" else "The Falcon stands still (fixed picture)") { it.withAutoTracking(on) } }
        zoomCheck = box("Auto zoom") { on -> changeParams(if (on) "Auto zoom on" else "Auto zoom off") { it.withAutoZoom(on) } }
        addView(ui.row(trackCheck, zoomCheck))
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

        addView(ui.section("Aim (hold)"))
        aimButtons = listOf(aimButton("◀", FalconStatus.Aim.LEFT), aimButton("▲", FalconStatus.Aim.UP),
            aimButton("▼", FalconStatus.Aim.DOWN), aimButton("▶", FalconStatus.Aim.RIGHT))
        addView(ui.row(*aimButtons.toTypedArray()))
        addView(ui.note("The Falcon turns while a button is held. Switch \"Follow the play\" off first, or it turns back to the play."))

        addView(ui.section("Zoom"))
        zoomLabel = ui.label("Zoom", size = 13f).apply { setPadding(0, 0, 0, ui.dp(2)) }
        addView(zoomLabel)
        zoomButtons = listOf(
            ui.small("1x") { zoom { it.zoomTo(1) } }, ui.small("2x") { zoom { it.zoomTo(2) } }, ui.small("3x") { zoom { it.zoomTo(3) } },
            ui.small("−") { zoom { it.zoomStep(-1) } }, ui.small("+") { zoom { it.zoomStep(1) } })
        addView(ui.row(*zoomButtons.toTypedArray()))

        addView(ui.section("Picture"))
        flickerSpinner = ui.spinner(flickerIds.map(FalconStatus::flickerLabel))
        onPick(flickerSpinner) { pos ->
            val id = flickerIds.getOrNull(pos) ?: return@onPick
            val now = params ?: return@onPick   // nothing is sent before the Falcon's settings are known
            if (id != now.flicker) changeParams("Anti-flicker: ${FalconStatus.flickerLabel(id)}") { it.withFlicker(id) }
        }
        wbCheck = box("Lock white balance") { on -> lockWhiteBalance(on) }
        addView(ui.note("Anti-flicker (lights in a hall, screens)"))
        addView(ui.row(flickerSpinner, wbCheck))
        timeCheck = box("Time of day in the picture") { on -> changeParams(if (on) "The Falcon writes the time into the picture" else "No time in the picture") { it.withTimeStamp(on) } }
        addView(timeCheck)
        addView(ui.note("The XbotGo logo in the corner cannot be switched off: the Falcon has no setting for it."))
    }

    /** SD card tab, top part: recording on the Falcon's own card. */
    private fun sdControls() = ui.column().apply {
        addView(ui.section("Recording on the Falcon's SD card", first = true))
        recBtn = ui.button("● Record") { record(FalconStatus.RecordCmd.START) }
        pauseBtn = ui.button("Pause") {
            val paused = host.control?.state?.record?.state == FalconStatus.RecState.PAUSED
            record(if (paused) FalconStatus.RecordCmd.RESUME else FalconStatus.RecordCmd.PAUSE)
        }
        stopRecBtn = ui.button("■ Stop") { record(FalconStatus.RecordCmd.STOP) }
        addView(ui.row(recBtn, pauseBtn, stopRecBtn))
        recLine = ui.note("")
        addView(recLine)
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
        formatBtn = ui.button("Format SD card …") { FalconSdFormat.ask(host) { recLine.text = it; setStatus(it) } }
        addView(formatBtn, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(ui.note("The Falcon records only on a card it has formatted itself. A card it cannot use shows red on its display."))
        addView(ui.section("Files on the card"))
    }

    /** Hold-to-move: start on touch, stop on release (also when the finger slides off). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun aimButton(label: String, d: FalconStatus.Aim) = ui.small(label) {}.apply {
        textSize = 20f
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { v.isPressed = true; aim(d, true) }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { v.isPressed = false; aim(d, false) }
            }
            true
        }
    }

    private fun aim(d: FalconStatus.Aim, moving: Boolean) {
        val c = host.control ?: return
        host.bg({ setStatus("Aim not sent: $it") }) { c.aim(d, moving) }
    }

    /** ★: marks a highlight in the Falcon's SD recording (its clips are under SD card). */
    fun markHighlight() {
        val c = host.control ?: return
        host.bg({ setStatus("Highlight not marked: $it") }) {
            val r = c.markHighlight()
            setStatus(when {
                r == null -> "The Falcon did not answer the highlight mark"
                !r.marked -> "Highlights are marked in the SD recording: start ● SD first"
                else -> "★ Highlight ${r.count} marked (clips: SD card tab)"
            })
            host.post { host.render() }
        }
    }

    /** Sport mode, settings and the SD recording controls as the Falcon reports them. */
    fun render() {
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
        formatBtn.isEnabled = connected && s?.sd?.present == true && !active
    }

    // ---------------------------------------------------------------- mode and recording
    private fun applyMode() {
        val c = host.control ?: return
        val m = modeIds.getOrNull(modeSpinner.selectedItemPosition) ?: return
        if (c.state.record?.active == true) { setStatus("Stop recording before changing the mode"); return }
        setStatus("Setting ${FalconStatus.modeLabel(m)} …")
        host.bg({ statusNow("Error: $it") }) { setStatus(if (c.setMode(m)) "Mode set: ${FalconStatus.modeLabel(m)}" else "The Falcon did not accept the mode") }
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
        aimButtons.forEach { it.isEnabled = host.connected }
        zoomLabel.text = s?.zoom?.let { "Now " + FalconStatus.zoomText(it) } ?: ""
        zoomLabel.visibility = if (zoomLabel.text.isEmpty()) View.GONE else View.VISIBLE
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
            // Without a sport mode the Falcon reports no qualities (and an empty name).
            val list = p.resolutions.ifEmpty { listOf(p.resolution) }.filter { it.name.isNotBlank() }
            if (list != qualities || qualitySpinner.adapter.count == 0) {
                qualities = list
                qualitySpinner.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item,
                    list.map { it.name }.ifEmpty { listOf("(choose a sport mode first)") })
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

    fun record(cmd: FalconStatus.RecordCmd) {
        val c = host.control ?: return
        if (cmd == FalconStatus.RecordCmd.START && c.state.sdPresent == false) { recLine.text = "No SD card in the Falcon"; return }
        host.bg({ recLine.text = "The record command did not reach the Falcon: $it" }) { c.record(cmd) }
    }
}

/** Calls [picked] with the position chosen in [sp]. */
internal fun onPick(sp: Spinner, picked: (Int) -> Unit) {
    sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = picked(pos)
        override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
    }
}
