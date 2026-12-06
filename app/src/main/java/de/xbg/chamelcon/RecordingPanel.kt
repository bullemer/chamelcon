package de.xbg.chamelcon

import android.widget.LinearLayout
import android.widget.TextView
import com.pedro.library.generic.GenericStream

/**
 * Recording beside the stream (or alone) on the phone camera / Chameleon screen: the switches
 * "Also record to the phone / to the cloud", the recording and upload line, and the recording
 * itself. Part of [MainActivity].
 */
internal class RecordingPanel(private val a: MainActivity) {
    private fun toast(msg: String) = a.toast(msg)

    private lateinit var cloudRecord: android.widget.CheckBox
    private lateinit var phoneRecord: android.widget.CheckBox
    private lateinit var cloudSummary: TextView
    private val recordController = de.xbg.chamelcon.cloud.RecordingController()
    /** What is recorded beside the stream (or alone): to the phone, for the cloud, or both. */
    var recording: de.xbg.chamelcon.cloud.Recording? = null
        private set

    fun setup() {
        val recordBox = a.findViewById<LinearLayout>(R.id.recordBox)
        val ui = de.xbg.chamelcon.falcon.FalconUi(a)
        cloudRecord = android.widget.CheckBox(a).apply {
            text = "Also record to the cloud"; setTextColor(android.graphics.Color.WHITE); textSize = 13f
            // Taps only: a checked-change listener would also fire when refreshCloudSummary() sets the box.
            setOnClickListener {
                val c = de.xbg.chamelcon.cloud.CloudConfig.setEnabled(a, isChecked)
                if (isChecked && !c.ready) de.xbg.chamelcon.cloud.CloudActivity.open(a)
                refreshCloudSummary()
            }
        }
        phoneRecord = android.widget.CheckBox(a).apply {
            text = "Also record to the phone"; setTextColor(android.graphics.Color.WHITE); textSize = 13f
            isChecked = de.xbg.chamelcon.cloud.PhoneRecording.wanted(a)
            setOnClickListener {
                de.xbg.chamelcon.cloud.PhoneRecording.setWanted(a, isChecked)
                if (recording != null) toast("Applies to the next recording")
                refreshCloudSummary()
            }
        }
        cloudSummary = ui.note("")
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cloudRecord, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.button("Cloud …") { de.xbg.chamelcon.cloud.CloudActivity.open(a) })
        }
        recordBox.addView(phoneRecord)
        recordBox.addView(row)
        recordBox.addView(cloudSummary)
        refreshCloudSummary()
    }

    fun refreshCloudSummary() {
        if (!::cloudRecord.isInitialized) return
        val c = de.xbg.chamelcon.cloud.CloudConfig.load(a)
        if (cloudRecord.isChecked != c.enabled) cloudRecord.isChecked = c.enabled
        val uploads = de.xbg.chamelcon.cloud.CloudUploads.statusLine(a)
        cloudSummary.text = (recording?.let { "Recording: ${it.summary}" } ?: listOfNotNull(
            de.xbg.chamelcon.cloud.PhoneRecording.summary(a).takeIf { phoneRecord.isChecked },
            de.xbg.chamelcon.cloud.CloudActivity.summary(a)).joinToString("\n")) +
            (uploads?.let { "\n$it" } ?: "")
        cloudSummary.setTextColor(android.graphics.Color.parseColor(if (uploads?.startsWith("⚠") == true) "#FFB74D" else "#9E9E9E"))
    }

    /** Keeps the recording and upload line current while the screen is visible. */
    private val cloudTick = object : Runnable {
        override fun run() { refreshCloudSummary(); cloudHandler.postDelayed(this, 3000) }
    }
    private val cloudHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Screen visible: refresh the line every 3 s. */
    fun resume() { cloudHandler.removeCallbacks(cloudTick); cloudHandler.post(cloudTick) }

    fun pause() = cloudHandler.removeCallbacks(cloudTick)

    /** Records the stream's encoded frames (no second encoder) where the switches say. */
    fun startRecording(s: GenericStream, recordOnly: Boolean) {
        if (recording != null) return
        val targets = de.xbg.chamelcon.cloud.Recording.targets(a, recordOnly)
        if (!targets.any) return
        try {
            val r = de.xbg.chamelcon.cloud.Recording(a, a.role.key, expectAudio = true, targets) { msg -> a.runOnUiThread { toast(msg); refreshCloudSummary() } }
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

    fun stopRecording() {
        val r = recording ?: return
        recording = null
        a.stream?.let { if (it.isRecording) it.stopRecord() }
        r.stop()  // no-op when stopRecord() already did it
        if (r.targets.phone) toast("Recording saved on the phone: ${de.xbg.chamelcon.cloud.PhoneRecording.place(a)}")
        refreshCloudSummary()
    }
}
