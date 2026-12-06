package tv.matchday.camera.falcon

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

/**
 * Falcon screen (landscape). Left: one status line (connected or not and over which path:
 * Falcon hotspot, shared Wi-Fi, this phone's hotspot; id, firmware, battery, sport mode, SD card),
 * the preview, always visible, and the main buttons under it ([FalconLiveTab.previewPane],
 * [FalconLiveTab.actionBar]). Right: six tabs.
 *   Live     [FalconLiveTab.view]     send to (platform + key / Control Center), quality, sound, record
 *   Camera   [FalconLiveTab.cameraView] sport mode, following, aim, zoom, rotation range, picture
 *   Score    [FalconScoreTab]         the scoreboard the Falcon draws into its picture
 *   SD card  [FalconRecordingsTab]    recording on the card, its files over Wi-Fi
 *   Pitch    [FalconPitchTab]         pitch boundary (its photos cover the preview while it is set)
 *   Setup    [FalconSetupTab]         address/id, hotspot, Wi-Fi of the Falcon, cloud bucket
 * This class owns the control connection ([FalconControl]) and finding the Falcon ("Connect").
 */
class FalconActivity : AppCompatActivity(), FalconHost {
    override val activity get() = this
    override val prefs: SharedPreferences by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    override val net by lazy { FalconNet(this) }
    override val ui by lazy { FalconUi(this) }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var dot: View
    private lateinit var connLine: TextView
    private lateinit var infoLine: TextView
    /** Red banner for the Falcon's heat / cold warnings; hidden while there are none. */
    private lateinit var heatLine: TextView
    /** Warnings already announced by notification (a new one pops up again). */
    private var heatShown: Set<FalconStatus.Heat> = emptySet()
    private lateinit var connectBtn: Button
    private val tabButtons = LinkedHashMap<String, Button>()
    private val panels = LinkedHashMap<String, View>()

    private lateinit var live: FalconLiveTab
    private lateinit var recordings: FalconRecordingsTab
    private lateinit var pitch: FalconPitchTab
    private lateinit var setup: FalconSetupTab
    private lateinit var tabs: Map<String, FalconTab>
    private var currentTab = ""

    override var control: FalconControl? = null; private set
    private var path: FalconNet.Path? = null
    private var wasConnected = false
    private var searching = false

