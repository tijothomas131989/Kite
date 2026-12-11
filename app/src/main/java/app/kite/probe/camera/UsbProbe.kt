package app.kite.probe.camera

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import app.kite.probe.core.CameraMath
import app.kite.probe.core.UvcDescriptors
import app.kite.probe.log.AppLog
import app.kite.probe.report.UsbDeviceInfo

/**
 * USB devices attached to the tablet. Listing needs no permission. Reading
 * the raw descriptors (to see a UVC camera's formats) needs the user's OK per
 * device: [requestAccess] shows Android's dialog, then read again.
 */
class UsbProbe(private val context: Context) {
    private val um = context.getSystemService(UsbManager::class.java)

    fun collect(): List<UsbDeviceInfo> {
        val devices = um?.deviceList?.values?.toList().orEmpty()
        return devices.sortedBy { it.deviceName }.map { describe(it) }
    }

    /** Asks for access to every attached device we cannot read yet. Returns how many were asked. */
    fun requestAccess(): Int {
        val manager = um ?: return 0
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(context, 0, intent, flags)
        var asked = 0
        for (d in manager.deviceList.values) {
            if (!manager.hasPermission(d)) {
                manager.requestPermission(d, pi)
                asked++
            }
        }
        AppLog.i("usb", "Asked for access to $asked USB devices")
        return asked
    }

    private fun describe(d: UsbDevice): UsbDeviceInfo {
        val classes = LinkedHashSet<String>()
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            classes += CameraMath.usbClass(itf.interfaceClass, itf.interfaceSubclass)
        }
        if (classes.isEmpty()) classes += CameraMath.usbClass(d.deviceClass, d.deviceSubclass)
        // Names need permission on Android 10+; a SecurityException just means "not yet".
        val manufacturer = runCatching { d.manufacturerName }.getOrNull()
        val product = runCatching { d.productName }.getOrNull()
        var raw: ByteArray? = null
        if (um?.hasPermission(d) == true) {
            raw = runCatching {
                val conn = um.openDevice(d)
                try {
                    conn?.rawDescriptors
                } finally {
                    conn?.close()
                }
            }.getOrNull()
        }
        return UsbDeviceInfo(
            vendorId = d.vendorId,
            productId = d.productId,
            name = d.deviceName,
            classes = classes.toList(),
            descriptorHex = raw?.let { CameraMath.hex(it) },
            manufacturer = manufacturer,
            product = product,
            videoFormats = raw?.let { UvcDescriptors.describe(UvcDescriptors.frames(it)) }.orEmpty(),
        )
    }

    companion object {
        const val ACTION = "app.kite.probe.USB_PERMISSION"
    }
}
