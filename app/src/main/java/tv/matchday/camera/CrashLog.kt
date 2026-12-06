package tv.matchday.camera

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Keeps the last crash on the phone and nowhere else: no crash service, nothing sent by itself.
 * The start screen offers to report it as a GitHub issue (the user sees and can edit the text
 * before sending) or to dismiss it.
 */
object CrashLog {
    private const val FILE = "last-crash.txt"
    /** GitHub limits the length of a prefilled issue URL; the stack's top is what matters. */
    private const val MAX_REPORT = 6000
    const val ISSUES = "https://github.com/bullemer/matchday-camera-android/issues/new"

    fun install(ctx: Context) {
        val file = File(ctx.filesDir, FILE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { file.writeText(report(thread.name, error)) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun report(thread: String, error: Throwable): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        return buildString {
            append("Matchday Camera ").append(BuildConfigInfo.version).append('\n')
            append("Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("Thread: ").append(thread).append("\n\n")
            append(trace)
        }
    }

    fun last(ctx: Context): String? = File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(ctx: Context) { File(ctx.filesDir, FILE).delete() }

    /** Opens a new GitHub issue with the report filled in; the user reviews it before sending. */
    fun reportIntent(text: String): Intent {
        val body = "What were you doing when the app closed?\n\n\n```\n" + text.take(MAX_REPORT) + "\n```"
        val uri = Uri.parse(ISSUES).buildUpon()
            .appendQueryParameter("title", "Crash: " + (text.lineSequence().drop(5).firstOrNull { it.isNotBlank() } ?: "app closed").take(100))
            .appendQueryParameter("body", body)
            .build()
        return Intent(Intent.ACTION_VIEW, uri)
    }
}

/** App version for reports, read from the package (no BuildConfig generation needed). */
object BuildConfigInfo {
    var version = "?"
        private set

    fun load(ctx: Context) {
        version = runCatching {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
            "${p.versionName} ($code)"
        }.getOrDefault("?")
    }
}

class MatchdayCameraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BuildConfigInfo.load(this)
        CrashLog.install(this)
    }
}
