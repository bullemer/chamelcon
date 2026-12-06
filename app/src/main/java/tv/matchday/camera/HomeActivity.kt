package tv.matchday.camera

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import tv.matchday.camera.falcon.FalconActivity

/**
 * Start screen: pick what streams. Each choice opens its own screen; the last choice is
 * highlighted so a match day start is one tap.
 *   Chameleon gimbal -> MainActivity in gimbal mode (phone camera, gimbal tracks)
 *   XbotGo Falcon    -> FalconActivity (the Falcon films, the phone forwards its stream)
 *   Phone camera     -> MainActivity in fixed or reporter mode (no gimbal)
 */
class HomeActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
    }

    override fun onResume() {
        super.onResume()
        setContentView(build().also(::padForSystemBars))  // rebuilt so the highlight follows the last choice
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Keeps content clear of the navigation bar (on the side in landscape) and cut-outs. */
    private fun padForSystemBars(v: View) {
        val base = intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            view.setPadding(base[0] + b.left, base[1] + b.top, base[2] + b.right, base[3] + b.bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(v)
    }

    private fun build(): View {
        val last = prefs.getString(KEY_CHOICE, CHOICE_GIMBAL)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111111"))
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "Matchday Camera · works with XbotGo Chameleon and Falcon"
            textSize = 13f; setTextColor(Color.parseColor("#80CBC4")); setPadding(0, 0, 0, dp(2))
        })
        root.addView(TextView(this).apply {
            text = "What are you streaming with?"
            textSize = 22f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "You can change this later from the top of each screen."
            textSize = 13f; setTextColor(Color.parseColor("#9E9E9E")); setPadding(0, dp(2), 0, dp(14))
        })
        CrashLog.last(this)?.let { root.addView(crashNotice(it)) }
        // Side by side in landscape; stacked when the screen is upright (tablets on Android 16
        // ignore the landscape lock).
        val upright = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val row = LinearLayout(this).apply { orientation = if (upright) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        cardsUpright = upright
        row.addView(card("Chameleon gimbal", "This phone films on the XbotGo Chameleon, which follows the play.",
            CHOICE_GIMBAL == last) { open(CHOICE_GIMBAL) })
        row.addView(card("XbotGo Falcon", "The Falcon films and streams by itself, or this phone sends its picture to the Matchday Control Center, YouTube, Facebook or Twitch.",
            CHOICE_FALCON == last) { open(CHOICE_FALCON) })
        row.addView(card("Phone camera", "This phone films on its own: on a tripod (fixed) or handheld (reporter).",
            CHOICE_PHONE == last) { open(CHOICE_PHONE) })
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // Cloud recording applies to all three; its own screen holds the bucket settings.
        root.addView(TextView(this).apply {
            val uploads = tv.matchday.camera.cloud.CloudUploads.statusLine(this@HomeActivity)
            text = "☁  " + tv.matchday.camera.cloud.CloudActivity.summary(this@HomeActivity) + (uploads?.let { " · $it" } ?: "") + "  ›"
            textSize = 14f; setPadding(dp(6), dp(12), 0, 0)
            setTextColor(Color.parseColor(if (uploads?.startsWith("⚠") == true) "#FFB74D" else "#80CBC4"))
            isClickable = true; setOnClickListener { tv.matchday.camera.cloud.CloudActivity.open(this@HomeActivity) }
        })
        return root
    }

    /** The app closed unexpectedly last time: offer to report it (the user sees the text first). */
    private fun crashNotice(report: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(6), dp(6))
        setBackgroundColor(Color.parseColor("#4E342E"))
        addView(TextView(context).apply {
            text = "Matchday Camera closed unexpectedly last time. Reporting it helps fix it (you see the text before it is sent)."
            textSize = 13f; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(android.widget.Button(context).apply {
            text = "Report"; isAllCaps = false
            setOnClickListener {
                runCatching { startActivity(CrashLog.reportIntent(report)) }
                CrashLog.clear(this@HomeActivity); recreateView()
            }
        })
        addView(android.widget.Button(context).apply {
            text = "Dismiss"; isAllCaps = false
            setOnClickListener { CrashLog.clear(this@HomeActivity); recreateView() }
        })
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
    }

    private fun recreateView() = setContentView(build().also(::padForSystemBars))

    private var cardsUpright = false

    private fun card(title: String, text: String, highlighted: Boolean, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor(if (highlighted) "#1E3A36" else "#222222"))
            setStroke(dp(2), Color.parseColor(if (highlighted) "#80CBC4" else "#333333"))
        }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        addView(TextView(context).apply {
            this.text = title; textSize = 20f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
        })
        addView(TextView(context).apply {
            this.text = text; textSize = 14f; setTextColor(Color.parseColor("#BDBDBD")); setPadding(0, dp(8), 0, 0)
        })
        if (highlighted) addView(TextView(context).apply {
            this.text = "Last used"; textSize = 12f; setTextColor(Color.parseColor("#80CBC4")); setPadding(0, dp(10), 0, 0)
        })
        layoutParams = if (cardsUpright)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6); bottomMargin = dp(6) }
        else LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(6); marginEnd = dp(6)
        }
    }

    private fun open(choice: String) {
        prefs.edit().putString(KEY_CHOICE, choice).apply()
        startActivity(when (choice) {
            CHOICE_FALCON -> Intent(this, FalconActivity::class.java)
            CHOICE_PHONE -> Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_MODE, prefs.getString(KEY_PHONE_MODE, CamMode.REPORTER.key))
            else -> Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_MODE, CamMode.GIMBAL.key)
        })
    }

    companion object {
        const val KEY_CHOICE = "homeChoice"
        /** Last phone-camera mode (fixed or reporter), kept by MainActivity. */
        const val KEY_PHONE_MODE = "phoneMode"
        const val CHOICE_GIMBAL = "gimbal"
        const val CHOICE_FALCON = "falcon"
        const val CHOICE_PHONE = "phone"
    }
}
