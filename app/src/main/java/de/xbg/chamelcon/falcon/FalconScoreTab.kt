package de.xbg.chamelcon.falcon

import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import de.xbg.chamelcon.falcon.FalconScoreboard.Board

/**
 * Score tab: the scoreboard the Falcon draws into its picture ([FalconScoreboard]): team names,
 * colours and scores, the match clock, the period and a title. Scores, colours and the clock go
 * to the Falcon at once; typed names and the title shortly after typing stops.
 */
class FalconScoreTab(host: FalconHost) : FalconTab(host) {
    private val handler = Handler(Looper.getMainLooper())
    private var board = Board()
    private var loaded = false
    private var filling = false
    private var clockRunning = false
    private var clockSeconds: Int? = null
    private var shown = false

    private lateinit var showCheck: android.widget.CheckBox
    private lateinit var homeName: EditText
    private lateinit var awayName: EditText
    private lateinit var homeColor: Spinner
    private lateinit var awayColor: Spinner
    private lateinit var homeScore: TextView
    private lateinit var awayScore: TextView
    private lateinit var clockText: TextView
    private lateinit var clockBtn: Button
    private lateinit var period: Spinner
    private lateinit var periodMinutes: EditText
    private lateinit var title: EditText
    private lateinit var note: TextView
    private val controls = ArrayList<View>()
    override val view: View

    init {
        view = ui.column().apply {
            addView(ui.section("Scoreboard in the picture", first = true))
            addView(ui.note("Drawn by the Falcon into its own picture: on the SD recording and in the live stream."))
            showCheck = ui.check("Show the scoreboard").apply { setOnClickListener { change { it.copy(shown = isChecked) } } }
            addView(showCheck)

            addView(ui.section("Home"))
            homeName = ui.edit("Home team")
            homeColor = colorSpinner({ board.home.color }) { c -> change { it.copy(home = it.home.copy(color = c)) } }
            addView(ui.split(homeName, homeColor, 1.4f))
            homeScore = scoreText()
            addView(scoreRow(homeScore, { b -> b.copy(home = b.home.copy(score = (b.home.score - 1).coerceAtLeast(0))) }, { b -> b.copy(home = b.home.copy(score = b.home.score + 1)) }))

            addView(ui.section("Away"))
            awayName = ui.edit("Away team")
            awayColor = colorSpinner({ board.away.color }) { c -> change { it.copy(away = it.away.copy(color = c)) } }
            addView(ui.split(awayName, awayColor, 1.4f))
            awayScore = scoreText()
            addView(scoreRow(awayScore, { b -> b.copy(away = b.away.copy(score = (b.away.score - 1).coerceAtLeast(0))) }, { b -> b.copy(away = b.away.copy(score = b.away.score + 1)) }))

            addView(ui.section("Clock"))
            clockText = TextView(context).apply { textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; text = "--:--" }
            clockBtn = ui.button("▶ Start") { toggleClock() }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(clockText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(clockBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f))
            })
            addView(ui.row(ui.button("Set time …") { askTime() }, ui.button("Reset to 0:00") { setTime(0) }).also { controls.add(it) })

