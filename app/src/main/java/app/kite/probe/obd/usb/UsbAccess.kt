package app.kite.probe.obd.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.kite.probe.log.AppLog

/**
 * Android's "Allow Kite to access this USB device?" prompt (plan 2.10). Kite asks
 * only when the owner taps Connect for a USB adapter, never at start.
 */
object UsbAccess {
    private const val ACTION = "app.kite.probe.USB_OBD_PERMISSION"

    fun has(context: Context, device: UsbDevice): Boolean =
        context.getSystemService(UsbManager::class.java)?.hasPermission(device) == true

    /** Shows the prompt; [onResult] gets the answer on the main thread. */
    fun request(context: Context, device: UsbDevice, onResult: (Boolean) -> Unit) {
        val app = context.applicationContext
        val um = app.getSystemService(UsbManager::class.java) ?: return onResult(false)
        if (um.hasPermission(device)) return onResult(true)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                runCatching { app.unregisterReceiver(this) }
                val ok = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) || um.hasPermission(device)
                AppLog.i("obd", "USB permission for ${UsbSerialRules.ids(device.vendorId, device.productId)}: ${if (ok) "allowed" else "refused"}")
                onResult(ok)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(app, 7, Intent(ACTION).setPackage(app.packageName), flags)
        um.requestPermission(device, pi)
    }
}
