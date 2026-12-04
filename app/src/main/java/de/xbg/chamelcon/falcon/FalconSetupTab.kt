package de.xbg.chamelcon.falcon

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import de.xbg.chamelcon.StreamTarget

/**
 * Setup tab: Falcon address and id, where the live stream goes, and the Wi-Fi networks the
 * Falcon joins (list of networks it sees, password dialog, forget).
 */
class FalconSetupTab(host: FalconHost) : FalconTab(host) {
    private val prefs get() = host.prefs
    private lateinit var hostField: EditText
    private lateinit var idField: EditText
    private lateinit var outMode: Spinner
    private lateinit var camera: Spinner
    private lateinit var destination: de.xbg.chamelcon.DestinationPicker
    private lateinit var srtInfo: TextView
    private lateinit var bcHost: EditText
    private lateinit var bcPassword: EditText
    private lateinit var wifiBox: LinearLayout
    private lateinit var wifiResult: TextView
    private lateinit var sdLine: TextView
    private var sdShown: String? = null
    private lateinit var hotspotName: TextView
    private lateinit var hotspotPass: TextView
    private lateinit var showPassBtn: android.widget.Button
    private lateinit var joinBtn: android.widget.Button
    private lateinit var hotspotResult: TextView
    private var passVisible = false
    override val view: View

