package tv.matchday.camera

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * The microphones a stream can take its sound from: the phone's own and whatever is plugged
 * in (a headset on the jack, a USB microphone or the USB receiver of a wireless one).
 * Bluetooth headsets are left out: Android only gives them to a "call", in telephone quality.
 *
 * The choice is saved as a [Mic.key] that survives unplugging and plugging in again. A saved
 * microphone that is not connected falls back to Android's own choice ([DEFAULT]).
 */
object Mics {
    const val DEFAULT = "default"
    const val DEFAULT_LABEL = "Automatic (Android chooses)"

    data class Mic(val key: String, val label: String)

    /** Null for inputs that are not microphones a user would pick (telephony, FM tuner, …). */
    fun label(type: Int, product: String, address: String): String? {
        val name = product.trim()
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone" + side(address)
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset microphone (cable)"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET ->
                if (name.isEmpty()) "USB microphone" else "USB microphone: $name"
            else -> null
        }
    }

    /** A phone has several built-in microphones; Android names them by where they sit. */
    private fun side(address: String) = address.trim().lowercase().let { if (it.isEmpty()) "" else " ($it)" }

    /**
     * Stable name of a microphone. The address of a USB device changes with every plug-in
     * (card number), so only the built-in ones, which differ by nothing else, use it.
     */
    fun key(type: Int, product: String, address: String) = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin|${address.trim().lowercase()}"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        else -> "usb|${product.trim()}"
    }

    /** The saved choice if it is in [available], else [DEFAULT]. */
    fun choose(saved: String?, available: List<Mic>) = available.firstOrNull { it.key == saved }?.key ?: DEFAULT

    private fun devices(ctx: Context): List<Pair<Mic, AudioDeviceInfo>> {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d ->
            val product = d.productName?.toString().orEmpty()
            // getAddress() exists from Android 9; before that the built-in mics share one entry.
            val address = if (Build.VERSION.SDK_INT >= 28) d.address.orEmpty() else ""
            label(d.type, product, address)?.let { Mic(key(d.type, product, address), it) to d }
        }.distinctBy { it.first.key }
    }

    /** [DEFAULT] first, then what is connected right now (plugged-in ones before the phone's own). */
    fun available(ctx: Context): List<Mic> =
        listOf(Mic(DEFAULT, DEFAULT_LABEL)) + devices(ctx).map { it.first }.sortedBy { it.key.startsWith("builtin") }

    /** The device for [key]; null for [DEFAULT] or a microphone that is not connected. */
    fun device(ctx: Context, key: String?): AudioDeviceInfo? =
        if (key == null || key == DEFAULT) null else devices(ctx).firstOrNull { it.first.key == key }?.second
}
