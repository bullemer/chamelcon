package de.xbg.chameleonstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamTargetTest {
    @Test fun buildsMatchdayUrl() {
        assertEquals("srt://192.168.1.50:8890?streamid=publish:cam3&latency=300",
            StreamTarget.Srt("192.168.1.50", camera = "cam3").url())
    }

    @Test fun passphraseAndPassword() {
        val t = StreamTarget.Srt("10.42.0.1", camera = "cam5", latencyMs = 500,
            passphrase = "abcDEF123456", cameraPassword = "pw1")
        assertEquals("srt://10.42.0.1:8890?streamid=publish:cam5:camera:pw1&latency=500&passphrase=abcDEF123456", t.url())
        assertNull(t.validate())
    }

    @Test fun convertsBroadcastControlLink() {
        // As copied from the Matchday dashboard: URL-encoded stream id, latency in microseconds.
        val link = "srt://192.168.1.50:8890?streamid=publish%3Acam2&latency=300000&passphrase=Secret_pass-12"
        val t = StreamTarget.parseSrt(link)!!
        assertEquals("192.168.1.50", t.host)
        assertEquals("cam2", t.camera)
        assertEquals(300, t.latencyMs)
        assertEquals("Secret_pass-12", t.passphrase)
        assertEquals("srt://192.168.1.50:8890?streamid=publish:cam2&latency=300&passphrase=Secret_pass-12",
            StreamTarget.normalize(link))
    }

    @Test fun passwordInStreamId() {
        val t = StreamTarget.parseSrt("srt://host:9000?streamid=publish%3Acam1%3Acamera%3Ax%3Ay&latency=200")!!
        assertEquals(9000, t.port)
        assertEquals("x:y", t.cameraPassword)
        assertEquals(200, t.latencyMs)
    }

    @Test fun nonSrtPassesThrough() {
        assertEquals("rtmp://a/b", StreamTarget.normalize(" rtmp://a/b "))
        assertNull(StreamTarget.parseSrt("rtmp://a/b"))
    }

    @Test fun validation() {
        assertNotNull(StreamTarget.Srt("").validate())
        assertNotNull(StreamTarget.Srt("h", passphrase = "short").validate())
        assertNotNull(StreamTarget.Srt("h/x").validate())
        assertNull(StreamTarget.Srt("h").validate())
    }

    @Test fun invalidExplicitPortsNeverFallBack() {
        for (host in listOf("laptop", "[2001:db8::2]")) {
            for (port in listOf("", "typo", "-1", "+300", "0", "65536", "9999999999999999")) {
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    StreamTarget.normalize("srt://$host:$port?streamid=publish:cam2")
                }
            }
        }
    }

    @Test fun ipv6AddressAndCustomPortSurviveImport() {
        val link = "srt://[2001:db8::2]:9100?streamid=publish:cam5&latency=300"
        assertEquals(link, StreamTarget.normalize(link))
        assertEquals("2001:db8::2" to 9100, StreamTarget.address("[2001:db8::2]:9100"))
        assertEquals("2001:db8::2" to 8890, StreamTarget.address("2001:db8::2"))
        assertEquals("host" to 8890, StreamTarget.address("host"))
    }
}
