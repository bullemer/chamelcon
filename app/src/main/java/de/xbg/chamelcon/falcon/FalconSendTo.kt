package de.xbg.chamelcon.falcon

import android.text.InputType
import android.widget.EditText
import android.widget.Spinner
import de.xbg.chamelcon.Destination
import de.xbg.chamelcon.DestinationPicker
import de.xbg.chamelcon.StreamTarget

/**
 * "Send to" of the Falcon screen (Live tab): Matchday Control Center over SRT (address, camera
 * slot, password) or a live platform / URL / record only ([DestinationPicker]).
 */
class FalconSendTo(private val host: FalconHost) {
    private val ui = host.ui
    private val prefs = host.prefs
    private val bcHost: EditText = ui.edit("Laptop address, or paste the srt:// link", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
    private val camera: Spinner = ui.spinner(StreamTarget.cameras)
    private val bcPassword: EditText = ui.password("Camera password (only if set on the laptop)")
    private val matchday = ui.column().apply {
        addView(ui.label("Matchday Control Center address", size = 13f))
        addView(bcHost)
        addView(ui.label("Camera slot in the Control Center", size = 13f))
        addView(camera)
        addView(bcPassword)
        addView(ui.note("Address and password are shared with the other camera screens."))
    }
    private val picker = DestinationPicker(host.activity, prefs, "falcon", matchday, "falconOut")
    val view get() = picker.view

    /** Called when the destination changed (the Start button names it). */
    var onChange: (() -> Unit)?
        get() = picker.onChange
        set(v) { picker.onChange = v }

    init {
        camera.setSelection(StreamTarget.cameras.indexOf(prefs.getString("falconCamera", DEFAULT_SLOT)).coerceAtLeast(0))
        bcHost.setText(prefs.getString("srtHost", ""))
        bcPassword.setText(prefs.getString("srtPassword", ""))
    }

    private val toMatchday get() = picker.isMatchday
    private val slot get() = StreamTarget.cameras[camera.selectedItemPosition.coerceAtLeast(0)]

    fun save() = picker.save().let { prefs.edit() }
        .putString("falconCamera", slot)
        // shared with the other screens: one Control Center address for all cameras
        .putString("srtHost", bcHost.text.toString().trim())
        .putString("srtPassword", bcPassword.text.toString().trim())
        .apply()

    /** Short name for the Start button: "YouTube", "Control Center cam3", "Record only". */
    fun shortName(): String = when {
        toMatchday -> "Control Center $slot"
        picker.selected == Destination.Platform.RECORD -> "Record only"
        picker.selected == Destination.Platform.URL -> picker.target()?.let(Destination::display) ?: "URL"
        else -> picker.selected.label
    }

    /** One line for the status: where the picture goes. */
    fun summary(): String = if (toMatchday) {
        val h = bcHost.text.toString().trim()
        if (h.isEmpty()) "To the Control Center: enter its address under Live" else "To the Control Center $h as $slot"
    } else {
        if (picker.target() == null) "To ${picker.selected.label}: ${picker.problem()}"
        else if (picker.target() == Destination.RECORD_ONLY) "Record only, nothing is sent live"
        else "To ${picker.summary()}"
    }

    fun outputProblem() = if (toMatchday) "Enter the Control Center address under Live → Send to"
        else picker.problem().ifEmpty { "Only rtmp(s):// or srt:// work for the Falcon" } + " (Live → Send to)"

    /** URL for the relay, or null when the destination is missing or invalid. */
    fun outputTarget(): String? = if (toMatchday) controlCenter()?.url() else
        picker.target()?.takeIf {  // what the relay can send, or record only
            it == Destination.RECORD_ONLY || Regex("^(rtmps?|srt)://.+", RegexOption.IGNORE_CASE).matches(it)
        }

    private fun controlCenter(): StreamTarget.Srt? = runCatching {
        StreamTarget.parseSrt(bcHost.text.toString().trim())?.let { l ->  // a pasted srt:// link
            bcHost.setText(if (l.port == StreamTarget.SRT_PORT) l.host else "${l.host}:${l.port}")
            if (l.cameraPassword.isNotEmpty()) bcPassword.setText(l.cameraPassword)
            prefs.edit().putInt("srtLatency", l.latencyMs).putString("srtPassphrase", l.passphrase).apply()
        }
        val (h, p) = StreamTarget.address(bcHost.text.toString().trim())
        StreamTarget.Srt(h, p, slot, prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS),
            prefs.getString("srtPassphrase", "") ?: "", bcPassword.text.toString().trim())
    }.getOrNull()?.takeIf { it.validate() == null }

    companion object {
        /** gimbal = cam1, fixed = cam2, reporter = cam5 by default; the Falcon gets its own. */
        private const val DEFAULT_SLOT = "cam3"
    }
}