    init {
        view = build()
        hostField.setText(prefs.getString("falconHost", FalconProtocol.DEFAULT_HOST))
        idField.setText(prefs.getString("falconId", ""))
        outMode.setSelection(if (prefs.getString("falconOut", "srt") == "srt") 0 else 1)
        camera.setSelection(StreamTarget.cameras.indexOf(prefs.getString("falconCamera", DEFAULT_SLOT)).coerceAtLeast(0))
        bcHost.setText(prefs.getString("srtHost", ""))
        bcPassword.setText(prefs.getString("srtPassword", ""))
        showOutput()
        idField.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) = renderHotspot()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        renderHotspot()
    }

    var address: String
        get() = hostField.text.toString().trim()
        set(v) = hostField.setText(v)
    var falconId: String
        get() = idField.text.toString().trim()
        set(v) = idField.setText(v)

    private val toBroadcastControl get() = outMode.selectedItemPosition == 0
    private val slot get() = StreamTarget.cameras[camera.selectedItemPosition.coerceAtLeast(0)]

    private fun build() = ui.column().apply {
        addView(ui.label("Falcon", bold = true))
        hostField = ui.edit("Falcon address (its hotspot: ${FalconProtocol.DEFAULT_HOST})", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        idField = ui.edit("Falcon id, e.g. Xbt-F-1a2b3c (= its hotspot name)")
        addView(hostField); addView(idField)
        addView(ui.note("\"Connect\" at the top finds the Falcon by itself. Enter address and id only if that fails."))

        addView(ui.label("Falcon hotspot", bold = true).apply { setPadding(0, ui.dp(14), 0, 0) })
        hotspotName = ui.label("").apply { setPadding(0, ui.dp(2), 0, 0) }
        hotspotPass = ui.label("").apply { setPadding(0, ui.dp(2), 0, 0); setTextIsSelectable(true) }
        addView(hotspotName); addView(hotspotPass)
        showPassBtn = ui.button("Show password") { passVisible = !passVisible; renderHotspot() }
        joinBtn = ui.button("Join Falcon hotspot") { joinHotspot() }
        addView(ui.row(showPassBtn, ui.button("Copy") { copyPassword() }, joinBtn))
        addView(ui.note("Every Falcon has its own hotspot (its id) and a fixed password worked out from it; it cannot be changed. " +
            "\"Join\" connects only this app (Android asks once); mobile data stays on for sending to the internet."))
        hotspotResult = ui.note("")
        addView(hotspotResult)

        addView(ui.label("Send to", bold = true))
        outMode = ui.spinner(listOf("broadcast-control (SRT)", "YouTube · Facebook · Twitch · other URL"))
        addView(outMode)
        bcHost = ui.edit("broadcast-control address (laptop IP, or paste the srt:// link)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        camera = ui.spinner(StreamTarget.cameras)
        bcPassword = ui.password("Camera password (if set in broadcast-control)")
        srtInfo = ui.note("Camera slot in broadcast-control. Address and password are shared with the other camera screens.")
        destination = de.xbg.chamelcon.DestinationPicker(context, prefs, "falcon")
        addView(bcHost); addView(camera); addView(bcPassword); addView(srtInfo); addView(destination.view)
        outMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { showOutput(); save() }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        addView(ui.label("SD card in the Falcon", bold = true, size = 16f).apply { setPadding(0, ui.dp(20), 0, ui.dp(2)) })
        sdLine = ui.note("")
        addView(sdLine)
        addView(ui.button("Format SD card …") { FalconSdFormat.ask(host) { sdLine.text = it } })
        addView(ui.note("The Falcon records only on a card it has formatted itself. A card it cannot use shows red on its display."))

        addView(ui.label("Falcon on Wi-Fi", bold = true, size = 16f).apply { setPadding(0, ui.dp(20), 0, ui.dp(2)) })
        addView(ui.note("Router at the pitch, home Wi-Fi, or this phone's hotspot (turn the hotspot on first). " +
            "The Falcon remembers the networks and keeps its own hotspot as a fallback."))
        wifiBox = ui.column()
        addView(wifiBox)
        addView(ui.row(ui.button("Add Wi-Fi network …") { pickWifi() }, ui.button("Refresh") { loadWifi() }))
        wifiResult = ui.note("")
        addView(wifiResult)
    }

    fun save() = destination.save().let { prefs.edit() }
        .putString("falconHost", address)
        .putString("falconId", falconId)
        .putString("falconOut", if (toBroadcastControl) "srt" else "url")
        .putString("falconCamera", slot)
        // shared with the other screens: one broadcast-control address for all cameras
        .putString("srtHost", bcHost.text.toString().trim())
        .putString("srtPassword", bcPassword.text.toString().trim())
        .apply()

    private fun showOutput() {
        listOf(bcHost, camera, bcPassword, srtInfo).forEach { it.visibility = if (toBroadcastControl) View.VISIBLE else View.GONE }
        destination.view.visibility = if (toBroadcastControl) View.GONE else View.VISIBLE
    }

    /** One line for the Live tab. */
    fun summary(): String = if (toBroadcastControl) {
        val h = bcHost.text.toString().trim()
        if (h.isEmpty()) "To broadcast-control: set the address under Setup" else "To broadcast-control $h as $slot (destination: Setup)"
    } else {
        if (destination.target() == null) "To ${destination.selected.label}: ${destination.problem()} under Setup"
        else if (destination.target() == de.xbg.chamelcon.Destination.RECORD_ONLY) "Record only, nothing is sent live (destination: Setup)"
        else "To ${destination.summary()} (destination: Setup)"
    }

    fun outputProblem() = if (toBroadcastControl) "Set the broadcast-control address under Setup" else (destination.problem().ifEmpty { "Only rtmp(s):// or srt:// work for the Falcon" } + " under Setup")

    /** URL for the relay, or null when the destination is missing or invalid. */
    fun outputTarget(): String? = if (toBroadcastControl) broadcastControl()?.url() else
        destination.target()?.takeIf {  // what the relay can send, or record only
            it == de.xbg.chamelcon.Destination.RECORD_ONLY || Regex("^(rtmps?|srt)://.+", RegexOption.IGNORE_CASE).matches(it)
        }

    private fun broadcastControl(): StreamTarget.Srt? = runCatching {
        StreamTarget.parseSrt(bcHost.text.toString().trim())?.let { l ->  // a pasted srt:// link
            bcHost.setText(if (l.port == StreamTarget.SRT_PORT) l.host else "${l.host}:${l.port}")
            if (l.cameraPassword.isNotEmpty()) bcPassword.setText(l.cameraPassword)
            prefs.edit().putInt("srtLatency", l.latencyMs).putString("srtPassphrase", l.passphrase).apply()
        }
        val (h, p) = StreamTarget.address(bcHost.text.toString().trim())
        StreamTarget.Srt(h, p, slot, prefs.getInt("srtLatency", StreamTarget.DEFAULT_LATENCY_MS),
            prefs.getString("srtPassphrase", "") ?: "", bcPassword.text.toString().trim())
    }.getOrNull()?.takeIf { it.validate() == null }

    // ---------------------------------------------------------------- Falcon hotspot
    /** Id for the hotspot: the one entered/found, else the one joined. */
    private fun hotspotId(): String? = falconId.takeIf(FalconProtocol::isFalconId)?.let(FalconProtocol::canonicalId) ?: FalconHotspot.ssid

    fun renderHotspot() {
        val id = hotspotId()
        hotspotName.text = "Name: " + (id ?: "unknown — tap Connect at the top (finds it over Bluetooth) or enter the id")
        hotspotPass.text = "Password: " + when {
            id == null -> "—"
            passVisible -> FalconProtocol.hotspotPassword(id)
            else -> "•".repeat(11)
        }
        showPassBtn.text = if (passVisible) "Hide password" else "Show password"
        // Always usable: a join that hangs (Falcon switched off) can be ended here.
        joinBtn.text = when {
            FalconHotspot.network != null -> "Leave hotspot"
            FalconHotspot.joining -> "Stop joining"
            else -> "Join Falcon hotspot"
        }
        if (FalconHotspot.network != null) hotspotResult.text = "This app is connected to \"${FalconHotspot.ssid}\"."
    }

    private fun copyPassword() {
        val id = hotspotId() ?: run { hotspotResult.text = "No Falcon id yet"; return }
        val cm = host.activity.getSystemService(android.content.ClipboardManager::class.java)
        val clip = android.content.ClipData.newPlainText("Falcon hotspot password", FalconProtocol.hotspotPassword(id))
        // Android 13+ hides sensitive clips in the clipboard preview.
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(clip)
        hotspotResult.text = "Password of $id copied"
    }

    private fun joinHotspot() {
        if (FalconHotspot.active) {
            val was = FalconHotspot.network != null
            FalconHotspot.leave(host.activity)
            hotspotResult.text = if (was) "Left the Falcon hotspot" else "Stopped"
            renderHotspot(); return
        }
        val id = hotspotId()
        if (id != null) { join(id); return }
        // No id yet: the nearest Falcon over Bluetooth.
        hotspotResult.text = "Looking for a Falcon over Bluetooth …"
        host.bg({ hotspotResult.text = "Search failed: $it"; renderHotspot() }) {
            val seen = FalconBle.scan(host.activity)
            host.post {
                val found = seen?.firstOrNull()?.advert?.id
                when {
                    seen == null -> { hotspotResult.text = "Bluetooth is off or not allowed: enter the Falcon id above"; renderHotspot() }
                    found == null -> { hotspotResult.text = "No Falcon found nearby. Is it switched on?"; renderHotspot() }
                    else -> { falconId = found; save(); join(found) }
                }
            }
        }
    }

    /** Joins the hotspot of Falcon [id]; the screen connects once Android reports it (FalconHotspot.onChange). */
    fun join(id: String) {
        hotspotResult.text = "Joining $id … confirm in Android's dialog"
        FalconHotspot.join(host.activity, id) { err ->
            hotspotResult.text = err ?: "Joined $id"
            renderHotspot()
        }
        renderHotspot()
    }

    // ---------------------------------------------------------------- Wi-Fi
    /** The card as the Falcon reports it; a format result stays on screen until the card state changes. */
    override fun render() {
        if (!::sdLine.isInitialized) return
        val t = if (!host.connected) "Connect to see the card." else host.control?.state?.sd?.text()?.replaceFirstChar { it.uppercase() } ?: "Reading …"
        if (t != sdShown) { sdShown = t; sdLine.text = t }
    }

    override fun onShown() = loadWifi()
    override fun onConnected() = loadWifi()

    /** Shows the network in use and the saved ones, each with "Forget". */
    private fun loadWifi() {
        if (!host.connected) { wifiBox.removeAllViews(); wifiResult.text = "Connect to the Falcon to see its Wi-Fi networks."; return }
        wifiResult.text = ""
        host.bg({ wifiResult.text = "Could not read the Falcon's Wi-Fi networks: $it" }) {
            val saved = host.link().use { it.savedWifiList() }
            host.post {
                wifiBox.removeAllViews()
                if (saved == null) { wifiResult.text = "No answer from the Falcon"; return@post }
                wifiBox.addView(TextView(host.activity).apply {
                    textSize = 14f; setPadding(0, ui.dp(6), 0, ui.dp(6))
                    setTextColor(Color.parseColor(if (saved.current != null) "#80CBC4" else "#BDBDBD"))
                    text = saved.current?.let { "● Connected to \"${it.ssid}\"" } ?: "○ Not connected to any saved network (only its own hotspot)"
                })
                if (saved.list.isEmpty()) wifiBox.addView(ui.note("No networks saved on the Falcon yet."))
                saved.list.forEach { n ->
                    val name = TextView(host.activity).apply { text = n.ssid + if (n.id == saved.current?.id) "  (in use)" else ""; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER_VERTICAL }
                    wifiBox.addView(LinearLayout(host.activity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(ui.button("Forget") { forgetWifi(n) })
                    })
                }
            }
        }
    }

    private fun forgetWifi(n: FalconWifi.SavedNet) {
        AlertDialog.Builder(host.activity).setTitle("Forget \"${n.ssid}\"?")
            .setMessage("The Falcon will no longer join this network. If the phone reaches the Falcon over this network, the connection drops; use the Falcon hotspot then.")
            .setPositiveButton("Forget") { _, _ ->
                host.bg({ wifiResult.text = "Forget failed: $it" }) {
                    val r = host.link().use { it.forgetWifi(listOf(n.id)) }
                    host.post { wifiResult.text = if (r?.contains("true") == true || r?.contains("\"ErrCode\":0") == true) "\"${n.ssid}\" forgotten." else "Falcon answered: ${r ?: "no answer"}"; loadWifi() }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** Step 1: the networks the Falcon itself can see. */
    private fun pickWifi() {
        if (!host.connected) { wifiResult.text = "Connect to the Falcon first."; return }
        val waiting = AlertDialog.Builder(host.activity).setTitle("Searching").setMessage("The Falcon is looking for Wi-Fi networks …").setNegativeButton("Cancel", null).show()
        host.bg({ waiting.dismiss(); wifiResult.text = "The scan failed: $it" }) {
            val nets = host.link().use { it.scanWifi() }
            host.post {
                if (!waiting.isShowing) return@post
                waiting.dismiss()
                if (nets == null) { wifiResult.text = "The Falcon did not answer the scan."; return@post }
                val labels = nets.map { n -> "${"▮".repeat(n.bars)}${"▯".repeat(4 - n.bars)}   ${n.ssid}${if (n.secured) "  🔒" else ""}" } + "Other network (hidden name) …"
                AlertDialog.Builder(host.activity).setTitle("Wi-Fi networks the Falcon sees")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i == nets.size) passwordDialog(null, true)
                        else nets[i].let { n -> if (n.secured) passwordDialog(n.ssid, true) else joinWifi(n.ssid, "") }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    /** Step 2: password (and the name for a hidden network). [ssid] null = ask for it too. */
    private fun passwordDialog(ssid: String?, secured: Boolean) {
        val box = ui.column().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val nameField = ui.edit("Network name (SSID)")
        if (ssid == null) box.addView(nameField)
        val pw = ui.password("Password")
        val show = android.widget.CheckBox(host.activity).apply {
            text = "Show password"; setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, on ->
                pw.transformationMethod = if (on) null else android.text.method.PasswordTransformationMethod.getInstance()
                pw.setSelection(pw.text.length)
            }
        }
        if (secured) { box.addView(pw); box.addView(show) }
        box.addView(ui.note("Sent only to the Falcon; this app does not store it."))
        val d = AlertDialog.Builder(host.activity).setTitle(ssid?.let { "Connect the Falcon to \"$it\"" } ?: "Other network")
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
        val waiting = AlertDialog.Builder(host.activity).setTitle("Connecting").setMessage("The Falcon is logging in to \"$ssid\" … (up to 15 s)").setCancelable(false).show()
        host.bg({ waiting.dismiss(); wifiResult.text = "Could not reach the Falcon: $it" }) {
            val r = host.link().use { it.setWifi(ssid, password) }
            val (ok, text) = FalconWifi.connectResult(r, ssid)
            host.post {
                waiting.dismiss()
                AlertDialog.Builder(host.activity).setTitle(if (ok) "Done" else "Not connected")
                    .setMessage(text + if (ok) "\n\nTo stream without the Falcon hotspot, connect this phone to \"$ssid\" as well (or keep its hotspot on) and tap Connect at the top." else "")
                    .setPositiveButton("OK", null)
                    .apply { if (!ok && r?.contains("UC01") == true) setNeutralButton("Try again") { _, _ -> passwordDialog(ssid, true) } }
                    .show()
                loadWifi()
            }
        }
    }

    companion object {
        /** gimbal = cam1, fixed = cam2, reporter = cam5 by default; the Falcon gets its own. */
        private const val DEFAULT_SLOT = "cam3"
    }
}
