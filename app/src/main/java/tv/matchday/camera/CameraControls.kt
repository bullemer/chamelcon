package tv.matchday.camera

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.pedro.encoder.input.sources.video.Camera2Source

/**
 * The phone camera's picture on the phone camera / Chameleon screen: frame rate, brightness,
 * exposure and white balance locks, stabilisation, and the manual zoom (W / − / +, pinch,
 * zoom from the dashboard). Part of [MainActivity].
 */
internal class CameraControls(private val a: MainActivity) {

    companion object {
        const val ZOOM_STEP = 1.15f       // one tap on + / −
    }

    private val prefs get() = a.prefs
    private val stream get() = a.stream
    private val role get() = a.role
    private val fixedMode get() = a.fixedMode
    private val zoom get() = a.zoom
    private var fps
        get() = a.fps
        set(v) { a.fps = v }
    private fun toast(msg: String) = a.toast(msg)
    private fun refreshInfo() = a.refreshInfo()

    // Picture settings of the phone's camera (see Picture): brightness, locks; the frame rate is a.fps.
    private var fpsChoices = listOf(Picture.DEFAULT_FPS)
    var exposureIndex = 0
    private var exposureMin = 0
    private var exposureStepEv = 0f
    private lateinit var fpsSpinner: Spinner
    private lateinit var exposureLabel: TextView
    private lateinit var exposureBar: android.widget.SeekBar
    private lateinit var exposureLock: android.widget.CheckBox
    private lateinit var wbLock: android.widget.CheckBox

    fun applyStabilization() {
        val cam = stream?.videoSource as? Camera2Source ?: return
        if (!cam.isRunning()) return
        try {
            if (role == CamMode.REPORTER && a.stabilize.isChecked) {
                if (!cam.enableOpticalVideoStabilization()) cam.enableVideoStabilization()
            } else {
                cam.disableOpticalVideoStabilization()
                cam.disableVideoStabilization()
            }
        } catch (e: Exception) {
            android.util.Log.w("MatchdayCamera", "stabilisation", e)
        }
        applyPicture()
    }

    /** After front/back switch: the other camera has its own brightness range; the locks start open on it. */
    fun afterCameraSwitch() {
        exposureLock.isChecked = false; wbLock.isChecked = false; refreshExposureRange(); applyStabilization()
    }

    // ---------------------------------------------------------------- picture: frame rate, brightness, locks

    /** The camera in use (the back camera before one is open). */
    private fun cameraInfo(): android.hardware.camera2.CameraCharacteristics? = runCatching {
        val cm = a.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
        val open = (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.let { runCatching { it.getCurrentCameraId() }.getOrNull() }
        val id = open ?: cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull()
        id?.let(cm::getCameraCharacteristics)
    }.getOrNull()

    /** Frame rates the camera holds steadily at resolution [q]. */
    fun fpsChoicesFor(q: VideoQuality): List<Int> {
        val c = cameraInfo() ?: return listOf(Picture.DEFAULT_FPS)
        val ranges = c.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower to it.upper }.orEmpty()
        val frameNs = runCatching {
            c.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputMinFrameDuration(android.graphics.SurfaceTexture::class.java, android.util.Size(q.width, q.height))
        }.getOrNull() ?: 0L
        val maxAtSize = if (frameNs > 0) Math.round(1e9 / frameNs).toInt() else Picture.DEFAULT_FPS
        return Picture.fpsChoices(ranges, maxAtSize)
    }

