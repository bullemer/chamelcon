package de.xbg.chamelcon

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import de.xbg.chamelcon.falcon.FalconUi

/**
 * "Send to": one list with Matchday Control Center (SRT, when the screen offers it), YouTube,
 * Facebook, Twitch, any rtmp/srt URL, or record only. Below the list the fields of the choice:
 * the screen's own Matchday fields ([matchday]), or a labelled stream-key field with Show and
 * Paste, a line saying whether the key is usable, where to find it and a link to the platform.
 *
 * Used by the phone-camera/gimbal screen and the Falcon screen. Stream keys are shared by all
 * screens and stored encrypted ([SecretStore]); the choice is remembered per screen: Matchday or
 * not in [modeKey] ("srt"/"url", as older versions stored it), the platform in "dest_[screen]".
 */
class DestinationPicker(
    private val ctx: Context,
    private val prefs: SharedPreferences,
    private val screen: String,
    private val matchday: View? = null,
    private val modeKey: String? = null,
) {
    private val ui = FalconUi(ctx)
    private val secrets = SecretStore(ctx)
    private val platforms = Destination.Platform.entries
    // Older versions kept this screen's URL in plain preferences; it stays this screen's
    // choice ("Other URL") after the move into the encrypted store.
    private val oldUrlKey = if (screen == "falcon") "falconUrl" else "url"
    private val hadUrl = !prefs.getString(oldUrlKey, null).isNullOrBlank()
    private var platform = Destination.Platform.of(prefs.getString("dest_$screen", null) ?: if (hadUrl) "url" else null)
    /** Matchday Control Center is chosen (only with [matchday]). */
    var isMatchday = matchday != null && modeKey != null && prefs.getString(modeKey, "srt") == "srt"
        private set

    /** Called after the choice or the key changed. */
    var onChange: (() -> Unit)? = null

    private val labels = listOfNotNull(if (matchday != null) MATCHDAY_LABEL else null) + platforms.map { it.label }
    private val spinner = ui.spinner(labels)
    private val keyLabel = ui.label("", size = 13f)
    private val keyField = ui.password("")
    private val showKey = android.widget.CheckBox(ctx).apply {
        text = "Show"; setTextColor(Color.WHITE)
        setOnCheckedChangeListener { _, on -> applyKeyVisibility(on) }
    }
    private val paste = ui.button("Paste") { pasteKey() }
    private val state = TextView(ctx).apply { textSize = 13f; setPadding(0, ui.dp(2), 0, ui.dp(2)) }
    private val help = ui.note("")
    private val open = ui.button("") { openDashboard() }

    private val keyRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        addView(keyField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(showKey)
        addView(paste)
    }
    private val keyBox = ui.column().apply {
        addView(keyLabel); addView(keyRow); addView(state); addView(help)
        addView(open, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    val view: View = ui.column().apply {
        addView(spinner)
        matchday?.let { addView(it) }
        addView(keyBox)
    }

    private var filling = false

    init {
        secrets.migrate(prefs, oldUrlKey, secretName(Destination.Platform.URL))
        if (hadUrl && !prefs.contains("dest_$screen")) prefs.edit().putString("dest_$screen", "url").apply()
        spinner.setSelection(position())
        show()
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val md = matchday != null && pos == 0
                val next = if (md) platform else platforms[pos - offset]
                if (md == isMatchday && next == platform) return
                save()  // the key typed for the old choice
                isMatchday = md; platform = next
                saveChoice(); show(); onChange?.invoke()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        // Saved as typed: a key must not get lost when the screen is left another way.
        keyField.doAfterTextChanged {
            if (filling) return@doAfterTextChanged
            if (platform != Destination.Platform.RECORD) secrets.put(secretName(platform), keyField.text.toString())
            showState(); onChange?.invoke()
        }
    }

    private val offset get() = if (matchday != null) 1 else 0
    private fun position() = if (isMatchday) 0 else platforms.indexOf(platform) + offset

    val selected get() = platform

    /** Platform keys are shared by all screens; a custom URL belongs to its screen. */
    private fun secretName(p: Destination.Platform) =
        if (p == Destination.Platform.URL) "stream_url_$screen" else "stream_${p.key}"

    private fun show() {
        matchday?.visibility = if (isMatchday) View.VISIBLE else View.GONE
        keyBox.visibility = if (isMatchday) View.GONE else View.VISIBLE
        val record = platform == Destination.Platform.RECORD
        listOf(keyLabel, keyRow, state).forEach { it.visibility = if (record) View.GONE else View.VISIBLE }
        filling = true
        keyField.setText(if (record) "" else secrets.get(secretName(platform)))
        filling = false
        val url = platform == Destination.Platform.URL
        keyLabel.text = if (url) "Stream address (URL incl. key)" else "${platform.label} stream key"
        keyField.hint = if (url) "rtmp://server/app/key" else "paste the key here"
        help.text = (if (record || url) "" else "Where to find it: ") + platform.keyHelp
        open.text = platform.dashboardLabel ?: ""
        open.visibility = if (platform.dashboard != null) View.VISIBLE else View.GONE
        showKey.isChecked = false
        applyKeyVisibility(false)
        showState()
    }

    /** ✓ ready, or what is missing: right under the field instead of only when Start is tapped. */
    private fun showState() {
        val p = problem()
        val k = input.trim()
        state.text = when {
            p.isNotEmpty() -> "⚠ $p"
            platform == Destination.Platform.URL -> "✓ Ready: ${Destination.display(k)}"
            Destination.urlPatternMatches(k) -> "✓ Ready: full address, ${Destination.display(k)}"
            else -> "✓ Key saved (ends in …${k.takeLast(4)})"
        }
        state.setTextColor(Color.parseColor(if (p.isEmpty()) "#81C784" else "#FFB74D"))
    }

    private fun applyKeyVisibility(visible: Boolean) {
        val sel = keyField.selectionEnd
        keyField.inputType = InputType.TYPE_CLASS_TEXT or
            if (visible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyField.transformationMethod = if (visible) null else android.text.method.PasswordTransformationMethod.getInstance()
        keyField.typeface = android.graphics.Typeface.DEFAULT  // a password input type switches to monospace
        keyField.setSelection(sel.coerceIn(0, keyField.text.length))
    }

    private fun pasteKey() {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        val t = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()
        if (t.isNullOrEmpty()) { state.text = "⚠ The clipboard is empty: copy the key first"; state.setTextColor(Color.parseColor("#FFB74D")); return }
        keyField.setText(t)
        keyField.setSelection(keyField.text.length)
    }

    private fun openDashboard() {
        val url = platform.dashboard ?: return
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    }

    fun save() {
        if (!isMatchday && platform != Destination.Platform.RECORD) secrets.put(secretName(platform), keyField.text.toString())
        saveChoice()
    }

    private fun saveChoice() {
        prefs.edit().putString("dest_$screen", platform.key).apply {
            if (modeKey != null && matchday != null) putString(modeKey, if (isMatchday) "srt" else "url")
        }.apply()
    }

    private val input get() = keyField.text.toString()

    /** URL for the encoder, or null; then [problem] says why. Not for Matchday (the screen builds that). */
    fun target(): String? = Destination.url(platform, input)
    fun problem(): String = Destination.problem(platform, input) ?: ""

    /** One line for summaries: "YouTube" or the URL without its key. */
    fun summary(): String = target()?.let(Destination::display) ?: platform.label

    companion object { const val MATCHDAY_LABEL = "Matchday Control Center (SRT)" }
}
