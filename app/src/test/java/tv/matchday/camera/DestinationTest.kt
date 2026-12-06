package tv.matchday.camera

import tv.matchday.camera.Destination.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DestinationTest {
    @Test fun keyBecomesPlatformUrl() {
        assertEquals("rtmps://a.rtmps.youtube.com/live2/abcd-efgh-ijkl-mnop-qrst", Destination.url(Platform.YOUTUBE, " abcd-efgh-ijkl-mnop-qrst "))
        assertEquals("rtmps://ingest.global-contribute.live-video.net/app/live_123_abc", Destination.url(Platform.TWITCH, "live_123_abc"))
        // Facebook keys carry a query string
        assertEquals("rtmps://live-api-s.facebook.com:443/rtmp/FB-1-0-Ab?s_bl=1&s_ps=1", Destination.url(Platform.FACEBOOK, "FB-1-0-Ab?s_bl=1&s_ps=1"))
    }

    @Test fun pastedUrlIsKept() {
        assertEquals("rtmp://b.rtmp.youtube.com/live2?backup=1/key", Destination.url(Platform.YOUTUBE, "rtmp://b.rtmp.youtube.com/live2?backup=1/key"))
        assertEquals("rtmp://x/app/key", Destination.url(Platform.URL, "rtmp://x/app/key"))
    }

    @Test fun problems() {
        assertNotNull(Destination.problem(Platform.YOUTUBE, ""))
        assertNotNull(Destination.problem(Platform.YOUTUBE, "a b"))
        assertNotNull(Destination.problem(Platform.YOUTUBE, "https://studio.youtube.com"))
        assertNotNull(Destination.problem(Platform.URL, "example.com/live"))
        assertNull(Destination.problem(Platform.TWITCH, "live_1"))
        assertNull(Destination.url(Platform.URL, ""))
    }

    @Test fun malformedSrtIsAProblemNotACrash() {
        assertNotNull(Destination.problem(Platform.URL, "srt://192.168.1.50:889o?streamid=publish:cam1"))
        assertNull(Destination.url(Platform.URL, "srt://host:99999"))
        assertNull(Destination.url(Platform.URL, "srt://user@host:8890"))
        assertNotNull(Destination.url(Platform.URL, "srt://192.168.1.50:8890?streamid=publish:cam1"))
    }

    @Test fun displayHidesCredentials() {
        assertEquals("rtsp://cam.example/…", Destination.display("rtsp://user:secret@cam.example/live"))
        assertEquals("rtmp://server.example/…", Destination.display("rtmp://user:secret@server.example/app/key"))
    }

    @Test fun recordOnlyNeedsNoKey() {
        assertEquals(Destination.RECORD_ONLY, Destination.url(Platform.RECORD, ""))
        assertNull(Destination.problem(Platform.RECORD, ""))
        assertEquals("recording only", Destination.display(Destination.RECORD_ONLY))
        assertNull(Destination.platformOf(Destination.RECORD_ONLY))
    }

    @Test fun platformLimits() {
        val twitch = Destination.platformOf(Destination.url(Platform.TWITCH, "live_1")!!)!!
        assertEquals(6_000_000, twitch.maxBitrate); assertEquals(1080, twitch.maxHeight)
        assertEquals(0, Destination.platformOf(Destination.url(Platform.YOUTUBE, "abcd")!!)!!.maxBitrate)
        assertNull(Destination.platformOf("rtmp://my.server/app/key"))
    }

    @Test fun displayHidesKey() {
        assertEquals("YouTube", Destination.display("rtmps://a.rtmps.youtube.com/live2/secret"))
        assertEquals("Facebook", Destination.display("rtmps://live-api-s.facebook.com:443/rtmp/FB-1?s_bl=1"))
        assertEquals("rtmp://server.example/…", Destination.display("rtmp://server.example/app/secret"))
        assertEquals("srt://10.0.0.5:8890", Destination.display("srt://10.0.0.5:8890?streamid=publish:cam1:camera:pw"))
    }
}