    fun setupPicture() {
        val fpsBox = a.findViewById<LinearLayout>(R.id.fpsBox)
        val pictureBox = a.findViewById<LinearLayout>(R.id.pictureBox)
        fun caption(t: String) = TextView(a).apply { text = t; textSize = 12f; setTextColor(android.graphics.Color.parseColor("#BBBBBB")) }
        fun box(t: String) = android.widget.CheckBox(a).apply { text = t; setTextColor(android.graphics.Color.WHITE); textSize = 13f }
        fpsSpinner = Spinner(a).apply { backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }
        exposureLabel = TextView(a).apply { textSize = 13f; setTextColor(android.graphics.Color.WHITE) }
        exposureBar = android.widget.SeekBar(a)
        exposureLock = box("Lock exposure")
        wbLock = box("Lock white balance")
        fpsBox.addView(caption("Frames per second"))
        fpsBox.addView(fpsSpinner)
        pictureBox.addView(exposureLabel)
        pictureBox.addView(exposureBar)
        pictureBox.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(exposureLock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(wbLock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })

        fps = prefs.getInt("fps_${role.key}", Picture.DEFAULT_FPS)
        refreshFpsChoices()
        fpsSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val f = fpsChoices.getOrNull(pos) ?: return
                if (f != fps && !a.reconfigureVideo(a.quality, a.hevc, f)) fpsSpinner.setSelection(fpsChoices.indexOf(fps).coerceAtLeast(0))
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        exposureIndex = prefs.getInt("exposure_${role.key}", 0)
        refreshExposureRange()
        exposureBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: android.widget.SeekBar, position: Int, fromUser: Boolean) {
                if (!fromUser) return
                exposureIndex = position + exposureMin
                prefs.edit().putInt("exposure_${role.key}", exposureIndex).apply()
                showExposure()
                applyPicture()
            }
            override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
        })
        // The locks are never saved: after a restart the camera sets itself to the light again.
        exposureLock.setOnClickListener { applyPicture() }
        wbLock.setOnClickListener { applyPicture() }
    }

    /** The frame rates for the current resolution and camera; the chosen one falls back to 30 when it is gone. */
    fun refreshFpsChoices() {
        fpsChoices = fpsChoicesFor(a.quality)
        fps = Picture.fps(fps, fpsChoices)
        fpsSpinner.adapter = ArrayAdapter(a, R.layout.spinner_item, fpsChoices.map { if (it == Picture.DEFAULT_FPS) "$it" else "$it  (smoother, needs more data)" }).also {
            it.setDropDownViewResource(R.layout.spinner_dropdown_item)
        }
        fpsSpinner.setSelection(fpsChoices.indexOf(fps).coerceAtLeast(0))
    }

    fun refreshExposureRange() {
        val c = cameraInfo()
        val range = c?.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        exposureStepEv = c?.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val min = range?.lower ?: 0; val max = range?.upper ?: 0
        exposureMin = min
        exposureIndex = Picture.exposure(exposureIndex, min, max)
        exposureBar.max = (max - min).coerceAtLeast(0)
        exposureBar.progress = exposureIndex - min
        exposureBar.isEnabled = max > min
        showExposure()
    }

    private fun showExposure() {
        exposureLabel.text = if (exposureBar.isEnabled) "Brightness: ${Picture.evText(exposureIndex, exposureStepEv)}" else "Brightness: this camera has no setting"
    }

    /** Sends brightness and the two locks to the running camera (again after every camera start). */
    private fun applyPicture() {
        if (!::exposureLock.isInitialized) return
        val cam = stream?.videoSource as? Camera2Source ?: return
        if (!cam.isRunning()) return
        try {
            if (exposureBar.isEnabled) cam.setExposure(exposureIndex)
            if (exposureLock.isChecked) {
                if (!cam.enableExposureLock()) { exposureLock.isChecked = false; toast("This camera cannot lock the exposure") }
            } else cam.disableExposureLock()
            if (wbLock.isChecked) {
                if (!cam.enableWhiteBalanceLock()) { wbLock.isChecked = false; toast("This camera cannot lock the white balance") }
            } else cam.disableWhiteBalanceLock()
        } catch (e: Exception) {
            android.util.Log.w("MatchdayCamera", "picture settings", e)
        }
    }

    /** Logs the phone's cameras once (lens, zoom range, sizes) — helps with wide-angle support. */
    fun logCameras() {
        try {
            val cm = a.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                val k = android.hardware.camera2.CameraCharacteristics::class.java
                val facing = c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                val focal = c.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()
                val zr = if (Build.VERSION.SDK_INT >= 30) c.get(android.hardware.camera2.CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.toString() else "n/a"
                val sizes = c.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.take(6)?.joinToString()
                android.util.Log.i("ChameleonCams", "camera $id facing=$facing focal=[$focal] zoomRange=$zr sizes=$sizes ${k.simpleName}")
            }
        } catch (e: Exception) {
            android.util.Log.w("ChameleonCams", "camera list failed", e)
        }
    }

    // ---------------------------------------------------------------- zoom

    /** Gimbal mode with auto zoom: the gimbal decides, the operator cannot zoom. */
    fun remoteZoomAllowed() = role != CamMode.GIMBAL || !a.autoZoomSwitch.isChecked

    fun applyRemoteZoom(z: Float) {
        if (!remoteZoomAllowed()) return
        zoom.home = z
        if (role == CamMode.FIXED) prefs.edit().putFloat("fixedZoom", z).apply()
        zoom.reset()   // glides to the new zoom (0.02 per 20 ms)
        a.zoomText = "zoom %.2fx (remote)".format(z)
        refreshInfo()
    }

    /** W / − / + in the top bar: manual zoom whenever the gimbal does not zoom (fixed, reporter,
     *  gimbal with auto zoom off). In fixed mode the zoom is the camera's saved framing. */
    fun setupZoomButtons() {
        a.findViewById<Button>(R.id.zoomWide).setOnClickListener { zoomRange()?.let { setManualZoom(it.lower) } }
        a.findViewById<Button>(R.id.zoomOut).setOnClickListener { stepZoom(1 / ZOOM_STEP) }
        a.findViewById<Button>(R.id.zoomIn).setOnClickListener { stepZoom(ZOOM_STEP) }
    }

    fun zoomRange() = try { (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.getZoomRange() } catch (e: Exception) { null }

    fun currentZoom(): Float? = (stream?.videoSource as? Camera2Source)?.takeIf { it.isRunning() }?.let { zoom.goal ?: it.getZoom() }

    private fun stepZoom(factor: Float) {
        val range = zoomRange() ?: return
        val cur = currentZoom() ?: return
        setManualZoom((cur * factor).coerceIn(range.lower, range.upper))
    }

    private fun setManualZoom(z: Float) {
        if (!remoteZoomAllowed()) return
        zoom.home = z
        if (role == CamMode.FIXED) prefs.edit().putFloat("fixedZoom", z).apply()
        zoom.reset()   // glides there (0.02 per 20 ms)
        a.zoomText = "zoom %.2fx".format(z)
        refreshInfo()
    }

    fun showZoomRow() {
        a.zoomRow.visibility = if (remoteZoomAllowed()) View.VISIBLE else View.GONE
    }

    /** Pinch on the preview to zoom by hand while auto zoom is off. */
    @SuppressLint("ClickableViewAccessibility")
    fun setupPinchZoom() {
        a.preview.setOnTouchListener { _, ev ->
            val cam = stream?.videoSource as? Camera2Source
            if (!zoom.enabled && cam != null && ev.pointerCount > 1) {
                cam.setZoom(ev)
                a.zoomText = "zoom %.2fx".format(cam.getZoom())
                if (fixedMode) {
                    zoom.home = cam.getZoom()
                    prefs.edit().putFloat("fixedZoom", cam.getZoom()).apply()
                }
                refreshInfo()
            }
            true
        }
    }
}
