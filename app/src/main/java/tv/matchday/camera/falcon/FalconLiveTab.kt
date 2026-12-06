package tv.matchday.camera.falcon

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
import tv.matchday.camera.Mics
import tv.matchday.camera.StreamService

/**
 * The Falcon's picture and what is done with it. Builds several parts of the Falcon screen:
 *   [previewPane]  preview (always on screen, left), with live/recording badges and data rates
 *   [actionBar]    Start/Stop sending, SD record, mute, preview on/off, status line
 *   [view]         Live tab: send to, stream quality, sound, recording on the phone / in the cloud
 *   [cameraView]   Camera tab: sport mode, follow the play, zoom, rotation range, picture
 *   [sdView]       top of the SD card tab: record / pause / stop, SD quality and format
 *
 * The Camera and SD card parts are [FalconSettingsPanel]; the pull session, preview, relay and
 * the phone's recording are [FalconPhoneSender].
 */
class FalconLiveTab(host: FalconHost) : FalconTab(host) {
    private val prefs get() = host.prefs
    internal val handler = Handler(Looper.getMainLooper())

    internal lateinit var quality: Spinner
    private lateinit var startBtn: Button
    private lateinit var soundSpinner: Spinner
    private lateinit var muteBtn: Button
    private var sounds: List<Mics.Mic> = emptyList()
    internal val sound = FalconSound(host.activity) { setStatus(it) }
    private var micCallback: android.media.AudioDeviceCallback? = null
    /** Text of the notification while sending; shown again when the microphone in use changes. */
    internal var serviceText: String? = null
    private lateinit var cloudCheck: android.widget.CheckBox
    private lateinit var phoneCheck: android.widget.CheckBox
    private lateinit var cloudLine: TextView
    internal lateinit var status: TextView
    internal lateinit var stats: TextView
    internal lateinit var previewView: SurfaceView
    internal lateinit var previewMsg: TextView
    private lateinit var previewBtn: Button
    private lateinit var liveBadge: TextView
    private lateinit var sdBadge: TextView
    private lateinit var sdRecBtn: Button
    private lateinit var markBtn: Button
    private lateinit var coverBox: FrameLayout
    private lateinit var sendFrom: Spinner
    private lateinit var selfQuality: Spinner
    private lateinit var directBox: android.widget.LinearLayout
    private lateinit var phoneBox: android.widget.LinearLayout
    /** Where the stream goes (Live tab). */
    lateinit var sendTo: FalconSendTo; private set

    private var shown = false
    internal var previewSurfaceReady = false
    internal val previewOn get() = prefs.getBoolean("falconPreview", true)
    private val sender = FalconPhoneSender(this, host)
    private val settings: FalconSettingsPanel
    override val view: View
    val previewPane: View
    val actionBar: View
    val cameraView: View
    val sdView: View

    /** The stream is being sent to broadcast-control / RTMP, or only recorded by the phone. */
    val sending get() = sender.sending
    /** The Falcon's stream is being pulled (for the preview and/or sending). */
    val pulling get() = sender.pulling