    override val address get() = setup.address
    override val falconId get() = setup.falconId
    override fun outputTarget() = live.sendTo.outputTarget()
    override fun outputProblem() = live.sendTo.outputProblem()
    override fun saveSettings() { setup.save(); live.sendTo.save() }
    override fun cover(v: View?) = live.cover(v)
    override fun say(text: String) = live.setStatus(text)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Falcon"
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        showTab(prefs.getString("falconTab", "Live")?.takeIf { it in tabs } ?: "Live")
        // Back = "‹": refuses while sending instead of silently ending the stream.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backToHome()
        })
        // Location: Wi-Fi name (which path, id on the Falcon hotspot). Bluetooth is asked for only
        // when the network search finds no Falcon (see nearbyOverBluetooth).
        val wanted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) ActivityCompat.requestPermissions(this, wanted.toTypedArray(), REQ_PERMISSIONS)
        FalconHotspot.onChange = { onHotspotChanged() }
    }

    /** The app joined or lost the Falcon hotspot: the Falcon is at its hotspot address then. */
    private fun onHotspotChanged() {
        if (isFinishing || isDestroyed) return
        val id = FalconHotspot.ssid
        if (FalconHotspot.network != null && id != null) { setup.falconId = id; setup.address = FalconProtocol.DEFAULT_HOST; setup.save() }
        setup.renderHotspot()
        restartControl()
        // Left the hotspot: the Falcon may be on the phone's normal Wi-Fi. Look for it there once
        // that Wi-Fi is back, instead of leaving "Not connected" for the user to tap.
        handler.removeCallbacks(connectAfterHotspot)
        if (!FalconHotspot.active && !searching) {
            wifiWaitUntil = android.os.SystemClock.elapsedRealtime() + 20_000
            searching = true  // keeps the status line and the Connect button quiet while waiting
            connLine.text = "Left the Falcon hotspot: looking for the Falcon on the phone's Wi-Fi …"
            render()
            handler.postDelayed(connectAfterHotspot, 1500)
        }
    }

    private var wifiWaitUntil = 0L
    private val connectAfterHotspot = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (connected || FalconHotspot.active) { searching = false; render(); return }  // joined again meanwhile
            if (net.subnets().isEmpty() && android.os.SystemClock.elapsedRealtime() < wifiWaitUntil) {
                connLine.text = "Waiting for the phone's Wi-Fi …"
                handler.postDelayed(this, 1000)
                return
            }
            connect(offerHotspot = false)  // the user just left it: no "join the hotspot?" dialog
        }
    }

    override fun onStart() { super.onStart(); live.onScreenStarted(); restartControl(); live.sendTo.search.start() }
    override fun onResume() { super.onResume(); render() }

    override fun onStop() {
        saveSettings()  // entries typed under Setup and Live must survive leaving the app
        live.sendTo.search.stop()
        // An unfinished pitch setup would leave the Falcon in setup mode.
        if (pitch.editing) pitch.cancel()
        // Without live sending nothing needs to run in the background.
        live.onScreenStopped()
        if (!live.sending) { control?.stop(); control = null }
        super.onStop()
    }

    override fun onDestroy() {
        live.shutdown()
        handler.removeCallbacks(connectAfterHotspot)
        control?.stop(); control = null
        FalconHotspot.onChange = null
        if (isFinishing) FalconHotspot.leave(this)  // the hotspot joined by the app ends with the screen
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) restartControl()
        if (requestCode == REQ_BLUETOOTH) bluetoothPending?.let { (id, offer) -> bluetoothPending = null; nearbyOverBluetooth(id, offer) }
        if (requestCode == FalconLiveTab.REQ_MIC) live.onMicPermission()
    }

    // ---------------------------------------------------------------- layout
    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#111111")) }

        // Setup first: the other tabs read address and destination from it.
        setup = FalconSetupTab(this); live = FalconLiveTab(this); recordings = FalconRecordingsTab(this, live.sdView); pitch = FalconPitchTab(this)
        tabs = linkedMapOf("Live" to live, "Camera" to PanelTab(this, live.cameraView), "Score" to FalconScoreTab(this), "SD card" to recordings, "Pitch" to pitch, "Setup" to setup)

        // ---- left: status line, preview, buttons
        val left = ui.column()
        dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY) } }
        connLine = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        connectBtn = ui.small("Connect") { connect() }
        left.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.small("‹") { backToHome() }.apply { contentDescription = "Back to the camera choice"; textSize = 20f })
            addView(dot, LinearLayout.LayoutParams(ui.dp(12), ui.dp(12)).apply { marginStart = ui.dp(8); marginEnd = ui.dp(8) })
            addView(connLine, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(connectBtn)
        })
        infoLine = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#BDBDBD")); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(4))
        }
        left.addView(infoLine)
        heatLine = TextView(this).apply {
            textSize = 13f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#C62828")); setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4))
            visibility = View.GONE
        }
        left.addView(heatLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(4) })
        left.addView(live.previewPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        left.addView(live.actionBar)
        root.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f).apply { marginEnd = ui.dp(12) })

        // ---- right: tabs
        val right = ui.column()
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, ui.dp(4)) }
        val content = android.widget.FrameLayout(this)
        tabs.forEach { (name, tab) ->
            val b = ui.small(name) { showTab(name) }.apply { textSize = 12f; setPadding(ui.dp(2), 0, ui.dp(2), 0); maxLines = 1 }
            tabButtons[name] = b
            tabRow.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val panel: View = if (tab.scrollsItself) tab.view else ScrollView(this).apply { addView(tab.view); tab.view.setPadding(0, 0, ui.dp(4), ui.dp(24)) }
            panels[name] = panel
            content.addView(panel, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        right.addView(tabRow)
        right.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(ui.dp(8) + b.left, ui.dp(4) + b.top, ui.dp(8) + b.right, ui.dp(4) + b.bottom); insets
        }
        return root
    }

    override fun showTab(name: String) {
        val tab = tabs[name] ?: return
        val previous = tabs[currentTab]
        currentTab = name
        panels.forEach { (n, p) -> p.visibility = if (n == name) View.VISIBLE else View.GONE }
        tabButtons.forEach { (n, b) ->
            b.alpha = if (n == name) 1f else 0.6f; b.setTypeface(null, if (n == name) Typeface.BOLD else Typeface.NORMAL)
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(if (n == name) "#00695C" else "#2A2A2A"))
        }
        prefs.edit().putString("falconTab", name).apply()
        if (previous != null && previous !== tab) previous.onHidden()
        tab.onShown()
    }

    private fun backToHome() {
        if (live.sending) { live.setStatus("Stop sending first"); return }
        saveSettings()
        if (isTaskRoot) startActivity(Intent(this, tv.matchday.camera.HomeActivity::class.java))
        finish()
    }

    /** Runs on the UI thread unless the screen is gone (a dialog shown then would crash). */
    override fun post(f: () -> Unit) { handler.post { if (!isFinishing && !isDestroyed) f() } }

    override fun bg(onError: (String) -> Unit, work: () -> Unit) {
        thread(name = "falcon-ui") { runCatching(work).onFailure { e -> post { onError(e.message ?: e.javaClass.simpleName) } } }
    }

    // ---------------------------------------------------------------- connection + status bar
    private fun restartControl() {
        control?.stop(); control = null
        val h = address
        if (h.isEmpty()) { render(); return }
        val p = net.pathTo(h)
        path = p
        control = FalconControl(h, p.socketFactory) { post { render() } }.also { it.start() }
        render()
    }

    override fun render() {
        val s = control?.state
        val connected = s?.connected == true
        (dot.background as GradientDrawable).setColor(Color.parseColor(if (connected) "#43A047" else "#E53935"))
        if (!searching) connLine.text = when {
            connected -> "Falcon connected ${path?.text ?: ""}".trim()
            control == null -> "Falcon not connected"
            else -> "Falcon not connected"
        }
        connectBtn.text = if (connected) "Reconnect" else "Connect"
        connectBtn.isEnabled = !searching
        // One line: what the Falcon is and does (recording and sending show on the picture).
        infoLine.text = if (searching) "" else if (!connected) (s?.error?.let { "Last error: $it" } ?: listOfNotNull(falconId.ifEmpty { null }, address.ifEmpty { null }).joinToString(" · ").ifEmpty { "No Falcon set up yet: tap Connect" })
        else listOfNotNull(
            falconId.ifEmpty { null },
            s?.battery?.let { "battery ${it.percent}%" + if (it.charging) " ⚡" else "" },
            s?.modes?.let { FalconStatus.modeLabel(it.current) },
            s?.sd?.text(),
            s?.firmware?.let { "fw $it" },
            if (s?.streaming == true && !live.pulling) "streaming to another app" else null,
        ).joinToString(" · ")

        renderHeat(if (connected) s?.heat.orEmpty() else heatShown)

        tabs.values.forEach { it.render() }
        // Tabs opened before the connection was up show their data once it is.
        if (connected != wasConnected) { wasConnected = connected; if (connected) tabs[currentTab]?.onConnected() }
    }

    /**
     * Shows the Falcon's heat / cold warnings. While the link is down the last ones stay up (a
     * hot Falcon may just have dropped off); each change also updates the notification.
     */
    private fun renderHeat(heat: Set<FalconStatus.Heat>) {
        heatLine.visibility = if (heat.isEmpty()) View.GONE else View.VISIBLE
        heatLine.text = heat.sortedBy { it.ordinal }.joinToString("\n") { "⚠ " + it.text }
        if (heat != heatShown) {
            FalconHeatAlert.show(this, heat)
            heatShown = heat
        }
    }

    /**
     * Finds the Falcon. On its hotspot the address and id are known. Otherwise the networks the
     * phone is on are searched: each Falcon there names itself in its version answer (no
     * Bluetooth needed). Only when none is found does Bluetooth tell whether one is nearby, to
     * offer joining its hotspot.
     */
    private fun connect(offerHotspot: Boolean = true) {
        setup.save()
        if (FalconHotspot.network != null) {  // the app joined the Falcon hotspot
            FalconHotspot.ssid?.let { setup.falconId = it }
            setup.address = FalconProtocol.DEFAULT_HOST; setup.save(); restartControl(); return
        }
        val ssidId = FalconProtocol.idFromSsid(net.ssid())
        if (ssidId != null) {  // phone sits on a Falcon hotspot
            setup.falconId = ssidId; setup.address = FalconProtocol.DEFAULT_HOST; setup.save(); restartControl(); return
        }
        searching = true
        connLine.text = "Looking for the Falcon on the network …"
        render()
        val entered = falconId.takeIf(FalconProtocol::isFalconId)?.let(FalconProtocol::canonicalId)
        bg({ searching = false; render(); connLine.text = "Search failed: $it" }) {
            val found = FalconFinder(net, prefs).locate(entered) { msg -> post { connLine.text = msg } }
            val mine = entered?.let { e -> found.firstOrNull { it.id.equals(e, ignoreCase = true) } }
            post {
                searching = false
                when {
                    mine != null -> use(mine)
                    found.size == 1 && entered == null -> use(found[0])
                    found.isNotEmpty() -> { render(); choose(found, entered) }
                    else -> { render(); nearbyOverBluetooth(entered, offerHotspot) }
                }
            }
        }
    }

    /** Connects to a Falcon found on the network and remembers it. */
    private fun use(f: FalconFinder.Found) {
        f.id?.let { setup.falconId = it }
        setup.address = f.ip; setup.save()
        prefs.edit().putString("falconLanHost", f.ip).apply()
        restartControl()
        if (f.id == null) connLine.text = "Connected to the Falcon at ${f.ip}; enter its id under Setup (its firmware does not tell it)"
    }

    /** Several Falcons, or not the saved one: the user picks. */
    private fun choose(found: List<FalconFinder.Found>, entered: String?) {
        connLine.text = if (entered != null) "$entered not found; ${if (found.size == 1) "another Falcon is" else "other Falcons are"} on this network"
            else "${found.size} Falcons on this network"
        android.app.AlertDialog.Builder(this)
            .setTitle(if (entered != null) "$entered is not on this network" else "Which Falcon?")
            .setItems(found.map { it.label() }.toTypedArray()) { _, i -> use(found[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** No Falcon on any network the phone is on: Bluetooth tells whether one is nearby (to join its hotspot). */
    private fun nearbyOverBluetooth(entered: String?, offerHotspot: Boolean) {
        // Asked once per screen: a "Don't allow" leads to the hint below instead of asking again.
        if (!bluetoothAsked && ContextCompat.checkSelfPermission(this, FalconBle.permission()) != PackageManager.PERMISSION_GRANTED) {
            bluetoothAsked = true
            bluetoothPending = entered to offerHotspot
            connLine.text = "No Falcon on this network. Bluetooth can tell whether one is nearby …"
            ActivityCompat.requestPermissions(this, arrayOf(FalconBle.permission()), REQ_BLUETOOTH)
            return
        }
        searching = true
        connLine.text = "No Falcon on this network. Looking for one nearby over Bluetooth …"
        render()
        bg({ searching = false; render(); connLine.text = "No Falcon found on this network" }) {
            val seen = FalconBle.scan(this)  // null: Bluetooth off or not allowed
            val nearby = seen?.map { it.advert.id }.orEmpty()
            post {
                searching = false
                render()
                // Keep an entered id (the Falcon may be out of Bluetooth range); otherwise the nearest one.
                val id = entered ?: nearby.firstOrNull()
                when {
                    id != null && offerHotspot && (id in nearby || seen == null) -> {
                        if (setup.falconId != id) { setup.falconId = id; setup.save() }
                        offerHotspot(id, nearby = id in nearby)
                    }
                    id != null && id in nearby -> connLine.text = "Falcon $id is on, but not on this network — tap Connect to join its hotspot"
                    nearby.isNotEmpty() -> connLine.text = "Falcon not found. Bluetooth sees ${nearby.joinToString()}: tap Connect to join its hotspot"
                    seen == null -> connLine.text = "No Falcon on this network. Is it on? Join its hotspot (Xbt-F-…) or put it on this Wi-Fi under Setup"
                    else -> connLine.text = "No Falcon found, neither on this network nor nearby. Is it switched on?"
                }
            }
        }
    }

    /** Falcon not on any network the phone is on: offer to join its own hotspot. */
    private fun offerHotspot(id: String, nearby: Boolean) {
        connLine.text = if (nearby) "Falcon $id is on, but not on this network" else "Falcon $id not found on this network"
        if (!FalconHotspot.supported) { connLine.text = "${connLine.text}: join \"$id\" in the Wi-Fi settings (password under Setup)"; return }
        android.app.AlertDialog.Builder(this)
            .setTitle("Join the Falcon hotspot?")
            .setMessage("Connect this app to \"$id\", the Falcon's own Wi-Fi. Android asks once to confirm. " +
                "Mobile data stays on for sending to the internet.\n\nTo use a router or this phone's hotspot instead, " +
                "join the Falcon hotspot once and add that network under Setup.")
            .setPositiveButton("Join") { _, _ -> showTab("Setup"); setup.join(id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private var bluetoothAsked = false
    private var bluetoothPending: Pair<String?, Boolean>? = null

    companion object { private const val REQ_PERMISSIONS = 41; private const val REQ_BLUETOOTH = 43 }
}
