package de.xbg.chameleonstream.falcon

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import de.xbg.chameleonstream.falcon.FalconPitch.Angle
import de.xbg.chameleonstream.falcon.FalconPitch.Photo
import de.xbg.chameleonstream.falcon.FalconPitch.Point

/**
 * Shows one scan photo (16:9) with the pitch points and lines projected into it. A tap reports
 * the camera angle of the tapped pixel.
 */
class FalconPitchView(context: Context) : View(context) {
    var photo: Photo? = null
    var bitmap: Bitmap? = null
        set(v) { field = v; invalidate() }
    var points: Map<Point, Angle> = emptyMap()
        set(v) { field = v; invalidate() }
    var current: Point? = null
        set(v) { field = v; invalidate() }
    var onTap: ((Angle) -> Unit)? = null

    private val dst = RectF()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#80CBC4"); strokeWidth = 4f; style = Paint.Style.STROKE }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFB300") }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f; setShadowLayer(4f, 0f, 0f, Color.BLACK) }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; textSize = 40f; textAlign = Paint.Align.CENTER }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, width * 9 / 16)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val b = bitmap; val p = photo
        if (b == null || p == null) { c.drawText("Scan the pitch to get the photos", width / 2f, height / 2f, hint); return }
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawBitmap(b, null, dst, null)
        fun toView(a: Angle): Pair<Float, Float>? = FalconPitch.angleToPixel(p, a, b.width, b.height)
            ?.let { (x, y) -> Pair((x * width / b.width).toFloat(), (y * height / b.height).toFloat()) }
        // pitch outline: far line, near line, both touchlines, halfway line
        val segs = listOf(Point.FAR_LEFT to Point.FAR_MIDDLE, Point.FAR_MIDDLE to Point.FAR_RIGHT, Point.NEAR_LEFT to Point.NEAR_MIDDLE,
            Point.NEAR_MIDDLE to Point.NEAR_RIGHT, Point.FAR_LEFT to Point.NEAR_LEFT, Point.FAR_RIGHT to Point.NEAR_RIGHT, Point.FAR_MIDDLE to Point.NEAR_MIDDLE)
        for ((a, bb) in segs) {
            val pa = points[a]?.let(::toView) ?: continue
            val pb = points[bb]?.let(::toView) ?: continue
            c.drawLine(pa.first, pa.second, pb.first, pb.second, line)
        }
        for ((pt, ang) in points) {
            val v = toView(ang) ?: continue
            if (v.first < -50 || v.first > width + 50 || v.second < -50 || v.second > height + 50) continue
            c.drawCircle(v.first, v.second, 14f, dotFill); c.drawCircle(v.first, v.second, 14f, dotRing)
            c.drawText(pt.type.toString(), v.first + 18f, v.second - 14f, text)
        }
        current?.let { c.drawText("Tap: ${it.label}", 20f, 44f, text) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = bitmap ?: return false; val p = photo ?: return false
        if (e.action == MotionEvent.ACTION_UP) {
            val x = e.x.toDouble() * b.width / width; val y = e.y.toDouble() * b.height / height
            onTap?.invoke(FalconPitch.pixelToAngle(p, x, y, b.width, b.height))
        }
        return true
    }
}
