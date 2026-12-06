package tv.matchday.camera

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged

/**
 * The line under a Control Center address field: looks for Matchday Control Centers on the
 * network, fills an empty field with the one it finds, confirms a typed address that answers,
 * and offers the found one(s) otherwise (tap to use). Used on the phone camera / Chameleon
 * screen and on the Falcon screen.
 *
 * [mayFill] says whether an empty field may be filled without asking: the Control Center is the
 * chosen destination and nothing is running.
 */
class ControlCenterSearch(
    private val activity: Activity,
    private val field: EditText,
    private val mayFill: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private var filled = false   // an empty field is filled once per start
    private var edited = false   // the operator changed the field since the start: never fill it then
    private var applying = false
    private var found: List<ControlCenter> = emptyList()
    private var startedAt = 0L
    private var running = false
    private val finder = ControlCenterFinder(activity) { list -> found = list; render() }
    private val dp = activity.resources.displayMetrics.density

    val view: TextView = TextView(activity).apply {
        textSize = 13f
        setPadding(0, (2 * dp).toInt(), 0, (8 * dp).toInt())
        setOnClickListener { tapped() }
    }

    init {
        field.doAfterTextChanged { if (running && !applying) edited = true; render() }
    }

    fun start() {
        if (running) return
        running = true
        filled = false
        edited = false
        startedAt = SystemClock.elapsedRealtime()
        finder.start()
        render()
        // "Nothing found" only after a moment of looking.
        main.postDelayed({ render() }, ControlCenters.PATIENCE_MS + 100)
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        finder.stop()
        found = emptyList()
        view.text = ""
    }

    private fun advice() = ControlCenters.advise(field.text.toString(), found,
        SystemClock.elapsedRealtime() - startedAt >= ControlCenters.PATIENCE_MS)

    private fun render() {
        if (!running) return
        when (val a = advice()) {
            ControlCenters.Advice.Searching -> show("📡  Looking for a Matchday Control Center on this network…", GREY)
            ControlCenters.Advice.NoneFound -> show("No Control Center found on this network. Type the laptop's address or paste the slot's link.", GREY)
            is ControlCenters.Advice.Fill ->
                if (!filled && !edited && mayFill()) { filled = true; use(a.center) }  // renders again: then it matches
                else show("📡  Found ${a.center.label()}  ·  tap to use", CYAN)
            is ControlCenters.Advice.Matches -> show("✓  Control Center answers: ${a.center.label()}", GREEN)
            is ControlCenters.Advice.Offer -> show(
                if (a.centers.size == 1) "📡  Found ${a.centers[0].label()}  ·  tap to use"
                else "📡  Found ${a.centers.size} Control Centers  ·  tap to choose", CYAN)
        }
    }

    private fun show(text: String, color: Int) {
        if (view.text.toString() != text) view.text = text
        view.setTextColor(color)
        view.isClickable = color == CYAN
    }

    private fun tapped() {
        val offered = when (val a = advice()) {
            is ControlCenters.Advice.Fill -> listOf(a.center)
            is ControlCenters.Advice.Offer -> a.centers
            else -> return
        }
        if (offered.size == 1) { use(offered[0]); return }
        AlertDialog.Builder(activity)
            .setTitle("Matchday Control Center")
            .setItems(offered.map { it.label() }.toTypedArray()) { _, which -> use(offered[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun use(center: ControlCenter) {
        applying = true
        try {
            field.setText(center.addressText())
            field.setSelection(field.text.length)
        } finally { applying = false }
    }

    private companion object {
        val GREY = Color.parseColor("#9E9E9E")
        val CYAN = Color.parseColor("#80DEEA")
        val GREEN = Color.parseColor("#A5D6A7")
    }
}
