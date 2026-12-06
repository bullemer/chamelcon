package tv.matchday.camera.cloud

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.CheckBox
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import tv.matchday.camera.falcon.FalconUi
import kotlin.concurrent.thread

/**
 * Cloud recording settings: S3-compatible bucket, when to upload, and what is waiting.
 * While a live stream runs (any screen) and this is on, the stream is also recorded on the
 * phone in pieces and uploaded to the bucket.
 */
class CloudActivity : AppCompatActivity() {
    private val ui by lazy { FalconUi(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val providers = CloudConfig.Provider.entries
    private val whens = CloudConfig.UploadWhen.entries
    private val minutes = listOf(2, 5, 10, 15)
    private val limits = listOf(0, 1000, 2000, 4000)

    private lateinit var enabled: CheckBox
    private lateinit var provider: android.widget.Spinner
    private lateinit var regionLabel: TextView
    private lateinit var region: android.widget.EditText
    private lateinit var providerHelp: TextView
    private lateinit var bucket: android.widget.EditText
    private lateinit var prefix: android.widget.EditText
    private lateinit var accessKey: android.widget.EditText
    private lateinit var secretKey: android.widget.EditText
    private lateinit var uploadWhen: android.widget.Spinner
    private lateinit var pieceLen: android.widget.Spinner
    private lateinit var limit: android.widget.Spinner
    private lateinit var deleteKept: android.widget.Button
    private lateinit var keepLocal: CheckBox
    private lateinit var result: TextView
    private lateinit var queue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        setContentView(build())
        load()
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { save(); handler.removeCallbacks(tick); super.onPause() }

    private fun check(t: String) = CheckBox(this).apply { text = t; setTextColor(Color.WHITE) }

    private fun build(): View {
        val col = ui.column().apply { setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(24)) }
        col.addView(ui.row(ui.label("Cloud recording", bold = true, size = 20f), ui.button("Back") { finish() }))
        col.addView(ui.note("Records every live stream (gimbal, phone camera and Falcon) on the phone in pieces and uploads them " +
            "to your own S3-compatible bucket. Same quality as the stream, no extra encoding."))
        enabled = check("Record live streams to the cloud").also(col::addView)

        col.addView(ui.label("Storage", bold = true))
        provider = ui.spinner(providers.map { it.label }).also(col::addView)
        providerHelp = ui.note("").also(col::addView)
        regionLabel = ui.note("").also(col::addView)
        region = ui.edit("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).also(col::addView)
        bucket = ui.edit("Bucket name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).also(col::addView)
        prefix = ui.edit("Folder in the bucket (e.g. matchday or club/u17)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).also(col::addView)
        accessKey = ui.edit("Access key id").also(col::addView)
        secretKey = ui.password("Secret access key").also(col::addView)
        col.addView(ui.note("Keys are stored encrypted on this phone. Use a key that may only write to this bucket."))
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = showProvider()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        col.addView(ui.label("Upload", bold = true))
        uploadWhen = ui.spinner(whens.map { it.label }).also(col::addView)
        col.addView(ui.note("\"During the stream\" shares the phone's upload with the live stream: fine on good mobile data or Wi-Fi; " +
            "choose \"after\" or \"Wi-Fi only\" on a weak connection."))
        limit = ui.spinner(limits.map { if (it == 0) "No upload speed limit while streaming" else "While streaming: upload at most ${it / 1000} Mbit/s" }).also(col::addView)
        col.addView(ui.note("The limit keeps room for the live picture. After the stream the upload runs at full speed."))
        pieceLen = ui.spinner(minutes.map { "Pieces of $it minutes" }).also(col::addView)
        keepLocal = check("Keep a copy on the phone after upload").also(col::addView)

        result = ui.note("")
        col.addView(ui.row(ui.button("Save + test") { saveAndTest() }, ui.button("Upload now") { uploadNow() }))
        col.addView(result)
        col.addView(ui.label("On this phone", bold = true))
        queue = ui.label("").also(col::addView)
        deleteKept = ui.button("Delete uploaded copies from the phone") { confirmDeleteKept() }.also(col::addView)

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#111111")); addView(col) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        return scroll
    }

    private fun showProvider() {
        val p = providers[provider.selectedItemPosition.coerceAtLeast(0)]
        providerHelp.text = p.help
        val needs = p.fieldHint.isNotEmpty()
        regionLabel.visibility = if (needs) View.VISIBLE else View.GONE
        region.visibility = if (needs) View.VISIBLE else View.GONE
        regionLabel.text = p.fieldHint.substringBefore(',')
        region.hint = p.fieldHint
    }

    private fun load() {
        val c = CloudConfig.load(this)
        enabled.isChecked = c.enabled
        provider.setSelection(providers.indexOf(c.provider))
        region.setText(c.regionOrEndpoint); bucket.setText(c.bucket); prefix.setText(c.prefix)
        accessKey.setText(c.accessKey); secretKey.setText(c.secretKey)
        uploadWhen.setSelection(whens.indexOf(c.uploadWhen))
        // Unknown value -> 5 minutes. (coerceAtLeast(1) would also turn "2 minutes", index 0, into 5.)
        pieceLen.setSelection(minutes.indexOf(c.segmentMinutes).let { if (it < 0) minutes.indexOf(5) else it })
        limit.setSelection(limits.indexOf(c.limitKbps).coerceAtLeast(0))
        keepLocal.isChecked = c.keepLocal
        showProvider()
    }

    private fun current() = CloudConfig(
        provider = providers[provider.selectedItemPosition.coerceAtLeast(0)],
        regionOrEndpoint = region.text.toString().trim(),
        bucket = bucket.text.toString().trim(),
        prefix = prefix.text.toString().trim(),
        accessKey = accessKey.text.toString().trim(),
        secretKey = secretKey.text.toString().trim(),
        enabled = enabled.isChecked,
        uploadWhen = whens[uploadWhen.selectedItemPosition.coerceAtLeast(0)],
        keepLocal = keepLocal.isChecked,
        segmentMinutes = minutes[pieceLen.selectedItemPosition.coerceAtLeast(0)],
        limitKbps = limits[limit.selectedItemPosition.coerceAtLeast(0)],
    )

    private fun save() = CloudConfig.save(this, current())

    private fun uploadNow() {
        save()
        result.text = when {
            current().problem() != null -> current().problem()
            CloudUploads.pending(this).isEmpty() -> "Nothing is waiting for upload."
            CloudUploads.schedule(this) -> "Upload started" + if (current().uploadWhen == CloudConfig.UploadWhen.WIFI) " (waits for Wi-Fi)" else ""
            else -> "Could not start the upload"
        }
    }

    private fun confirmDeleteKept() {
        val files = CloudUploads.kept(this)
        if (files.isEmpty()) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Delete ${files.size} uploaded file(s) from the phone?")
            .setMessage("They are in the bucket. This frees %.0f MB on the phone.".format(files.sumOf { it.length() } / 1e6))
            .setPositiveButton("Delete") { _, _ -> result.text = "Deleted ${CloudUploads.deleteKept(this)} file(s) from the phone" }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveAndTest() {
        save()
        val c = current()
        c.problem()?.let { result.text = it; return }
        result.text = "Testing: writing a small file to ${c.bucket} …"
        thread {
            val err = CloudUploads.client(this, c.copy(uploadWhen = CloudConfig.UploadWhen.LIVE)).test()
            handler.post {
                if (isFinishing) return@post
                result.text = err ?: ("OK: the bucket accepts uploads." + if (!c.enabled) " Tick \"Record live streams\" to use it." else "")
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val pending = CloudUploads.pending(this@CloudActivity)
            val kept = CloudUploads.kept(this@CloudActivity)
            deleteKept.visibility = if (kept.isEmpty()) View.GONE else View.VISIBLE
            val mb = pending.sumOf { it.length() } / 1e6
            queue.text = buildString {
                append(if (pending.isEmpty()) "Nothing waiting for upload." else "${pending.size} piece(s) waiting, %.0f MB".format(mb))
                CloudUploads.current?.let { append("\nUploading $it: ${(CloudUploads.progress * 100).toInt()} %") }
                CloudUploads.lastDone?.let { append("\nLast uploaded: $it") }
                CloudUploads.lastError?.let { append("\nProblem: $it") }
                if (kept.isNotEmpty()) append("\nKept on the phone after upload: ${kept.size} file(s), %.0f MB".format(kept.sumOf { it.length() } / 1e6))
                append("\nFolder: Android/data/${packageName}/files/Movies/Matchday")
            }
            handler.postDelayed(this, 1000)
        }
    }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, CloudActivity::class.java))

        /** One line for the streaming screens. */
        fun summary(ctx: Context): String {
            val c = CloudConfig.load(ctx)
            return when {
                !c.enabled -> "Cloud recording off"
                c.problem() != null -> "Cloud recording: settings incomplete"
                else -> "Records to ${c.provider.label} \"${c.bucket}\" · upload ${c.uploadWhen.label.lowercase()}"
            }
        }
    }
}
