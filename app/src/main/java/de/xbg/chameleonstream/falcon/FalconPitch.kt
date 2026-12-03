package de.xbg.chameleonstream.falcon

import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pitch boundary ("ElecFence") of the Falcon: six ground points as camera angles.
 *
 * Setup over MQTT (plain topics, JSON):
 *   ElecFenceSettingStartReq {}                          -> Rsp {"ErrCode":0}
 *   ElecFenceScanReq {"Angles":[{Vertical,Type,Horizontal}…]} -> Rsp PicInfo[{Type,Horizontal,Vertical,FileName}]
 *        the Falcon turns to each angle and stores a 2560×1440 photo, served at http://<falcon>/elecfence/<FileName>
 *   ElecFenceSetPointsReq {"Points":[{Type,Pitch,Yaw}…],"SourcePoints":[]} -> Rsp {"ErrCode":0}
 *   ElecFenceSettingEndReq {"EndType":0 = save, 1 = cancel}
 *   ElecFenceGetPointsReq {} -> Rsp {"ErrCode":0,"Points":[…]}
 * Angles in degrees: yaw positive to the right, pitch positive downwards (0 = horizon).
 *
 * Point types (AutoEFencePointType in the XbotGo app): 1 far left corner, 2 near left corner,
 * 3 near right corner, 4 far right corner, 5 far end of the halfway line, 6 near end of it.
 *
 * Photo model: rectilinear camera, focal length [FOCAL_PX] at 2560 px width. Fitted from an
 * overlapping scan pair of a Falcon 6.2.1 (220 matched features, 0.23° median residual; a
 * linear-angle model fitted worse, 0.92°). The XbotGo app's own preset is 106° × 72°.
 */
object FalconPitch {
    const val SCAN_WIDTH = 2560
    const val SCAN_HEIGHT = 1440
    const val FOCAL_PX = 1042.0

    /** Scan angles exactly as the XbotGo app requests them. */
    const val SCAN_REQUEST = """{"Angles":[{"Vertical":0,"Type":0,"Horizontal":-60},{"Vertical":0,"Type":1,"Horizontal":0},{"Vertical":0,"Type":2,"Horizontal":60}]}"""

    /** Pitch used for the near halfway point when it lies below the camera (value the XbotGo app saved). */
    const val BELOW_CAMERA_PITCH = 65.6

    enum class Point(val type: Int, val label: String) {
        FAR_LEFT(1, "Far left corner"),
        FAR_RIGHT(4, "Far right corner"),
        FAR_MIDDLE(5, "Halfway line, far side"),
        NEAR_LEFT(2, "Near left corner"),
        NEAR_RIGHT(3, "Near right corner"),
        NEAR_MIDDLE(6, "Halfway line, near side (skip if not visible)");
        companion object { fun byType(t: Int) = entries.firstOrNull { it.type == t } }
    }

    data class Angle(val yaw: Double, val pitch: Double)
    /** One scan photo: the camera angle it was taken at. */
    data class Photo(val type: Int, val yaw: Double, val pitch: Double, val file: String)

    private fun deg(r: Double) = Math.toDegrees(r)
    private fun rad(d: Double) = Math.toRadians(d)

    /** Pixel (in a photo of [w]×[h]) -> camera angle. */
    fun pixelToAngle(photo: Photo, x: Double, y: Double, w: Int = SCAN_WIDTH, h: Int = SCAN_HEIGHT): Angle {
        val f = FOCAL_PX * w / SCAN_WIDTH
        val dx = x - w / 2.0; val dy = y - h / 2.0
        // ray in camera frame (x right, y down, z forward), then tilt by the photo pitch and pan by its yaw
        val p = rad(photo.pitch)
        val cy = dy * cos(p) + f * sin(p)
        val cz = -dy * sin(p) + f * cos(p)
        return Angle(photo.yaw + deg(atan2(dx, cz)), deg(atan2(cy, hypot(dx, cz))))
    }

    /** Camera angle -> pixel in [photo], or null when the direction is behind that photo. */
    fun angleToPixel(photo: Photo, a: Angle, w: Int = SCAN_WIDTH, h: Int = SCAN_HEIGHT): Pair<Double, Double>? {
        val f = FOCAL_PX * w / SCAN_WIDTH
        val yaw = rad(a.yaw - photo.yaw); val pitch = rad(a.pitch)
        // world ray relative to the photo's pan
        val rx = sin(yaw) * cos(pitch); val ry = sin(pitch); val rz = cos(yaw) * cos(pitch)
        val p = rad(photo.pitch)  // undo the photo tilt
        val cy = ry * cos(p) - rz * sin(p)
        val cz = ry * sin(p) + rz * cos(p)
        if (cz <= 1e-6) return null
        return Pair(w / 2.0 + f * rx / cz, h / 2.0 + f * cy / cz)
    }

