package de.xbg.chameleonstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoQualityTest {
    @Test fun hevcNeedsLessBitrate() {
        VideoQuality.all.forEach { assertTrue(it.h265 < it.h264) }
    }

    @Test fun labels() {
        val q = VideoQuality.byId("1080p")
        assertEquals("1080p  (1920×1080 · 6 Mbit/s)", q.label(false))
        assertEquals("1080p  (1920×1080 · 3.5 Mbit/s)", q.label(true))
    }

    @Test fun defaults() {
        assertEquals("720p", VideoQuality.byId(null, CamMode.REPORTER.defaultQuality).id)
        assertEquals("1080p", VideoQuality.byId("bogus").id)
        assertEquals(CamMode.GIMBAL, CamMode.byKey(null))
        assertEquals(CamMode.REPORTER, CamMode.byKey("reporter"))
    }
}
