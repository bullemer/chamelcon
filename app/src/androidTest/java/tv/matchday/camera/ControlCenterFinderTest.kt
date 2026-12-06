package tv.matchday.camera

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The search finds a Control Center announced on the same device, exactly as the laptop
 * announces itself (service type, name, TXT record), and reads its IPv4 address and ports.
 */
@RunWith(AndroidJUnit4::class)
class ControlCenterFinderTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val nsd = ctx.getSystemService(NsdManager::class.java)

    /**
     * For looking at the app by hand: announces a Control Center for `-e holdSeconds 30` seconds.
     * Without that argument it does nothing (so a normal test run stays quick).
     */
    @Test fun announceWhileLookingAtTheApp() {
        val seconds = InstrumentationRegistry.getArguments().getString("holdSeconds")?.toLongOrNull() ?: return
        val announce = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsd.registerService(NsdServiceInfo().apply {
            serviceName = "Matchday Control Center on field-laptop"; serviceType = ControlCenters.SERVICE_TYPE; port = 5000
            setAttribute("api", "1"); setAttribute("srt", "8890")
        }, NsdManager.PROTOCOL_DNS_SD, announce)
        Thread.sleep(seconds * 1000)
        nsd.unregisterService(announce)
    }

    @Test fun findsAnAnnouncedControlCenter() {
        val name = "Matchday Control Center on test-" + System.nanoTime() % 100000
        val registered = CountDownLatch(1)
        val announce = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = registered.countDown()
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsd.registerService(NsdServiceInfo().apply {
            serviceName = name; serviceType = ControlCenters.SERVICE_TYPE; port = 5000
            setAttribute("path", "/"); setAttribute("api", "1"); setAttribute("srt", "8890"); setAttribute("rtmp", "1935")
        }, NsdManager.PROTOCOL_DNS_SD, announce)
        assertTrue("announcement registered", registered.await(10, TimeUnit.SECONDS))

        val seen = CountDownLatch(1)
        var center: ControlCenter? = null
        lateinit var finder: ControlCenterFinder
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            finder = ControlCenterFinder(ctx) { list -> list.firstOrNull { it.name == name }?.let { center = it; seen.countDown() } }
            finder.start()
        }
        try {
            assertTrue("found within 20 s", seen.await(20, TimeUnit.SECONDS))
            val c = assertNotNull(center).let { center!! }
            assertTrue("IPv4 address, got ${c.host}", c.host.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")))
            assertEquals(5000, c.httpPort)
            assertEquals(8890, c.srtPort)
            assertEquals(1, c.api)
            assertEquals(c.host, c.addressText())
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { finder.stop() }
            nsd.unregisterService(announce)
        }
    }
}
