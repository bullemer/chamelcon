package tv.matchday.camera.falcon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.TextView
import tv.matchday.camera.falcon.FalconPitch.Angle
import tv.matchday.camera.falcon.FalconPitch.Point

/**
 * Pitch tab: shows the boundary saved on the Falcon and sets a new one: the Falcon takes
 * three photos, the user taps the corners and the halfway line on them (see [FalconPitch]).
 */
class FalconPitchTab(host: FalconHost) : FalconTab(host) {
    private lateinit var info: TextView
    private lateinit var photoView: FalconPitchView
    private lateinit var step: TextView
    private lateinit var photoButtons: List<Button>
    private lateinit var scanBtn: Button
    private lateinit var undoBtn: Button
    private lateinit var skipBtn: Button
    private lateinit var saveBtn: Button
    private lateinit var cancelBtn: Button
    private var photos: List<FalconPitch.Photo> = emptyList()
    private var bitmaps: List<Bitmap?> = emptyList()
    private var shownPhoto = 1
    private val points = LinkedHashMap<Point, Angle>()
    private var saved: Map<Point, Angle> = emptyMap()
    private var skippedNearMiddle = false
    /** True between "Scan" and "Save"/"Cancel": the Falcon is in its setup mode. */
    var editing = false; private set
    override val view: View
    /** Photos and their buttons: cover the preview while the boundary is set. */
    private val photoPane: View
    private var shown = false

