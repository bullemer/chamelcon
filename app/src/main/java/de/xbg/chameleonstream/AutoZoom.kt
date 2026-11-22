package de.xbg.chameleonstream

import android.os.Handler
import android.os.Looper
import com.pedro.encoder.input.sources.video.Camera2Source
import kotlin.math.abs

/**
 * Applies the zoom target the Chameleon sends ('q' packets) to the phone camera, the same way
 * the XbotGo app does (vp2.java): clamp to the camera's zoom range, then step 0.02 every 20 ms
 * (about 1x per second) towards the target so the picture glides instead of jumping.
 */
class AutoZoom(private val camera: () -> Camera2Source?, private val onZoom: (Float) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var target = 1f
    private var running = false

    var enabled = true
        set(v) { field = v; if (!v) reset() }

    fun request(zoom: Float) {
        if (!enabled || zoom <= 0f) return
        val cam = camera() ?: return
        val range = cam.getZoomRange()
        target = zoom.coerceIn(range.lower, range.upper)
        if (!running) { running = true; main.post(step) }
    }

    /** Back to wide angle (XbotGo does this when recording stops). */
    fun reset() {
        target = 1f
        if (!running) { running = true; main.post(step) }
    }

    private val step = object : Runnable {
        override fun run() {
            val cam = camera()
            if (cam == null || !cam.isRunning()) { running = false; return }
            val cur = cam.getZoom()
            if (abs(cur - target) <= 1e-4f) { running = false; return }
            val next = if (cur < target) minOf(cur + STEP, target) else maxOf(cur - STEP, target)
            cam.setZoom(next)
            onZoom(next)
            main.postDelayed(this, INTERVAL_MS)
        }
    }

    fun release() { main.removeCallbacks(step); running = false }

    companion object {
        const val STEP = 0.02f
        const val INTERVAL_MS = 20L
    }
}
