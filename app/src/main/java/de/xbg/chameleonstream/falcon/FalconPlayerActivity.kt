package de.xbg.chameleonstream.falcon

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Plays a recording (or shows a photo) straight from the Falcon's SD card. Runs in this app so
 * the process can be bound to the Wi-Fi that reaches the Falcon: on the Falcon hotspot (no
 * internet) other apps would try mobile data and fail.
 */
class FalconPlayerActivity : AppCompatActivity() {
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private var bound = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        val host = intent.getStringExtra(EXTRA_HOST) ?: ""
        val network = FalconNet(this).pathTo(host).network
        // Bind only if nobody did: a live stream to a local server keeps its own binding, and
        // unbinding it here when the player closes would cut that stream.
        if (network != null && cm.boundNetworkForProcess == null) bound = cm.bindProcessToNetwork(network)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        val msg = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER; text = "Loading …" }
        root.addView(msg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        if (url.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") }) {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            root.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            thread {
                val bmp = runCatching {
                    val c = (network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
                    c.inputStream.use { BitmapFactory.decodeStream(it) }.also { c.disconnect() }
                }.getOrNull()
                runOnUiThread { if (bmp != null) { img.setImageBitmap(bmp); msg.text = "" } else msg.text = "Could not load the photo" }
            }
        } else {
            val video = VideoView(this)
            root.addView(video, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            video.setMediaController(MediaController(this).also { it.setAnchorView(video) })
            video.setOnPreparedListener { msg.text = ""; video.start() }
            video.setOnErrorListener { _, what, extra -> msg.text = "Could not play the video ($what/$extra)"; true }
            video.setVideoURI(Uri.parse(url))
        }
    }

    override fun onDestroy() {
        if (bound) cm.bindProcessToNetwork(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_HOST = "host"
    }
}
