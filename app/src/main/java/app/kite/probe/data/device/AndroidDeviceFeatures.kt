package app.kite.probe.data.device

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import app.kite.probe.domain.repository.DeviceFeatures

/** Reads TV mode and touchscreen from Android once. */
class AndroidDeviceFeatures(context: Context) : DeviceFeatures {
    private val pm = context.packageManager
    override val isTelevision: Boolean =
        context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    override val hasTouchscreen: Boolean = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
}