    init {
        previewPane = previewColumn()
        actionBar = actions()
        view = liveControls()
        settings = FalconSettingsPanel(host, ::setStatus) { status.text = it }
        cameraView = settings.cameraView
        sdView = settings.sdView
        sender.fanout.sound = sound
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
        fun badge(color: Int) = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3)); setBackgroundColor(color); visibility = View.GONE
        }
        liveBadge = badge(0xFFC62828.toInt())
        sdBadge = badge(0xCC000000.toInt())
        // The Falcon draws into the corners itself: scoreboard top left, time of day bottom left,
        // logo bottom right. So the badges go top right and the data rates bottom centre.
        stats = TextView(context).apply { setTextColor(Color.WHITE); textSize = 11f; setBackgroundColor(0x88000000.toInt()); setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2)) }
        box.addView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = Gravity.END
            addView(liveBadge, android.widget.LinearLayout.LayoutParams(-2, -2))
            addView(sdBadge, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.dp(4) })
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, ui.dp(6), ui.dp(6), 0) })
        box.addView(stats, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, ui.dp(6)) })
        // The pitch photos while the boundary is set (see FalconHost.cover).
        coverBox = FrameLayout(context).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }
        box.addView(coverBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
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
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        previewView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { if (shown) { previewSurfaceReady = true; sender.attachPreview() } }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { previewSurfaceReady = false; sender.detachPreview() }
        })
    }

    /** Covers the preview with [v] (or shows the preview again with null). */
    fun cover(v: View?) {
        coverBox.removeAllViews()
        if (v != null) coverBox.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        coverBox.visibility = if (v == null) View.GONE else View.VISIBLE
    }

    /** Under the preview: the main buttons and the last message. */
    private fun actions() = ui.column().apply {
        startBtn = ui.small("Start sending") {
            when {
                sending -> sender.stop("Stopped")
                direct && selfLiveOn -> stopDirect()
                direct -> startDirect()
                else -> sender.start()
            }
        }
        sdRecBtn = ui.small("● SD") {
            val active = host.control?.state?.record?.let { it.active || it.state == FalconStatus.RecState.COUNTDOWN } == true
            settings.record(if (active) FalconStatus.RecordCmd.STOP else FalconStatus.RecordCmd.START)
        }
        markBtn = ui.small("★") { settings.markHighlight() }.apply { contentDescription = "Mark a highlight in the SD recording" }
        muteBtn = ui.small("Mute") {
            sound.muted = !sound.muted
            renderSound()
            setStatus(if (sound.muted) "Sound off: viewers and the phone's recording get silence" else "Sound on")
        }
        previewBtn = ui.small("") { sender.togglePreview() }.apply { contentDescription = "Preview on or off" }
        addView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            fun lp(w: Float) = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, w)
            startBtn.maxLines = 1; startBtn.ellipsize = android.text.TextUtils.TruncateAt.END
            addView(startBtn, lp(2.2f)); addView(sdRecBtn, lp(0.9f)); addView(markBtn, lp(0.8f)); addView(muteBtn, lp(0.9f)); addView(previewBtn, lp(1f))
        })
        // One line, so a long message does not shrink the preview.
        status = TextView(context).apply {
            setTextColor(Color.parseColor("#80CBC4")); textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(ui.dp(4), 0, ui.dp(4), 0)
        }
        addView(status)
    }

    /** Live tab: where the picture goes, how, with which sound, and what is recorded. */
    private fun liveControls() = ui.column().apply {
        addView(ui.section("Send to", first = true))
        sendTo = FalconSendTo(host)
        sendTo.onChange = { host.render() }
        sendTo.busy = { sending }
        addView(sendTo.view)

        // Who sends: this phone (it pulls the Falcon's picture and forwards it) or the Falcon itself.
        addView(ui.section("Sent by"))
        sendFrom = ui.spinner(listOf("This phone", "The Falcon itself (phone not needed)"))
        sendFrom.setSelection(if (direct) 1 else 0)
        onPick(sendFrom) { pos ->
            val d = pos == 1
            if (d == direct) return@onPick
            if (sending || selfLiveOn) { sendFrom.setSelection(if (direct) 1 else 0); setStatus("Stop the stream before changing who sends it"); return@onPick }
            prefs.edit().putBoolean("falconDirect", d).apply()
            showSendFrom(); host.render()
        }
        addView(sendFrom)
        directBox = ui.column().apply {
            addView(ui.note("The Falcon sends to the address above on its own: this phone can be closed or leave. " +
                "The Falcon needs internet for that (a Wi-Fi with internet or this phone's hotspot; not its own hotspot). " +
                "Sound: the Falcon's microphone. The scoreboard is in the picture."))
            addView(ui.section("Quality of the Falcon's stream"))
            selfQuality = ui.spinner(FalconStatus.SelfQuality.entries.map { it.label })
            selfQuality.setSelection(prefs.getInt("falconSelfQuality", 0).coerceIn(0, FalconStatus.SelfQuality.entries.size - 1))
            onPick(selfQuality) { pos -> prefs.edit().putInt("falconSelfQuality", pos).apply() }
            addView(selfQuality)
            addView(ui.note("Recording on the phone or in the cloud is not possible this way (nothing comes to the phone). The SD card can record at the same time."))
        }
        addView(directBox)
        phoneBox = ui.column()
        addView(phoneBox)
        phoneBox.apply {
        addView(ui.section("Stream quality"))
        quality = ui.spinner(FalconProtocol.qualities.map { it.first().label })
        quality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = sender.applyQuality()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        addView(quality)
        addView(ui.note("The Falcon encodes the stream, the phone forwards it unchanged. Lower it if the Wi-Fi or the upload is weak."))

        addView(ui.section("Sound"))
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
        addView(soundSpinner)
        addView(ui.note("For the stream and the recordings on the phone and in the cloud. The SD card always records the Falcon's own sound. Mute: button under the picture."))

        addView(ui.section("Record"))
        phoneCheck = ui.check("Also record to the phone").apply {
            isChecked = tv.matchday.camera.cloud.PhoneRecording.wanted(host.activity)
            setOnClickListener {
                tv.matchday.camera.cloud.PhoneRecording.setWanted(host.activity, isChecked)
                if (sender.recording != null) setStatus("Applies to the next recording")
                renderCloud()
            }
        }
        cloudCheck = ui.check("Also record to the cloud").apply {
            // Taps only: a checked-change listener would also fire when renderCloud() sets the box.
            setOnClickListener {
                val c = tv.matchday.camera.cloud.CloudConfig.setEnabled(host.activity, isChecked)
                if (isChecked && !c.ready) tv.matchday.camera.cloud.CloudActivity.open(host.activity)
                renderCloud()
            }
        }
        addView(phoneCheck)
        addView(ui.row(cloudCheck, ui.button("Cloud …") { tv.matchday.camera.cloud.CloudActivity.open(host.activity) }))
        cloudLine = ui.note("")
        addView(cloudLine)
        addView(ui.note("Recording on the Falcon's own SD card: SD card tab, or ● SD under the picture."))
        }
        showSendFrom()
    }

    private fun showSendFrom() {
        directBox.visibility = if (direct) View.VISIBLE else View.GONE
        phoneBox.visibility = if (direct) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- the Falcon streams by itself
    private val direct get() = prefs.getBoolean("falconDirect", false)
    private val selfLiveOn get() = host.control?.state?.selfLive == FalconStatus.SelfLive.LIVE
    private var selfFailShown = false
    private var selfLiveSeen = false

    private fun startDirect() {
        val c = host.control ?: return
        val url = sendTo.directTarget() ?: run { setStatus(sendTo.directProblem()); host.showTab("Live"); return }
        host.saveSettings()
        val q = FalconStatus.SelfQuality.entries[selfQuality.selectedItemPosition.coerceAtLeast(0)]
        prefs.edit().putString("falconSelfName", sendTo.shortName()).apply()
        val noInternet = host.net.pathTo(host.address).via == FalconNet.Via.FALCON_HOTSPOT && !url.contains("://192.168.") && !url.contains("://10.")
        setStatus("Asking the Falcon to go live …" + if (noInternet) " (on its own hotspot the Falcon has no internet)" else "")
        selfFailShown = false
        host.bg({ setStatus("The Falcon did not start: $it") }) { c.selfLiveStart(url, q) }
    }

    private fun stopDirect() {
        val c = host.control ?: return
        host.bg({ setStatus("Not stopped: $it") }) { c.selfLiveStop(); setStatus("The Falcon's stream is stopped") }
    }

    fun setStatus(t: String) = host.post { status.text = t }

    private fun renderCloud() {
        val c = tv.matchday.camera.cloud.CloudConfig.load(host.activity)
        if (cloudCheck.isChecked != c.enabled) cloudCheck.isChecked = c.enabled
        val uploads = tv.matchday.camera.cloud.CloudUploads.statusLine(host.activity)
        cloudLine.text = listOfNotNull(
            tv.matchday.camera.cloud.PhoneRecording.summary(host.activity).takeIf { phoneCheck.isChecked },
            tv.matchday.camera.cloud.CloudActivity.summary(host.activity), uploads).joinToString("\n")
        cloudLine.setTextColor(Color.parseColor(if (uploads?.startsWith("⚠") == true) "#FFB74D" else "#9E9E9E"))
    }

    /** Keeps the upload line current while the tab is shown. */
    private val cloudTick = object : Runnable {
        override fun run() { renderCloud(); handler.postDelayed(this, 3000) }
    }

    // ---------------------------------------------------------------- tab lifecycle
    /** The screen is visible: the preview is on every tab. */
    fun onScreenStarted() {
        shown = true
        handler.removeCallbacks(cloudTick); handler.post(cloudTick)
        if (previewView.holder.surface?.isValid == true) { previewSurfaceReady = true; sender.attachPreview() }
    }

    /** The screen went to the background: without live sending nothing needs to run. */
    fun onScreenStopped() {
        shown = false; previewSurfaceReady = false
        handler.removeCallbacks(cloudTick)
        sender.detachPreview()
        sender.stopPullUnlessSending()
    }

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
        muteBtn.text = if (sound.muted) "Sound OFF" else "Mute"
        tint(muteBtn, if (sound.muted) 0xFFC62828.toInt() else null)
    }

    /** Colours a button; null = the theme's normal colour again. */
    private fun tint(b: Button, color: Int?) {
        if (b.getTag(R_TINT) == null) b.setTag(R_TINT, b.backgroundTintList ?: android.content.res.ColorStateList.valueOf(0xFF424242.toInt()))
        b.backgroundTintList = color?.let { android.content.res.ColorStateList.valueOf(it) } ?: b.getTag(R_TINT) as android.content.res.ColorStateList
    }

    /** Keeps the app alive while sending; with a microphone of the phone the service must be of that type too. */
    internal fun showService(text: String? = null) {
        text?.let { serviceText = it }
        val t = serviceText ?: return
        runCatching { StreamService.show(host.activity, t, falcon = true, mic = sound.micKey != FalconSound.FALCON) }
    }

    /** The screen is closed. */
    fun shutdown() {
        micCallback?.let { (host.activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(it) }
        micCallback = null
        if (sending) sender.stop("Stopped")
        sound.release()
        sender.shutdown()
        handler.removeCallbacks(cloudTick)
    }

    override fun render() {
        val s = host.control?.state
        val connected = host.connected
        settings.render()
        val rec = s?.record
        val recState = rec?.state
        val active = rec?.active == true
        val sdBusy = active || recState == FalconStatus.RecState.COUNTDOWN
        sdRecBtn.isEnabled = connected && (sdBusy || s?.sdPresent != false)
        sdRecBtn.text = if (sdBusy) "■ SD" else "● SD"
        markBtn.isEnabled = connected && active
        markBtn.text = rec?.marks?.takeIf { active && it > 0 }?.let { "★ $it" } ?: "★"
        tint(sdRecBtn, if (sdBusy) 0xFFB71C1C.toInt() else null)
        sdBadge.visibility = if (connected && rec != null && (sdBusy || rec.saving)) View.VISIBLE else View.GONE
        sdBadge.text = "SD  " + (rec?.text() ?: "") + (rec?.marks?.takeIf { it > 0 }?.let { "  ★ $it" } ?: "")
        val selfLive = s?.selfLive == FalconStatus.SelfLive.LIVE
        val selfName = prefs.getString("falconSelfName", null) ?: sendTo.shortName()
        val recordOnly = sender.recordOnly
        startBtn.isEnabled = connected || sending
        startBtn.text = when {
            recordOnly -> "■ Stop recording"
            sending -> "■ Stop sending"
            direct && selfLive -> "■ Stop the Falcon's stream"
            direct -> "▶ Falcon goes live: ${sendTo.shortName()}"
            host.outputTarget() == tv.matchday.camera.Destination.RECORD_ONLY -> "● Start recording"
            else -> "▶ Go live: ${sendTo.shortName()}"
        }
        tint(startBtn, if (sending || (direct && selfLive)) 0xFFC62828.toInt() else 0xFF2E7D32.toInt())
        // The Falcon's own stream also shows when it was started earlier (or by another phone).
        liveBadge.visibility = if (sending || selfLive) View.VISIBLE else View.GONE
        liveBadge.text = when {
            sending && recordOnly -> "● REC  phone"
            sending -> "● LIVE  ${sendTo.shortName()}" + if (sound.muted) "  ·  NO SOUND" else ""
            else -> "● LIVE from the Falcon  ·  $selfName"
        }
        if (direct && selfLive && !selfLiveSeen) setStatus("The Falcon is live on its own: this phone can be closed")
        selfLiveSeen = selfLive
        if (s?.selfLiveFailed == true && !selfFailShown) {
            selfFailShown = true
            setStatus("The Falcon could not start: check the key/address and its internet")
        }
        previewBtn.text = if (previewOn) "👁 On" else "👁 Off"
        if (!previewOn) previewMsg.text = "Preview off" else if (!pulling) previewMsg.text = if (connected) "Starting preview …" else "Connect to see the picture"
        // Pull only when someone looks at it (preview on screen) or it is being sent.
        if (connected && !pulling && ((previewOn && previewSurfaceReady) || sending)) sender.ensureSession()
    }

    companion object {
        const val REQ_MIC = 42
        /** View tag holding a button's own colour (see tint). */
        private val R_TINT = tv.matchday.camera.R.id.tint_original
        private const val FALCON_MIC_LABEL = "Falcon's microphone"
    }
}
