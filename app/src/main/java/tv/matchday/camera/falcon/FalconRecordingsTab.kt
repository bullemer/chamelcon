package tv.matchday.camera.falcon

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * SD card tab: recording on the card ([top], from [FalconLiveTab.sdView]) and the files on it over
 * Wi-Fi: list, play in the app, download, delete.
 */
class FalconRecordingsTab(host: FalconHost, top: View) : FalconTab(host) {
    private lateinit var box: LinearLayout
    private lateinit var info: TextView
    override val view: View

    init {
        view = ui.column().apply {
            addView(top)
            addView(ui.button("Refresh the list") { refresh() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            info = ui.note("")
            addView(info)
            box = ui.column()
            addView(box)
        }
    }

    /** Always fresh: a recording may have been made since the tab was last open. */
    override fun onShown() { shown = true; refresh() }
    override fun onHidden() { shown = false }
    private var shown = false
    private var wasRecording = false

    /** A recording just ended while the tab is open: it is now on the card. */
    override fun render() {
        val now = host.control?.state?.record?.active == true
        if (wasRecording && !now && shown) handler.postDelayed({ if (shown) refresh() }, 2500)  // the Falcon finishes the file first
        wasRecording = now
    }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    override fun onConnected() = onShown()

    private fun refresh() {
        val f = host.files() ?: run { info.text = "Connect to the Falcon first"; return }
        info.text = "Loading …"
        host.bg({ info.text = "Could not read the SD card: $it" }) {
            val list = f.media()
            host.post {
                box.removeAllViews()
                info.text = when {
                    list == null -> if (host.control?.state?.sdPresent == false) "No SD card in the Falcon." else "Could not read the SD card (no card, or not connected)."
                    list.isEmpty() -> "No recordings on the SD card yet."
                    else -> "${list.size} files · tap for play / download / delete"
                }
                list?.forEach { e -> box.addView(row(f, e)) }
            }
            // Highlights: the Falcon keeps the marks of each recording in a small file beside it.
            list?.filter { it.name.lowercase().endsWith(".mp4") }?.take(40)?.forEach { e ->
                val m = FalconHighlights.marks(f, e.path)
                if (m.isNotEmpty()) host.post { marks[e.path] = m; rows[e.path]?.let { showRow(it, e) } }
            }
        }
    }

    /** Highlight marks per recording path (seconds), as far as read. */
    private val marks = HashMap<String, List<Int>>()
    private val rows = HashMap<String, TextView>()

    private fun showRow(t: TextView, e: FalconFiles.Entry) {
        val date = if (e.time > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(e.time)) else e.mtime
        val m = marks[e.path].orEmpty()
        t.text = "${e.path}\n${"%.1f".format(e.size / 1e6)} MB · $date" +
            if (m.isEmpty()) "" else "\n★ ${m.size} highlight${if (m.size == 1) "" else "s"} at " + m.joinToString(", ") { FalconScoreboard.clockText(it) }
    }

    /** One clip per mark into the gallery. */
    private fun saveHighlights(f: FalconFiles, e: FalconFiles.Entry, m: List<Int>) {
        fun tell(t: String) { info.text = t; host.say(t) }
        tell("Saving ${m.size} highlight${if (m.size == 1) "" else "s"} …")
        host.bg({ tell("Highlights of ${e.name} not saved: $it") }) {
            val where = FalconHighlights.saveClips(host.activity, f, e, m) { p -> host.post { tell(p) } }
            host.post { tell("★ ${m.size} highlight clip${if (m.size == 1) "" else "s"} saved: $where") }
        }
    }

    private fun row(f: FalconFiles, e: FalconFiles.Entry) = TextView(host.activity).apply {
        rows[e.path] = this
        showRow(this, e)
        textSize = 14f; setTextColor(Color.WHITE); setPadding(0, ui.dp(8), 0, ui.dp(8))
        setOnClickListener {
            val m = marks[e.path].orEmpty()
            val items = listOf("Play", "Download to this phone", "Delete from the Falcon") +
                if (m.isEmpty()) emptyList() else listOf("Save ${m.size} highlight clip${if (m.size == 1) "" else "s"} to the gallery (${FalconHighlights.BEFORE_S} s before to ${FalconHighlights.AFTER_S} s after each mark)")
            AlertDialog.Builder(host.activity).setTitle(e.name)
                .setItems(items.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> play(f, e)
                        1 -> download(f, e)
                        3 -> saveHighlights(f, e, m)
                        2 -> AlertDialog.Builder(host.activity).setMessage("Delete ${e.name} from the Falcon's SD card?")
                            .setPositiveButton("Delete") { _, _ ->
                                host.bg({ info.text = "Delete failed: $it" }) { val ok = f.delete(e.path); host.post { if (ok) refresh() else info.text = "Delete failed" } }
                            }.setNegativeButton("Cancel", null).show()
                    }
                }.show()
        }
    }

    private fun play(f: FalconFiles, e: FalconFiles.Entry) {
        val isVideo = e.name.lowercase().endsWith(".mp4")
        host.activity.startActivity(Intent(host.activity, FalconPlayerActivity::class.java)
            .putExtra(FalconPlayerActivity.EXTRA_URL, f.url(if (isVideo) "play" else "download", e.path))
            .putExtra(FalconPlayerActivity.EXTRA_HOST, host.address))
    }

    /** Own download (DownloadManager would use mobile data while the phone is on the Falcon hotspot). */
    private fun download(f: FalconFiles, e: FalconFiles.Entry) {
        info.text = "Downloading ${e.name} …"
        val resolver = host.activity.contentResolver
        host.bg({ info.text = "Download of ${e.name} failed: $it" }) {
            val c = f.open(f.url("download", e.path), readTimeoutMs = 20000)
            try {
                if (c.responseCode != 200) error("the Falcon answered ${c.responseCode}")
                val where: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, e.name)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Falcon")
                        put(MediaStore.Downloads.IS_PENDING, 1)  // hidden until complete
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("cannot create the file")
                    try {
                        (resolver.openOutputStream(uri) ?: error("cannot write to Downloads")).use { out -> c.inputStream.use { it.copyTo(out, 1 shl 16) } }
                        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    } catch (ex: Exception) {
                        resolver.delete(uri, null, null)  // no half files in Downloads
                        throw ex
                    }
                    where = "Downloads/Falcon/${e.name}"
                } else {
                    val file = File(File(host.activity.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "Falcon").apply { mkdirs() }, e.name)
                    try { file.outputStream().use { out -> c.inputStream.use { it.copyTo(out, 1 shl 16) } } }
                    catch (ex: Exception) { file.delete(); throw ex }
                    where = file.path
                }
                host.post { info.text = "Saved to $where" }
            } finally { c.disconnect() }
        }
    }
}
