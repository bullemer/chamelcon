package de.xbg.chamelcon

import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.LinearLayout
import de.xbg.chamelcon.falcon.FalconUi

/**
 * "Where to" for the live stream when it does not go to broadcast-control: YouTube, Facebook,
 * Twitch (stream key) or any rtmp/srt URL. Used by the phone-camera/gimbal screen and the
 * Falcon screen. Stream keys are shared by all screens and stored encrypted ([SecretStore]);
 * the chosen platform is remembered per screen ([screen]).
 */
class DestinationPicker(ctx: Context, private val prefs: SharedPreferences, private val screen: String) {
    private val ui = FalconUi(ctx)
    private val secrets = SecretStore(ctx)
    private val platforms = Destination.Platform.entries
    // Older versions kept this screen's URL in plain preferences; it stays this screen's
    // choice ("Other URL") after the move into the encrypted store.
    private val oldUrlKey = if (screen == "falcon") "falconUrl" else "url"
    private val hadUrl = !prefs.getString(oldUrlKey, null).isNullOrBlank()
    private var platform = Destination.Platform.of(prefs.getString("dest_$screen", null) ?: if (hadUrl) "url" else null)

    private val spinner = ui.spinner(platforms.map { it.label })
    private val keyField = ui.password("")
    private val showKey = android.widget.CheckBox(ctx).apply {
        text = "Show"; setTextColor(android.graphics.Color.WHITE)
        setOnCheckedChangeListener { _, on -> applyKeyVisibility(on) }
    }
    private val help = ui.note("")

    private val keyRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(keyField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(showKey)
    }

    val view: View = ui.column().apply {
        addView(spinner)
        addView(keyRow)
        addView(help)
    }

    init {
        secrets.migrate(prefs, oldUrlKey, secretName(Destination.Platform.URL))
        if (hadUrl && !prefs.contains("dest_$screen")) prefs.edit().putString("dest_$screen", "url").apply()
        spinner.setSelection(platforms.indexOf(platform))
        show()
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val next = platforms[pos]
                if (next == platform) return
                save(); platform = next; show()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    val selected get() = platform

    /** Platform keys are shared by all screens; a custom URL belongs to its screen. */
    private fun secretName(p: Destination.Platform) =
        if (p == Destination.Platform.URL) "stream_url_$screen" else "stream_${p.key}"

    private fun show() {
        keyRow.visibility = if (platform == Destination.Platform.RECORD) View.GONE else View.VISIBLE
        keyField.setText(if (platform == Destination.Platform.RECORD) "" else secrets.get(secretName(platform)))
        keyField.hint = if (platform == Destination.Platform.URL) "rtmp://server/app/key" else "${platform.label} stream key"
        help.text = platform.keyHelp
        showKey.isChecked = false
        applyKeyVisibility(false)
    }

    private fun applyKeyVisibility(visible: Boolean) {
        val sel = keyField.selectionEnd
        keyField.inputType = InputType.TYPE_CLASS_TEXT or
            if (visible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyField.transformationMethod = if (visible) null else android.text.method.PasswordTransformationMethod.getInstance()
        keyField.setSelection(sel.coerceIn(0, keyField.text.length))
    }

    fun save() {
        if (platform != Destination.Platform.RECORD) secrets.put(secretName(platform), keyField.text.toString())
        prefs.edit().putString("dest_$screen", platform.key).apply()
    }

    private val input get() = keyField.text.toString()

    /** URL for the encoder, or null; then [problem] says why. */
    fun target(): String? = Destination.url(platform, input)
    fun problem(): String = Destination.problem(platform, input) ?: ""

    /** One line for summaries: "YouTube" or the URL without its key. */
    fun summary(): String = target()?.let(Destination::display) ?: platform.label
}
