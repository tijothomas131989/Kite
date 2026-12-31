package app.kite.probe.di

import android.content.Context
import app.kite.probe.check.AndroidCarTestActions
import app.kite.probe.data.align.PrefsAlignmentStore
import app.kite.probe.data.bluetooth.AndroidBluetoothAdapters
import app.kite.probe.data.bluetooth.ObdManagerLink
import app.kite.probe.data.carcheck.PrefsCarTestStore
import app.kite.probe.data.cars.AssetCarData
import app.kite.probe.data.device.AndroidDeviceFeatures
import app.kite.probe.data.home.LegacyHomeSource
import app.kite.probe.data.settings.PrefsSettingsRepository
import app.kite.probe.data.usb.AndroidUsbAdapters
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.repository.BluetoothAdapters
import app.kite.probe.domain.repository.CarData
import app.kite.probe.domain.repository.DeviceFeatures
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.domain.repository.HomeSource
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.domain.repository.ObdRepository
import app.kite.probe.domain.repository.SettingsRepository
import app.kite.probe.domain.repository.UsbAdapters
import app.kite.probe.domain.usecase.DetectUiProfile
import app.kite.probe.domain.usecase.RunAllTests
import app.kite.probe.log.LogErrors
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus

/**
 * Manual wiring (D48): every repository and use case is made once here, in KiteApp.
 * No Hilt or Dagger. Screens get what they need through their ViewModels.
 * Code still in the older packages (obd, trip, ui, ...) moves here step by step.
 */
class AppContainer(
    context: Context,
    /** Started by the app before anything else, so it is made there. */
    val diagnostics: DiagnosticsRepository,
) {
    val settings: SettingsRepository = PrefsSettingsRepository(context)
    val deviceFeatures: DeviceFeatures = AndroidDeviceFeatures(context)
    val detectUiProfile = DetectUiProfile()
    /** The owner's manual camera alignment (D168). */
    val alignment: AlignmentStore = PrefsAlignmentStore(context)

    // OBD helper (plan Phase 2). Made on first use: Bluetooth is not touched at start.
    val bluetooth: BluetoothAdapters by lazy { AndroidBluetoothAdapters(context) }
    val obd: ObdRepository by lazy { ObdManagerLink(context) }
    val obdLink: ObdLink get() = obd
    val usbAdapters: UsbAdapters by lazy { AndroidUsbAdapters(context) }

    // Car check's "Run all" (docs/DIAGNOSTICS-PLAN.md). The app asks for it at start, after the
    // Home settings are loaded, so an interrupted run is marked before anything else is tested.
    val carTests: RunAllTests by lazy {
        RunAllTests(
            AndroidCarTestActions(context.applicationContext),
            PrefsCarTestStore(context),
            diagnostics,
            MainScope() + LogErrors,
        )
    }

    // Home (plan Phase 3).
    val homeSource: HomeSource by lazy { LegacyHomeSource(context) }

    // Car catalogue and RTO codes (plan 4.4, D63), read from assets on first use.
    val carData: CarData by lazy { AssetCarData(context) }
}
