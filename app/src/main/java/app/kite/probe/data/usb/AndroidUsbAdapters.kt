package app.kite.probe.data.usb

import android.content.Context
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.repository.UsbAdapters
import app.kite.probe.obd.usb.UsbAccess
import app.kite.probe.obd.usb.UsbSerialRules
import app.kite.probe.obd.usb.UsbTransport

/** USB cable adapters through Kite's own driver (plan 2.10, D65). */
class AndroidUsbAdapters(context: Context) : UsbAdapters {
    private val app = context.applicationContext

    override fun list(): List<UsbAdapter> = runCatching {
        UsbTransport.devices(app).map { (d, chip) ->
            val name = runCatching { d.productName }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            UsbAdapter(d.deviceName, name ?: chip.label, UsbSerialRules.ids(d.vendorId, d.productId), chip.label)
        }
    }.getOrDefault(emptyList())

    override fun requestAccess(deviceName: String, onResult: (Boolean) -> Unit) {
        val device = UsbTransport.devices(app).firstOrNull { it.first.deviceName == deviceName }?.first
            ?: return onResult(false)
        UsbAccess.request(app, device, onResult)
    }
}
