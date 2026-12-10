package app.kite.probe.sensors

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.InputDevice
import app.kite.probe.core.Findings
import app.kite.probe.core.InputNames
import app.kite.probe.core.TouchFeatures
import app.kite.probe.report.InputDeviceInfo
import app.kite.probe.report.InputsSection

/** Lists the touch screen, buttons, keyboards and remotes the system knows about. */
class InputsProbe(private val context: Context) {

    fun collect(): InputsSection {
        val f = Findings()
        val pm = context.packageManager
        val touch = f.read("Touch screen") {
            TouchFeatures.describe(
                jazzhand = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND),
                distinct = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT),
                multitouch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH),
                touchscreen = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN),
                faketouch = pm.hasSystemFeature(PackageManager.FEATURE_FAKETOUCH),
            )
        }
        val devices: List<InputDeviceInfo> = f.read<List<InputDeviceInfo>>("Input devices") { listDevices() }.orEmpty()
        return InputsSection(status = f.status, notes = f.notes, touchscreen = touch, devices = devices)
    }

    private fun listDevices(): List<InputDeviceInfo> {
        val out = ArrayList<InputDeviceInfo>()
        val ids: IntArray = InputDevice.getDeviceIds()
        for (id in ids) {
            val d: InputDevice = InputDevice.getDevice(id) ?: continue
            out += InputDeviceInfo(
                name = d.name,
                vendorId = d.vendorId,
                productId = d.productId,
                sources = InputNames.sources(d.sources),
                keyboardType = InputNames.keyboardType(d.keyboardType),
                external = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) d.isExternal else null,
                virtual = d.isVirtual,
            )
        }
        return out.sortedWith(compareBy<InputDeviceInfo>({ it.virtual }, { it.name }))
    }
}
