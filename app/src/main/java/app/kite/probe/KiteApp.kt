package app.kite.probe

import android.app.Application
import app.kite.probe.data.diagnostics.Recorder
import app.kite.probe.di.AppContainer
import app.kite.probe.footage.DepthModel
import app.kite.probe.log.AppLog
import app.kite.probe.log.SessionLog
import app.kite.probe.sensors.SensorLogger
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import app.kite.probe.trip.PapersStore
import app.kite.probe.trip.Reminders
import app.kite.probe.ui.ThemeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Starts what must run whatever screen is open: the recorder, the car loop, sensor logging. */
class KiteApp : Application() {
    /** Manual wiring for the clean-architecture code (D48). */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // The recorder first: whatever goes wrong after this is written down.
        val recorder = Recorder(this) { app.kite.probe.drive.RecorderService.recording }
        AppLog.sink = recorder::note
        recorder.start()
        container = AppContainer(this, recorder)
        app.kite.probe.ui.AppBrand.name = getString(R.string.app_name)
        // A home screen that keeps closing gives up before anything else can fail.
        runCatching { app.kite.probe.drive.HomeMode.guard(this) }
        app.kite.probe.drive.DriveSettings.diagnostics = recorder
        app.kite.probe.drive.DriveSettings.load(this)
        app.kite.probe.check.CarCheck.load(this)
        container.carTests
        app.kite.probe.drive.DriveController.watch(this)
        app.kite.probe.drive.Navigator.load(this)
        AppLog.i("app", "Started ${BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT)} on ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")
        AppLog.i("app", "Depth model ${if (DepthModel.ON) "on" else "off"} in this build")
        Drive.ensureStarted(this)
        CrossCheckStore.load(this)
        ThemeStore.load(this)
        app.kite.probe.ui.WelcomeStore.load(this)
        PapersStore.load(this)
        ExpensesStore.load(this)
        app.kite.probe.backup.Backups.load(this)
        app.kite.probe.profile.ProfileStore.load(this)
        app.kite.probe.family.FamilyStore.load(this)
        Reminders.schedule(this)
        // Continuous sensor logs are a field-test tool (D41): the Play build saves battery and storage.
        if (BuildConfig.FIELD_TEST) SensorLogger.start(this)
        // Storage budget: now, then every 5 minutes (D34).
        MainScope().launch(Dispatchers.IO + app.kite.probe.log.LogErrors) {
            while (true) {
                runCatching { SessionLog.housekeeping(this@KiteApp) }
                delay(5 * 60_000L)
            }
        }
    }
}
