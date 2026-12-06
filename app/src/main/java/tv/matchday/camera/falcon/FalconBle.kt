package tv.matchday.camera.falcon

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Finds Falcons nearby by their Bluetooth advertisement. This gives the Falcon id without
 * joining its hotspot or typing it. It does NOT give the address on a router: the advertised
 * IP is always the hotspot address (checked on firmware 6.2.1), and the GATT service only
 * reports an IP after a Wi-Fi connect made over Bluetooth.
 */
object FalconBle {
    data class Seen(val advert: FalconProtocol.Advert, val rssi: Int)

    fun permission() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION

    /** Blocks for [ms]. Null when Bluetooth is off or not permitted; else the Falcons seen, strongest first. */
    @SuppressLint("MissingPermission")
    fun scan(ctx: Context, ms: Long = 4000): List<Seen>? {
        if (ContextCompat.checkSelfPermission(ctx, permission()) != PackageManager.PERMISSION_GRANTED) return null
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = HashMap<String, Seen>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val rec = result.scanRecord ?: return
                val advert = FalconProtocol.parseAdvert(rec.getManufacturerSpecificData(FalconProtocol.ADVERT_COMPANY))
                    ?: FalconProtocol.idFromSsid(rec.deviceName)?.let { FalconProtocol.Advert(it, null, false) }
                    ?: return
                synchronized(found) { if ((found[advert.id]?.rssi ?: -999) < result.rssi) found[advert.id] = Seen(advert, result.rssi) }
            }
        }
        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            Thread.sleep(ms)
            synchronized(found) { found.values.sortedByDescending { it.rssi } }
        } catch (e: SecurityException) {
            null
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }
}
