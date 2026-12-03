package de.xbg.chameleonstream.falcon

import de.xbg.chameleonstream.falcon.FalconPitch.Angle
import de.xbg.chameleonstream.falcon.FalconPitch.Photo
import de.xbg.chameleonstream.falcon.FalconPitch.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.hypot

class FalconPitchTest {
    private val centre = Photo(1, -3.5, -0.0155, "SCAN_1.jpg")

    @Test fun centrePixelIsPhotoAngle() {
        val a = FalconPitch.pixelToAngle(Photo(1, 10.0, 0.0, "x"), 1280.0, 720.0)
        assertEquals(10.0, a.yaw, 1e-9); assertEquals(0.0, a.pitch, 1e-9)
    }

    @Test fun roundTrip() {
        for ((x, y) in listOf(100.0 to 100.0, 2400.0 to 1300.0, 1280.0 to 1400.0, 640.0 to 720.0)) {
            val a = FalconPitch.pixelToAngle(centre, x, y)
            val p = FalconPitch.angleToPixel(centre, a)!!
            assertEquals(x, p.first, 1e-6); assertEquals(y, p.second, 1e-6)
        }
        assertNull(FalconPitch.angleToPixel(centre, Angle(centre.yaw + 120, 0.0)))
    }

    @Test fun fieldOfViewMatchesFit() {
        val left = FalconPitch.pixelToAngle(Photo(0, 0.0, 0.0, "x"), 0.0, 720.0)
        assertEquals(-50.8, left.yaw, 0.2)  // HFOV ~101.7 deg
        val bottom = FalconPitch.pixelToAngle(Photo(0, 0.0, 0.0, "x"), 1280.0, 1440.0)
        assertTrue(bottom.pitch > 0)        // down is positive
    }

    @Test fun nearMiddleFromGeometry() {
        // camera 1 m up, 10 m behind the near touchline; pitch 100 m x 60 m, halfway line straight ahead
        fun ang(x: Double, y: Double) = Angle(Math.toDegrees(atan2(x, y)), Math.toDegrees(atan(1.0 / hypot(x, y))))
        val nl = ang(-50.0, 10.0); val nr = ang(50.0, 10.0); val fm = ang(0.0, 70.0)
        val nm = FalconPitch.nearMiddle(nl, nr, fm)
        assertEquals(0.0, nm.yaw, 1e-9)
        assertEquals(Math.toDegrees(atan(1.0 / 10.0)), nm.pitch, 1e-6)
        // camera standing on the touchline: near corners at the sides -> "below the camera"
        val below = FalconPitch.nearMiddle(ang(-50.0, 0.0), ang(50.0, 0.0), fm)
        assertEquals(FalconPitch.BELOW_CAMERA_PITCH, below.pitch, 1e-9)
    }

    @Test fun jsonFormats() {
        val captured = """{"ErrCode":0,"PicInfo":[{"Type":0,"Horizontal":-60.000335693359375,"Vertical":-0.17578125,"FileName":"SCAN_0.jpg"},{"Type":1,"Horizontal":-3.4998779296875,"Vertical":-0.01549316942691803,"FileName":"SCAN_1.jpg"},{"Type":2,"Horizontal":59.9901123046875,"Vertical":-0.00450684130191803,"FileName":"SCAN_2.jpg"}]}"""
        val photos = FalconPitch.parsePhotos(captured)
        assertEquals(listOf("SCAN_0.jpg", "SCAN_1.jpg", "SCAN_2.jpg"), photos.map { it.file })
        assertEquals(-60.000335693359375, photos[0].yaw, 1e-12)

        val get = """{"ErrCode":0,"Points":[{"Type":1,"Yaw":-31.029256820678711,"Pitch":0},{"Type":2,"Yaw":-95.577552795410156,"Pitch":2.4605984687805176},{"Type":3,"Yaw":98.0673294067383,"Pitch":2.4605984687805176},{"Type":4,"Yaw":33.519035339355469,"Pitch":0},{"Type":5,"Yaw":1.244888306,"Pitch":0},{"Type":6,"Yaw":1.244888306,"Pitch":65.61855532}]}"""
        val pts = FalconPitch.parsePoints(get)
        assertEquals(6, pts.size)
        assertEquals(-31.029256820678711, pts.getValue(Point.FAR_LEFT).yaw, 1e-12)
        val json = FalconPitch.setPointsJson(pts)
        assertTrue(json.startsWith("{\"Points\":[{\"Type\":1,\"Pitch\":0.000000,\"Yaw\":-31.029257}"))
        assertTrue(json.endsWith("],\"SourcePoints\":[]}"))
        assertNull(FalconPitch.check(pts))
        assertNotNull(FalconPitch.check(pts + (Point.FAR_LEFT to Angle(40.0, 0.0))))
    }
}
