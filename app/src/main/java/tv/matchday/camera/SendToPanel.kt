package tv.matchday.camera

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.core.widget.doAfterTextChanged

/**
 * "Send to" on the phone camera / Chameleon screen: one list with Matchday Control Center
 * (the SRT fields: address, camera slot, latency, passwords) or a platform, URL or record only;
 * and the stream address built from it. Part of [MainActivity].
 */
internal class SendToPanel(private val a: MainActivity) {
    private val prefs get() = a.prefs
    private val role get() = a.role
    private fun toast(msg: String) = a.toast(msg)
    private fun refreshLink() = a.dashboard.refreshLink()

    lateinit var destination: DestinationPicker
        private set
    private lateinit var srtBox: LinearLayout
    private lateinit var srtHost: EditText
    lateinit var srtCamera: Spinner
        private set
    lateinit var srtLatency: EditText
        private set
    private lateinit var srtPassphrase: EditText
    private lateinit var srtPassword: EditText
    /** Finds the Control Center on the network; runs while the screen is visible. */
    lateinit var search: ControlCenterSearch
        private set

    val isInitialized get() = ::destination.isInitialized

    fun bind() {
        srtBox = a.findViewById(R.id.srtBox)
        srtHost = a.findViewById(R.id.srtHost)
        srtCamera = a.findViewById(R.id.srtCamera)
        srtLatency = a.findViewById(R.id.srtLatency)
        srtPassphrase = a.findViewById(R.id.srtPassphrase)
        srtPassword = a.findViewById(R.id.srtPassword)
        search = ControlCenterSearch(a, srtHost) {
            useSrt && !a.streamer.wantStream && a.stream?.isStreaming != true && a.stream?.isRecording != true
        }
        srtBox.addView(search.view, srtBox.indexOfChild(srtHost) + 1)
    }

    /** YouTube / Facebook / Twitch / URL picker in place of the plain URL field. */
    fun setupDestination() {
        // One list: Matchday Control Center (the SRT fields of the layout) or a platform / URL / record only.
        val sendToBox = a.findViewById<LinearLayout>(R.id.sendToBox)
        sendToBox.removeView(srtBox)
        destination = DestinationPicker(a, prefs, "main", srtBox, "protocol")
        destination.onChange = { refreshLink(); a.refreshStartLabel() }
        sendToBox.addView(destination.view)
    }

    /** Matchday Control Center is chosen under Send to. */
    val useSrt get() = if (::destination.isInitialized) destination.isMatchday else prefs.getString("protocol", "srt") == "srt"

    fun setupSrtFields() {
        srtCamera.adapter = ArrayAdapter(a, R.layout.spinner_item,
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

    /** "Save" under the SRT fields, and the link to the dashboard following every edit. */
    fun setupSrtListeners() {
        a.findViewById<Button>(R.id.saveSrt).setOnClickListener {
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
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { refreshLink(); a.refreshStartLabel() }
            override fun onNothingSelected(p: AdapterView<*>?) = refreshLink()
        }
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

    /** The camera slot chosen in the SRT fields. */
    fun selectedCamera(): String = StreamTarget.cameras[srtCamera.selectedItemPosition.coerceAtLeast(0)]

    /** URL for RootEncoder, or null (with a toast) when the input is invalid. */
    fun streamTarget(): String? {
        if (useSrt) {
            val t = srtSettings()
            t.validate()?.let { toast(it); return null }
            return t.url()
        }
        val target = destination.target() ?: run { toast(destination.problem()); return null }
        if (target == Destination.RECORD_ONLY) return target  // MP4 takes H.264 and H.265
        // Facebook and Twitch take up to 1080p; at 1080p the app's bitrate is within their limit.
        Destination.platformOf(target)?.takeIf { it.maxHeight in 1 until a.quality.height }?.let { p ->
            toast("${p.label} takes up to ${p.maxHeight}p: choose ${p.maxHeight}p or less under Resolution")
            return null
        }
        Destination.platformOf(target)?.takeIf { it.maxBitrate in 1 until a.videoBitrate() }?.let { p ->
            toast("${p.label} takes up to %.0f Mbit/s: choose 30 frames per second or a lower resolution".format(p.maxBitrate / 1e6))
            return null
        }
        if (a.hevc && !target.startsWith("srt://", ignoreCase = true)) {
            toast("${destination.selected.label} needs H.264: switch the codec from H.265 to H.264")
            return null
        }
        return target
    }

    fun saveSrtFields() {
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

    /** The SRT target as typed, only when it matches what is saved for this mode. */
    fun savedModeTarget() = validSrtFields()?.takeIf {
        srtHost.text.toString().trim() == prefs.getString("srtHost", "")
            && it.camera == prefs.getString("srtCamera_${role.key}", prefs.getString("srtCamera", role.defaultSlot))
            && it.cameraPassword == prefs.getString("srtPassword", "") && it.passphrase == prefs.getString("srtPassphrase", "")
            && it.latencyMs == prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS)
    }
}
