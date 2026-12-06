package tv.matchday.camera.falcon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TopicRouterTest {
    private val log = mutableListOf<String>()
    private val r = TopicRouter(sub = { synchronized(log) { log += "+$it" } }, unsub = { synchronized(log) { log += "-$it" } })

    /** The bug: format's CSR request unsubscribed CSA and the standing SD-status handler went deaf. */
    @Test fun requestKeepsStandingSubscription() {
        val seen = mutableListOf<String>()
        r.setHandler("CSA") { _, p -> seen += String(p) }
        val answer = r.await("CSA", 1000) { r.deliver("CSA", "CSA", "a".toByteArray()) }
        assertArrayEquals("a".toByteArray(), answer)
        r.deliver("CSA", "CSA", "b".toByteArray())
        assertEquals(listOf("a", "b"), seen)
        assertEquals(listOf("+CSA"), log)           // never unsubscribed
    }

    @Test fun requestAloneSubscribesAndUnsubscribes() {
        assertNull(r.await("BPA", 10) {})
        assertEquals(listOf("+BPA", "-BPA"), log)
    }

    @Test fun unsubscribeAfterRequestDrops() {
        r.setHandler("AKA") { _, _ -> }
        r.await("AKA", 10) {}
        r.setHandler("AKA", null)
        assertEquals(listOf("+AKA", "-AKA"), log)
    }

    /** Two requests on one answer topic: the second publishes only after the first got its answer. */
    @Test fun sameTopicRequestsTakeTurns() {
        val firstSent = CountDownLatch(1)
        var secondSentWhileFirstOpen = false
        var firstOpen = true
        val a = thread {
            r.await("ANA", 2000) { firstSent.countDown(); Thread.sleep(100); r.deliver("ANA", "ANA", byteArrayOf(1)) }
            firstOpen = false
        }
        firstSent.await(1, TimeUnit.SECONDS)
        val got = r.await("ANA", 2000) { secondSentWhileFirstOpen = firstOpen; r.deliver("ANA", "ANA", byteArrayOf(2)) }
        a.join()
        assertEquals(false, secondSentWhileFirstOpen)
        assertArrayEquals(byteArrayOf(2), got)
    }
}
