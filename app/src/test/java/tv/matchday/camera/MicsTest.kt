package tv.matchday.camera

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MicsTest {
    @Test fun `labels say which microphone it is`() {
        assertEquals("Phone microphone (bottom)", Mics.label(AudioDeviceInfo.TYPE_BUILTIN_MIC, "Pixel", "bottom"))
        assertEquals("Phone microphone", Mics.label(AudioDeviceInfo.TYPE_BUILTIN_MIC, "Pixel", ""))
        assertEquals("Headset microphone (cable)", Mics.label(AudioDeviceInfo.TYPE_WIRED_HEADSET, "h2w", ""))
        assertEquals("USB microphone: Wireless GO II RX", Mics.label(AudioDeviceInfo.TYPE_USB_DEVICE, " Wireless GO II RX ", "card=1;device=0"))
        assertEquals("USB microphone", Mics.label(AudioDeviceInfo.TYPE_USB_HEADSET, "", ""))
    }

    @Test fun `inputs that are not microphones to pick are left out`() {
        assertNull(Mics.label(AudioDeviceInfo.TYPE_TELEPHONY, "", ""))
        assertNull(Mics.label(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Headset", ""))
        assertNull(Mics.label(AudioDeviceInfo.TYPE_FM_TUNER, "", ""))
    }

    @Test fun `a USB microphone keeps its key when plugged in again`() {
        // the address carries the card number, which changes
        assertEquals(Mics.key(AudioDeviceInfo.TYPE_USB_DEVICE, "RX", "card=1;device=0"), Mics.key(AudioDeviceInfo.TYPE_USB_DEVICE, "RX", "card=2;device=0"))
        assertNotEquals(Mics.key(AudioDeviceInfo.TYPE_BUILTIN_MIC, "P", "bottom"), Mics.key(AudioDeviceInfo.TYPE_BUILTIN_MIC, "P", "back"))
    }

    @Test fun `a saved microphone that is not connected falls back to automatic`() {
        val usb = Mics.Mic(Mics.key(AudioDeviceInfo.TYPE_USB_DEVICE, "RX", ""), "USB microphone: RX")
        val auto = Mics.Mic(Mics.DEFAULT, Mics.DEFAULT_LABEL)
        assertEquals(usb.key, Mics.choose(usb.key, listOf(auto, usb)))
        assertEquals(Mics.DEFAULT, Mics.choose(usb.key, listOf(auto)))
        assertEquals(Mics.DEFAULT, Mics.choose(null, listOf(auto, usb)))
    }
}
