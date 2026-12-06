package tv.matchday.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureTest {
    @Test fun frameRatesTheCameraCanHold() {
        // a typical phone: 30 and 60 steady, nothing that ends at 50
        val phone = listOf(15 to 30, 30 to 30, 15 to 60, 60 to 60)
        assertEquals(listOf(30, 60), Picture.fpsChoices(phone, 60))
        // at 4K the same camera delivers 30 only
        assertEquals(listOf(30), Picture.fpsChoices(phone, 30))
        // a camera with a 50 fps mode
        assertEquals(listOf(30, 50, 60), Picture.fpsChoices(phone + (50 to 50), 60))
        // emulator and old phones
        assertEquals(listOf(30), Picture.fpsChoices(listOf(5 to 30, 30 to 30), 30))
        assertEquals(listOf(30), Picture.fpsChoices(emptyList(), 0))
    }

    @Test fun savedRateFallsBackTo30() {
        assertEquals(60, Picture.fps(60, listOf(30, 60)))
        assertEquals(30, Picture.fps(60, listOf(30)))
        assertEquals(30, Picture.fps(25, listOf(30, 50, 60)))
    }

    @Test fun bitrates() {
        assertEquals(6_000_000, Picture.bitrate(6_000_000, 30))
        assertEquals(9_000_000, Picture.bitrate(6_000_000, 60))
        assertEquals(9_000_000, Picture.bitrate(6_000_000, 50))
        val q = VideoQuality.byId("1080p")
        assertEquals("1080p  (1920×1080 · 6 Mbit/s)", q.label(false))
        assertEquals("1080p  (1920×1080 · 9 Mbit/s)", q.label(false, 60))
        assertEquals(5_250_000, q.bitrate(true, 60))
    }

    @Test fun brightness() {
        assertEquals("normal", Picture.evText(0, 1f / 6))
        assertEquals("+1.0 EV (brighter)", Picture.evText(6, 1f / 6))
        assertEquals("-0.7 EV (darker)", Picture.evText(-2, 1f / 3))
        assertEquals(12, Picture.exposure(40, -12, 12))
        assertEquals(-3, Picture.exposure(-3, -12, 12))
        assertEquals(0, Picture.exposure(5, 0, -1))   // camera reports no range
    }
}