    init {
        // Fills the preview's 16:9 box; the photo buttons lie over its lower edge.
        photoPane = android.widget.FrameLayout(host.activity).apply {
            setBackgroundColor(Color.BLACK)
            photoView = FalconPitchView(context)
            photoView.onTap = { a -> onTap(a) }
            addView(photoView, android.widget.FrameLayout.LayoutParams(-1, -1))
            photoButtons = listOf("◀ Left", "Centre", "Right ▶").mapIndexed { i, t -> ui.small(t) { showPhoto(i) } }
            addView(ui.row(*photoButtons.toTypedArray()), android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        }
        view = ui.column().apply {
            addView(ui.section("Pitch boundary", first = true))
            info = ui.note("")
            addView(info)
            addView(ui.note("The Falcon tracks inside this boundary. Set it once per pitch: scan, then tap the points on the photos " +
                "(the photos appear in place of the picture; switch between left, centre and right photo)."))
            scanBtn = ui.button("Scan the pitch") { scan() }
            addView(scanBtn)
            addView(ui.note("The Falcon turns left and right to take three photos (about 10 s)."))
            step = TextView(context).apply { setTextColor(Color.parseColor("#FFB300")); textSize = 15f; setPadding(0, ui.dp(8), 0, ui.dp(4)) }
            addView(step)
            undoBtn = ui.button("Undo") { undo() }
            skipBtn = ui.button("Not visible") { skippedNearMiddle = true; render() }
            addView(ui.row(undoBtn, skipBtn))
            saveBtn = ui.button("Save on the Falcon") { save() }
            cancelBtn = ui.button("Cancel") { cancel() }
            addView(ui.row(saveBtn, cancelBtn))
        }
        render()
    }

    override fun onShown() { shown = true; refresh(); updateCover() }
    override fun onHidden() { shown = false; updateCover() }

    /** The photos replace the preview while a boundary is being set and this tab is shown. */
    private fun updateCover() = host.cover(if (shown && editing) photoPane else null)
    override fun onConnected() = refresh()

    /** [note] (e.g. why a scan failed) stays in front of the boundary state. */
    private fun refresh(note: String? = null) {
        if (!host.connected) { info.text = listOfNotNull(note, "Connect to the Falcon first.").joinToString(" "); return }
        if (editing) return
        info.text = note ?: "Reading …"
        host.bg({ info.text = listOfNotNull(note, "Could not read the pitch boundary: $it").joinToString(" ") }) {
            val r = host.link().use { it.request("ElecFenceGetPointsReq", "ElecFenceGetPointsRsp", "{}".toByteArray()) }?.let { String(it) }
            val pts = r?.let(FalconPitch::parsePoints)
            host.post {
                saved = pts ?: emptyMap()
                info.text = listOfNotNull(note, when { pts == null -> "No answer from the Falcon"; pts.isEmpty() -> "No pitch boundary set on the Falcon."; else -> "Pitch boundary set (${pts.size} points)." }).joinToString(" ")
                if (!editing) photoView.points = saved
                render()
            }
        }
    }

    private fun nextPoint(): Point? = Point.entries.firstOrNull { it !in points && !(it == Point.NEAR_MIDDLE && skippedNearMiddle) }

    override fun render() {
        val next = if (editing) nextPoint() else null
        photoView.current = next
        updateCover()
        step.text = when {
            !editing -> ""
            photos.isEmpty() -> "Scanning …"
            next != null -> "Step ${Point.entries.indexOf(next) + 1}/6: tap the ${next.label.lowercase()}"
            else -> "All points set. Check the lines, then save."
        }
        scanBtn.isEnabled = !editing && host.connected
        undoBtn.isEnabled = editing && (points.isNotEmpty() || skippedNearMiddle)
        skipBtn.isEnabled = editing && next == Point.NEAR_MIDDLE
        saveBtn.isEnabled = editing && next == null
        cancelBtn.isEnabled = editing
        photoButtons.forEachIndexed { i, b -> b.isEnabled = i < bitmaps.size && bitmaps[i] != null; b.alpha = if (i == shownPhoto) 1f else 0.6f }
    }

    private fun showPhoto(i: Int) {
        if (i !in photos.indices) return
        shownPhoto = i
        photoView.photo = photos[i]; photoView.bitmap = bitmaps.getOrNull(i)
        render()
    }

    private fun scan() {
        if (host.control?.state?.record?.active == true) { info.text = "Stop recording first"; return }
        val web = host.files() ?: return
        editing = true; points.clear(); skippedNearMiddle = false
        photos = emptyList(); bitmaps = emptyList()
        photoView.points = emptyMap(); photoView.bitmap = null
        render()
        // On any failure leave the setup mode again, or the screen would stay on "Scanning …".
        host.bg({ cancel("Scan failed: $it.") }) {
            val shots = host.link().use { l ->
                l.request("ElecFenceSettingStartReq", "ElecFenceSettingStartRsp", "{}".toByteArray(), 8000)
                    ?: error("the Falcon did not start the pitch setup")
                l.request("ElecFenceScanReq", "ElecFenceScanRsp", FalconPitch.SCAN_REQUEST.toByteArray(), 45000)?.let { FalconPitch.parsePhotos(String(it)) }
            }
            if (shots.isNullOrEmpty()) error("the Falcon sent no photos")
            val loaded = shots.map { ph ->
                runCatching {
                    val c = web.openPath("elecfence/${ph.file}")
                    try { c.inputStream.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 }) } }
                    finally { c.disconnect() }
                }.getOrNull()
            }
            if (loaded.all { it == null }) error("the photos could not be downloaded")
            host.post {
                photos = shots; bitmaps = loaded
                info.text = "Photos ready. Existing boundary (if any) is replaced when you save."
                showPhoto(shots.size / 2)
            }
        }
    }

    private fun onTap(a: Angle) {
        if (!editing) return
        val next = nextPoint() ?: return
        points[next] = a
        photoView.points = HashMap(points)
        render()
    }

    private fun undo() {
        if (skippedNearMiddle && Point.entries.all { it in points || it == Point.NEAR_MIDDLE }) skippedNearMiddle = false
        else points.keys.lastOrNull()?.let { points.remove(it) }
        photoView.points = HashMap(points)
        render()
    }

    private fun save() {
        val pts = HashMap(points)
        if (Point.NEAR_MIDDLE !in pts) {
            pts[Point.NEAR_MIDDLE] = FalconPitch.nearMiddle(pts.getValue(Point.NEAR_LEFT), pts.getValue(Point.NEAR_RIGHT), pts.getValue(Point.FAR_MIDDLE))
        }
        FalconPitch.check(pts)?.let { info.text = it; return }
        info.text = "Saving …"
        host.bg({ info.text = "Saving failed: $it" }) {
            val problem = host.link().use { l ->
                val set = l.request("ElecFenceSetPointsReq", "ElecFenceSetPointsRsp", FalconPitch.setPointsJson(pts).toByteArray(), 8000)?.let { String(it) }
                if (set == null || !set.contains("\"ErrCode\":0")) return@use "The Falcon did not accept the points (${set ?: "no answer"})"
                l.request("ElecFenceSettingEndReq", "ElecFenceSettingEndRsp", "{\"EndType\":0}".toByteArray(), 8000)
                null
            }
            host.post {
                if (problem != null) { info.text = problem; return@post }
                editing = false
                refresh("Pitch boundary saved on the Falcon.")
                render()
            }
        }
    }

    /** Cancels the setup: nothing is saved and the Falcon leaves its setup mode. */
    fun cancel(note: String? = null) {
        editing = false
        points.clear(); skippedNearMiddle = false
        photoView.points = saved
        render()
        host.bg({ if (note != null) info.text = note }) {
            host.link().use { it.request("ElecFenceSettingEndReq", "ElecFenceSettingEndRsp", "{\"EndType\":1}".toByteArray(), 8000) }
            host.post { refresh(note) }
        }
    }
}