    /** Ground position for a camera angle (camera height = 1); null at or above the horizon. */
    fun ground(a: Angle): Pair<Double, Double>? {
        if (a.pitch <= 0.05) return null
        val d = 1.0 / tan(rad(a.pitch))
        return Pair(d * sin(rad(a.yaw)), d * cos(rad(a.yaw)))
    }

    /**
     * Near end of the halfway line when it can't be tapped: where the line from the camera
     * towards the far halfway point crosses the near touchline (near left -> near right).
     * Falls back to "below the camera" (pitch [BELOW_CAMERA_PITCH]) when the touchline runs at
     * or behind the camera.
     */
    fun nearMiddle(nearLeft: Angle, nearRight: Angle, farMiddle: Angle): Angle {
        val fallback = Angle(farMiddle.yaw, BELOW_CAMERA_PITCH)
        val a = ground(nearLeft) ?: return fallback
        val b = ground(nearRight) ?: return fallback
        val dir = Pair(sin(rad(farMiddle.yaw)), cos(rad(farMiddle.yaw)))
        // solve a + t (b - a) = s * dir
        val ex = b.first - a.first; val ey = b.second - a.second
        val den = dir.first * ey - dir.second * ex
        if (kotlin.math.abs(den) < 1e-9) return fallback
        val s = (a.first * ey - a.second * ex) / den
        if (s <= 1.0 / tan(rad(BELOW_CAMERA_PITCH))) return fallback
        return Angle(farMiddle.yaw, deg(atan(1.0 / s)))
    }

    /** JSON for ElecFenceSetPointsReq. Needs all six points. */
    fun setPointsJson(points: Map<Point, Angle>): String {
        require(Point.entries.all { it in points }) { "all six points needed" }
        val list = Point.entries.sortedBy { it.type }.joinToString(",") { p ->
            val a = points.getValue(p)
            "{\"Type\":${p.type},\"Pitch\":${"%.6f".format(java.util.Locale.ROOT, a.pitch)},\"Yaw\":${"%.6f".format(java.util.Locale.ROOT, a.yaw)}}"
        }
        return "{\"Points\":[$list],\"SourcePoints\":[]}"
    }

    /** PicInfo of ElecFenceScanRsp -> photos (simple field scan; the format is flat JSON). */
    fun parsePhotos(json: String): List<Photo> =
        Regex("\\{[^{}]*\"FileName\"[^{}]*\\}").findAll(json).mapNotNull { m ->
            val o = m.value
            fun num(k: String) = Regex("\"$k\":(-?[0-9.eE+-]+)").find(o)?.groupValues?.get(1)?.toDoubleOrNull()
            val file = Regex("\"FileName\":\"([^\"]+)\"").find(o)?.groupValues?.get(1) ?: return@mapNotNull null
            Photo(num("Type")?.toInt() ?: 0, num("Horizontal") ?: return@mapNotNull null, num("Vertical") ?: 0.0, file)
        }.toList().sortedBy { it.yaw }

    /** Points of ElecFenceGetPointsRsp. */
    fun parsePoints(json: String): Map<Point, Angle> =
        Regex("\\{[^{}]*\"Type\"[^{}]*\\}").findAll(json).mapNotNull { m ->
            val o = m.value
            fun num(k: String) = Regex("\"$k\":(-?[0-9.eE+-]+)").find(o)?.groupValues?.get(1)?.toDoubleOrNull()
            val p = Point.byType(num("Type")?.toInt() ?: return@mapNotNull null) ?: return@mapNotNull null
            p to Angle(num("Yaw") ?: return@mapNotNull null, num("Pitch") ?: return@mapNotNull null)
        }.toMap()

    /** Rough sanity check before saving; returns a problem description or null. */
    fun check(points: Map<Point, Angle>): String? {
        val fl = points[Point.FAR_LEFT]; val fr = points[Point.FAR_RIGHT]; val nl = points[Point.NEAR_LEFT]; val nr = points[Point.NEAR_RIGHT]
        if (fl != null && fr != null && fl.yaw >= fr.yaw) return "The far left corner must be left of the far right corner"
        if (nl != null && nr != null && nl.yaw >= nr.yaw) return "The near left corner must be left of the near right corner"
        if (fl != null && nl != null && nl.pitch < fl.pitch) return "The near corners must be lower in the picture than the far ones"
        return null
    }

    @Suppress("unused") private fun len(x: Double, y: Double) = sqrt(x * x + y * y)
}
