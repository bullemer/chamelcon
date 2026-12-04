package de.xbg.chamelcon.falcon

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Small view builders shared by the Falcon screen and its tabs (the screen is built in code). */
class FalconUi(private val ctx: Context) {
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    fun label(t: String, bold: Boolean = false, size: Float = 14f) = TextView(ctx).apply {
        text = t; textSize = size; setTextColor(Color.WHITE); setPadding(0, dp(10), 0, dp(2))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    /** Heading of a group of settings inside a tab: small, coloured, with room above. */
    fun section(t: String, first: Boolean = false) = TextView(ctx).apply {
        text = t.uppercase(); textSize = 12f; letterSpacing = 0.08f; setTextColor(Color.parseColor("#80CBC4"))
        setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(if (first) 4 else 18), 0, dp(4))
    }
    /** A compact button for rows of several (tabs, header, action bar). */
    fun small(t: String, onClick: () -> Unit) = button(t, onClick).apply {
        minHeight = dp(40); minimumHeight = dp(40); minWidth = 0; minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0); textSize = 13f
    }
    fun check(t: String) = android.widget.CheckBox(ctx).apply { text = t; setTextColor(Color.WHITE) }
    fun note(t: String) = TextView(ctx).apply { text = t; textSize = 12f; setTextColor(Color.parseColor("#9E9E9E")) }
    fun edit(hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply {
        this.hint = hint; inputType = type; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); isSingleLine = true
    }
    fun password(hint: String) = edit(hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
        // setSingleLine() in edit() replaces the password transformation, so set it again
        transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        typeface = Typeface.DEFAULT  // a password input type switches to monospace
    }
    fun button(t: String, onClick: () -> Unit) = Button(ctx).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
    fun row(vararg v: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    fun spinner(items: List<String>) = Spinner(ctx).apply {
        adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, items)
    }
    fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    /** Two columns side by side (the screen is landscape): [left] gets [leftWeight], [right] 1. */
    fun split(left: View, right: View, leftWeight: Float) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, leftWeight).apply { marginEnd = dp(16) })
        addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
}

/** What a tab may use from the Falcon screen. */
interface FalconHost {
    val activity: AppCompatActivity
    val ui: FalconUi
    val prefs: SharedPreferences
    val net: FalconNet
    /** Falcon address and id as entered or found. */
    val address: String
    val falconId: String
    val control: FalconControl?
    val connected: Boolean get() = control?.state?.connected == true

    /** Runs on the UI thread unless the screen is gone. */
    fun post(f: () -> Unit)
    /** Background work; a failure reaches [onError] on the UI thread. */
    fun bg(onError: (String) -> Unit, work: () -> Unit)
    /** A short-lived MQTT link for one request (blocking: background threads only). */
    fun link(): FalconLink = FalconLink(address, net.pathTo(address).socketFactory)
    /** The Falcon's web server (SD card, scan photos); null without an address. */
    fun files(): FalconFiles? = address.ifEmpty { null }?.let { FalconFiles(it, net.pathTo(it).network) }

    fun showTab(name: String)
    /** A message in the status line under the picture (seen from every tab). */
    fun say(text: String)
    /** Covers the preview with [v] (pitch photos while the boundary is set); null shows the preview again. */
    fun cover(v: View?)
    /** Redraws the status bar and the tabs (e.g. after sending started or stopped). */
    fun render()
    /** Stream destination from Setup: URL, or null with [outputProblem] saying why. */
    fun outputTarget(): String?
    fun outputProblem(): String
    fun outputSummary(): String
    fun saveSettings()
}

/** One tab of the Falcon screen. */
abstract class FalconTab(protected val host: FalconHost) {
    protected val ui get() = host.ui
    abstract val view: View
    /** True when the tab fills the screen and scrolls parts of itself (the others scroll as a whole). */
    open val scrollsItself get() = false
    /** The tab became visible. */
    open fun onShown() {}
    open fun onHidden() {}
    /** The connection to the Falcon came up while this tab is visible. */
    open fun onConnected() {}
    /** The Falcon's state changed. */
    open fun render() {}
}

/** A tab that only shows a view built elsewhere (the Camera tab shows [FalconLiveTab.cameraView]). */
class PanelTab(host: FalconHost, override val view: View) : FalconTab(host)