            addView(ui.section("Period"))
            period = ui.spinner(FalconScoreboard.periods.map { it.label })
            period.onItemSelectedListener = picked { pos -> if (pos != board.period) change { it.copy(period = pos) } }
            periodMinutes = ui.edit("minutes", InputType.TYPE_CLASS_NUMBER)
            addView(ui.split(period, LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(periodMinutes, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.note("min per period"))
            }, 1.4f))

            addView(ui.section("Title"))
            title = ui.edit("e.g. league, cup or tournament (optional)")
            addView(title)
            note = ui.note("")
            addView(note)
        }
        controls.addAll(listOf(showCheck, homeName, awayName, homeColor, awayColor, clockBtn, period, periodMinutes, title))
        // Typed text: sent once typing pauses.
        listOf(homeName, awayName, title, periodMinutes).forEach { f -> f.doAfterTextChanged { if (!filling) { typedPending = true; handler.removeCallbacks(sendTyped); handler.postDelayed(sendTyped, 1200) } } }
        fill()
    }

    /** Android also reports the selection the app made itself (later, after layout): only a different colour is sent. */
    private fun colorSpinner(current: () -> Int, onPick: (Int) -> Unit) = ui.spinner(FalconScoreboard.colors.map { it.first }).apply {
        onItemSelectedListener = picked { pos -> if (pos != colorIndex(current())) FalconScoreboard.colors.getOrNull(pos)?.let { onPick(it.second) } }
    }

    private fun picked(f: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (!filling) f(pos) }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    private fun scoreText() = TextView(host.activity).apply { textSize = 34f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) }

    private fun scoreRow(score: TextView, minus: (Board) -> Board, plus: (Board) -> Board) = LinearLayout(host.activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val m = ui.button("−") { change(minus) }.apply { textSize = 22f }
        val p = ui.button("+1") { change(plus) }.apply { textSize = 22f }
        controls.add(m); controls.add(p)
        addView(m, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(score, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(p, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.6f))
    }

    /** Puts [board] on screen without sending anything. */
    private fun fill() {
        filling = true
        showCheck.isChecked = board.shown
        if (homeName.text.toString() != board.home.name) homeName.setText(board.home.name)
        if (awayName.text.toString() != board.away.name) awayName.setText(board.away.name)
        homeColor.setSelection(colorIndex(board.home.color))
        awayColor.setSelection(colorIndex(board.away.color))
        homeScore.text = board.home.score.toString()
        awayScore.text = board.away.score.toString()
        period.setSelection(board.period.coerceIn(0, FalconScoreboard.periods.size - 1))
        if (periodMinutes.text.toString() != board.periodMinutes.toString()) periodMinutes.setText(board.periodMinutes.toString())
        if (title.text.toString() != board.title) title.setText(board.title)
        filling = false
    }

    /** The palette entry nearest to [c] (another app may have set any colour). */
    private fun colorIndex(c: Int) = FalconScoreboard.colors.indices.minByOrNull { i ->
        val p = FalconScoreboard.colors[i].second
        fun d(shift: Int) = ((p shr shift and 0xFF) - (c shr shift and 0xFF)).let { it * it }
        d(16) + d(8) + d(0)
    } ?: 0

    /** The typed fields into the board. */
    private fun fromFields(b: Board) = b.copy(
        home = b.home.copy(name = homeName.text.toString().trim().ifEmpty { "HOME" }),
        away = b.away.copy(name = awayName.text.toString().trim().ifEmpty { "AWAY" }),
        title = title.text.toString().trim(),
        periodMinutes = periodMinutes.text.toString().toIntOrNull()?.coerceIn(1, 180) ?: b.periodMinutes,
    )

    private var typedPending = false
    private val sendTyped = Runnable { change { it } }

    /** Changes the board and sends it whole to the Falcon. */
    private fun change(f: (Board) -> Board) {
        handler.removeCallbacks(sendTyped); typedPending = false
        board = f(fromFields(board))
        fill()
        save()
        val c = host.control ?: run { note.text = "Connect to the Falcon to show the scoreboard."; return }
        val json = board.setRequest()
        host.bg({ note.text = "Not sent: $it" }) {
            val r = c.scoreboard("ScoreboardSetReq", json)
            host.post { note.text = if (FalconScoreboard.errCode(r) == 0) "" else "The Falcon refused the scoreboard ($r)" }
        }
    }

    private fun toggleClock() {
        val c = host.control ?: return
        val action = if (clockRunning) "STOP" else "START"
        host.bg({ note.text = "Clock: $it" }) {
            // A clock needs a scoreboard on the Falcon; send ours first if it has none.
            if (!loaded) c.scoreboard("ScoreboardSetReq", board.setRequest())
            val r = c.scoreboard("ScoreboardClockCtrlReq", "{\"Action\":\"$action\"}")
            host.post {
                if (FalconScoreboard.errCode(r) == 0) { clockRunning = FalconScoreboard.clockState(r) == "RUNNING"; loaded = true; renderClock() }
                else note.text = "The Falcon did not ${action.lowercase()} the clock ($r)"
            }
        }
    }

    private fun askTime() {
        val field = ui.edit("mm:ss, e.g. 45:00", InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        clockSeconds?.let { field.setText(FalconScoreboard.clockText(it)) }
        AlertDialog.Builder(host.activity).setTitle("Clock time").setView(ui.column().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(field) })
            .setPositiveButton("Set") { _, _ ->
                val t = field.text.toString().trim()
                val s = t.split(':').let { p -> if (p.size == 2) (p[0].toIntOrNull() ?: 0) * 60 + (p[1].toIntOrNull() ?: 0) else (t.toIntOrNull() ?: 0) * 60 }
                setTime(s)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun setTime(seconds: Int) {
        val c = host.control ?: return
        host.bg({ note.text = "Clock: $it" }) {
            if (!loaded) c.scoreboard("ScoreboardSetReq", board.setRequest())
            val r = c.scoreboard("ScoreboardClockTimeSetReq", "{\"Value\":${seconds.coerceIn(0, 359_999)}}")
            host.post { if (FalconScoreboard.errCode(r) == 0) { clockSeconds = seconds; loaded = true; renderClock() } else note.text = "The Falcon did not set the clock ($r)" }
        }
    }

    private fun renderClock() {
        clockText.text = clockSeconds?.let(FalconScoreboard::clockText) ?: "--:--"
        clockBtn.text = if (clockRunning) "⏸ Stop clock" else "▶ Start clock"
    }

    /** While the tab is shown: the Falcon's clock once a second. */
    private val tick = object : Runnable {
        override fun run() {
            if (!shown) return
            val c = host.control
            if (c != null && host.connected && loaded) host.bg({}) {
                val r = c.scoreboard("ScoreboardClockTimeGetReq", "{}")
                FalconScoreboard.seconds(r)?.let { s -> host.post { clockSeconds = s; renderClock() } }
            }
            handler.postDelayed(this, 1000)
        }
    }

    /** What the Falcon has: its board wins over the one saved here (another phone may have changed it). */
    private fun load() {
        val c = host.control ?: return
        if (!host.connected) return
        host.bg({ note.text = "Could not read the scoreboard: $it" }) {
            val r = c.scoreboard("ScoreboardGetReq", "{\"Style\":${FalconScoreboard.STYLE_CLOCK}}")
            val b = FalconScoreboard.parseGet(r)
            host.post {
                if (b != null) { board = b; loaded = true; clockRunning = FalconScoreboard.clockState(r) == "RUNNING"; fill(); save() }
                else note.text = "No scoreboard on the Falcon yet: change something to show it."
                renderClock()
            }
        }
    }

    override fun render() { controls.forEach { it.isEnabled = host.connected } }
    override fun onShown() { shown = true; restore(); load(); handler.removeCallbacks(tick); handler.post(tick) }
    override fun onHidden() { shown = false; handler.removeCallbacks(tick); if (typedPending) change { it } }
    override fun onConnected() { if (shown) load() }

    // ---------------------------------------------------------------- kept on the phone between matches
    private fun save() = host.prefs.edit().putString("falconBoard", board.setRequest()).apply()

    private fun restore() {
        if (loaded) return
        host.prefs.getString("falconBoard", null)?.let { saved ->
            // The saved request has the get answer's shape inside "Content".
            FalconScoreboard.parseGet(org.json.JSONObject(saved).put("ErrCode", 0).toString())?.let { board = it; fill() }
        }
    }
}
