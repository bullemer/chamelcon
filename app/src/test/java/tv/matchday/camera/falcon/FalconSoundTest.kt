package tv.matchday.camera.falcon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FalconSoundTest {
    private val falconFrame = byteArrayOf(1, 2, 3, 4, 5)

    private class Feed(override val key: String, override val sampleRate: Int, override val channels: Int) : MicFeed {
        override val queue = MicQueue(prime = 2, max = 4)
        var stopped = false
        override fun stop() { stopped = true }
    }

    private val opened = mutableListOf<Feed>()
    private val problems = mutableListOf<String>()
    private var available = true
    private val sound = FalconSound({ k, r, c -> if (available) Feed(k, r, c).also { opened += it } else null }) { problems += it }

    @Test fun `the Falcon's sound passes unchanged`() {
        assertSame(falconFrame, sound.frame(falconFrame, 48000, 2))
        assertTrue(opened.isEmpty())
    }

    @Test fun `mute replaces every frame with silence of the same channel layout`() {
        sound.muted = true
        assertArrayEquals(FalconSound.silence(2), sound.frame(falconFrame, 48000, 2))
        assertArrayEquals(FalconSound.silence(1), sound.frame(falconFrame, 48000, 1))
        assertEquals(6, FalconSound.silence(2).size)   // the verified frames, see FalconSound
        assertEquals(4, FalconSound.silence(1).size)
        sound.muted = false
        assertSame(falconFrame, sound.frame(falconFrame, 48000, 2))
    }

    @Test fun `a microphone of the phone replaces the Falcon's sound frame for frame`() {
        sound.micKey = "usb|RX"
        assertArrayEquals(FalconSound.silence(2), sound.frame(falconFrame, 48000, 2))   // collecting
        val feed = opened.single()
        assertEquals(Triple("usb|RX", 48000, 2), Triple(feed.key, feed.sampleRate, feed.channels))
        val a = byteArrayOf(10); val b = byteArrayOf(11)
        feed.queue.offer(a); feed.queue.offer(b)
        assertSame(a, sound.frame(falconFrame, 48000, 2))
        assertSame(b, sound.frame(falconFrame, 48000, 2))
        assertArrayEquals(FalconSound.silence(2), sound.frame(falconFrame, 48000, 2))   // ran empty
        assertEquals(1, opened.size)
    }

    @Test fun `mute also silences the phone's microphone and keeps it open`() {
        sound.micKey = "default"
        sound.frame(falconFrame, 48000, 2)
        val feed = opened.single()
        repeat(3) { feed.queue.offer(byteArrayOf(it.toByte())) }
        sound.muted = true
        assertArrayEquals(FalconSound.silence(2), sound.frame(falconFrame, 48000, 2))
        assertEquals(false, feed.stopped)
        assertEquals(2, feed.queue.size())   // frames keep flowing, so unmuting is not late
    }

    @Test fun `a microphone that cannot be opened leaves the Falcon's sound and is not retried per frame`() {
        available = false
        sound.micKey = "default"
        assertSame(falconFrame, sound.frame(falconFrame, 48000, 2))
        assertSame(falconFrame, sound.frame(falconFrame, 48000, 2))
        assertEquals(1, problems.size)
        available = true
        sound.release()   // e.g. the permission was granted
        assertArrayEquals(FalconSound.silence(2), sound.frame(falconFrame, 48000, 2))
        assertEquals(1, opened.size)
    }

    @Test fun `changing the choice closes the microphone`() {
        sound.micKey = "default"
        sound.frame(falconFrame, 48000, 2)
        sound.micKey = "wired"
        sound.frame(falconFrame, 48000, 2)
        assertTrue(opened[0].stopped)
        assertEquals("wired", opened[1].key)
        sound.micKey = FalconSound.FALCON
        assertSame(falconFrame, sound.frame(falconFrame, 48000, 2))
        assertTrue(opened[1].stopped)
    }

    @Test fun `the queue collects a few frames, bounds the delay and starts collecting again when empty`() {
        val q = MicQueue(prime = 3, max = 5)
        q.offer(byteArrayOf(0)); q.offer(byteArrayOf(1))
        assertNull(q.take())
        q.offer(byteArrayOf(2))
        assertEquals(0, q.take()!![0].toInt())
        repeat(8) { q.offer(byteArrayOf((10 + it).toByte())) }   // 2 left + 8 = 10, room for 5
        assertEquals(5, q.size())
        assertEquals(5L, q.dropped)
        assertEquals(13, q.take()!![0].toInt())
        repeat(4) { q.take() }
        assertNull(q.take())                 // empty
        q.offer(byteArrayOf(99))
        assertNull(q.take())                 // collecting again
    }
}
